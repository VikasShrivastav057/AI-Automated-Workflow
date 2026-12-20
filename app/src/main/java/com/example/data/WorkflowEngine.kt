package com.example.data

import com.example.core.CredentialVault
import com.example.core.SecretRedactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

data class GraphValidationIssue(val severity: String, val message: String)

data class WorkflowRunResult(
    val executionId: String,
    val status: String, // SUCCESS, FAILED, AWAITING_APPROVAL, CANCELLED
    val logs: List<NodeExecutionLog>,
    val totalDurationMs: Long,
    val pausedNode: WorkflowNode? = null,
    val approvalPreview: String = "",
    val errorSummary: String? = null
)

data class NodeExecOutcome(
    val isSuccess: Boolean,
    val inputPreview: String,
    val outputPreview: String,
    val fields: Map<String, String> = emptyMap(),
    val error: String = "",
    val routeDecision: String? = null // "TRUE"/"FALSE" for IF, matched label for SWITCH
)

/**
 * Universal declarative DAG workflow execution engine (V2).
 * Supports:
 * - True edge-based branching: IF_CONDITION (TRUE/FALSE edges, nested IF, AND/OR compound logic)
 * - Multi-way SWITCH routing with default fallback
 * - Parallel wave execution of independent branches + merge/join synchronization
 * - Branch-specific error isolation and conditional SKIPPED logs
 * - SUB_WORKFLOW chaining with cycle/depth guard
 * - SSRF-guarded HTTP calls, Gemini AI Logic / BYOK AI steps, retries, timeouts, cancellation
 * - Secret redaction and single-node human-in-the-loop approval pauses
 */
class WorkflowEngine(
    private val apiClient: UniversalApiClient,
    private val geminiAi: GeminiAiService,
    private val vault: CredentialVault
) {
    fun validate(nodes: List<WorkflowNode>, edges: List<WorkflowEdge>): List<GraphValidationIssue> =
        validateGraph(nodes, edges)

    fun topologicalOrder(nodes: List<WorkflowNode>, edges: List<WorkflowEdge>): List<WorkflowNode>? =
        topologicalSort(nodes, edges)

    companion object {
        private const val MAX_SUB_WORKFLOW_DEPTH = 4

        fun validateGraph(nodes: List<WorkflowNode>, edges: List<WorkflowEdge>): List<GraphValidationIssue> {
            val issues = mutableListOf<GraphValidationIssue>()
            if (nodes.isEmpty()) {
                issues.add(GraphValidationIssue("ERROR", "Add at least one node before running."))
                return issues
            }
            val order = topologicalSort(nodes, edges)
            if (order == null) {
                issues.add(GraphValidationIssue("ERROR", "Cycle detected in workflow graph. Remove looping edge."))
            }
            val hasTrigger = nodes.any { it.type.category == NodeCategory.TRIGGER }
            if (!hasTrigger) {
                issues.add(GraphValidationIssue("WARN", "No trigger node found; workflow will start from root node(s)."))
            }
            val outgoingByNode = edges.groupBy { it.fromNodeId }
            for (node in nodes) {
                if (node.type == NodeType.HTTP_REQUEST) {
                    val url = node.config["url"].orEmpty()
                    if (url.isBlank()) {
                        issues.add(GraphValidationIssue("ERROR", "'${node.label}' is missing a target URL."))
                    } else if (!url.contains("{{")) {
                        val check = com.example.core.SsrfGuard.validateUrlSyntax(url)
                        if (check is com.example.core.SsrfCheckResult.Blocked) {
                            issues.add(GraphValidationIssue("ERROR", "'${node.label}': ${check.reason}"))
                        }
                    }
                }
                if (node.type == NodeType.IF_CONDITION) {
                    val out = outgoingByNode[node.id].orEmpty()
                    if (out.size > 1 && out.none { it.conditionLabel.equals("false", true) }) {
                        issues.add(GraphValidationIssue("WARN", "'${node.label}' has multiple outgoing edges but no 'false' branch label."))
                    }
                }
                if (node.type == NodeType.SWITCH) {
                    val out = outgoingByNode[node.id].orEmpty()
                    if (out.isEmpty()) {
                        issues.add(GraphValidationIssue("WARN", "'${node.label}' has no outgoing case/default edges."))
                    } else if (out.none { it.conditionLabel.equals("default", true) }) {
                        issues.add(GraphValidationIssue("WARN", "'${node.label}' has no 'default' fallback edge."))
                    }
                }
                if (node.type == NodeType.SUB_WORKFLOW && node.config["targetWorkflowId"].isNullOrBlank()) {
                    issues.add(GraphValidationIssue("ERROR", "'${node.label}' is missing targetWorkflowId."))
                }
                if (node.type == NodeType.AI_PROMPT && node.config["prompt"].isNullOrBlank()) {
                    issues.add(GraphValidationIssue("WARN", "'${node.label}' has an empty prompt; a default prompt will be used."))
                }
                if (node.type.sideEffect.requiresApprovalDefault && !nodes.any { it.type == NodeType.APPROVAL_GATE }) {
                    issues.add(GraphValidationIssue("WARN", "'${node.label}' performs an external/destructive action; keep Approval Gate enabled."))
                }
            }
            return issues
        }

        /** Kahn's topological sort; returns null if the graph contains a cycle. */
        fun topologicalSort(nodes: List<WorkflowNode>, edges: List<WorkflowEdge>): List<WorkflowNode>? {
            val nodeMap = nodes.associateBy { it.id }
            val inDegree = nodes.associate { it.id to 0 }.toMutableMap()
            val adjacency = nodes.associate { it.id to mutableListOf<String>() }.toMutableMap()
            for (e in edges) {
                if (e.fromNodeId in nodeMap && e.toNodeId in nodeMap) {
                    adjacency[e.fromNodeId]?.add(e.toNodeId)
                    inDegree[e.toNodeId] = (inDegree[e.toNodeId] ?: 0) + 1
                }
            }
            val queue = ArrayDeque(nodes.filter { (inDegree[it.id] ?: 0) == 0 }.map { it.id })
            val result = mutableListOf<WorkflowNode>()
            while (queue.isNotEmpty()) {
                val id = queue.removeFirst()
                nodeMap[id]?.let { result.add(it) }
                for (next in adjacency[id].orEmpty()) {
                    val updated = (inDegree[next] ?: 1) - 1
                    inDegree[next] = updated
                    if (updated == 0) queue.addLast(next)
                }
            }
            return if (result.size == nodes.size) result else null
        }

        /** Pure approval-pause policy evaluator: bypasses ONLY the single resumed node. */
        fun shouldPauseAtNode(
            node: WorkflowNode,
            index: Int,
            workflowRequiresApproval: Boolean,
            bypassApprovalOnce: Boolean,
            resumeFromNodeIndex: Int
        ): Boolean {
            val isApprovedResumeNode = bypassApprovalOnce && index == resumeFromNodeIndex
            val needsGate = node.type == NodeType.APPROVAL_GATE ||
                (workflowRequiresApproval && node.sideEffect.requiresApprovalDefault)
            return !isApprovedResumeNode && needsGate &&
                (index > 0 || node.type == NodeType.APPROVAL_GATE)
        }

        /** Evaluates single or compound AND/OR boolean condition rules cleanly. */
        fun evaluateCondition(
            config: Map<String, String>,
            ctx: Map<String, Map<String, String>>,
            lastOutput: String
        ): Pair<Boolean, String> {
            fun evalAtom(leftRaw: String, opRaw: String, rightRaw: String): Pair<Boolean, String> {
                val left = interpolateTemplate(leftRaw, ctx, lastOutput)
                val right = interpolateTemplate(rightRaw, ctx, lastOutput)
                val op = opRaw.ifBlank { "contains" }.lowercase()
                val res = when (op) {
                    "equals", "==" -> left.equals(right, ignoreCase = true)
                    "not_equals", "!=" -> !left.equals(right, ignoreCase = true)
                    "not_contains" -> !left.contains(right, ignoreCase = true)
                    "not_empty" -> left.isNotBlank()
                    "is_empty" -> left.isBlank()
                    "gt", ">" -> (left.toDoubleOrNull() ?: Double.NaN) > (right.toDoubleOrNull() ?: Double.NaN)
                    "gte", ">=" -> (left.toDoubleOrNull() ?: Double.NaN) >= (right.toDoubleOrNull() ?: Double.NaN)
                    "lt", "<" -> (left.toDoubleOrNull() ?: Double.NaN) < (right.toDoubleOrNull() ?: Double.NaN)
                    "lte", "<=" -> (left.toDoubleOrNull() ?: Double.NaN) <= (right.toDoubleOrNull() ?: Double.NaN)
                    "regex" -> try {
                        Regex(right.take(200), RegexOption.IGNORE_CASE).containsMatchIn(left)
                    } catch (_: Exception) {
                        false
                    }
                    else -> left.contains(right, ignoreCase = true)
                }
                return res to "($left $op $right)"
            }

            val first = evalAtom(
                config["left"] ?: lastOutput,
                config["operator"] ?: "contains",
                config["right"].orEmpty()
            )
            val combinator = config["combinator"]?.trim()?.uppercase().orEmpty()
            val hasSecond = (combinator == "AND" || combinator == "OR") &&
                (!config["left2"].isNullOrBlank() || !config["right2"].isNullOrBlank() || !config["operator2"].isNullOrBlank())
            if (!hasSecond) return first

            val second = evalAtom(
                config["left2"] ?: lastOutput,
                config["operator2"] ?: "contains",
                config["right2"].orEmpty()
            )
            val combined = if (combinator == "AND") first.first && second.first else first.first || second.first
            return combined to "${first.second} $combinator ${second.second}"
        }

        /** Computes active outgoing edge IDs for a node given its execution outcome. */
        fun resolveOutgoingEdges(
            node: WorkflowNode,
            outgoing: List<WorkflowEdge>,
            outcome: NodeExecOutcome
        ): Pair<Set<String>, String?> {
            if (outgoing.isEmpty()) return emptySet<String>() to null
            if (!outcome.isSuccess) {
                val errEdges = outgoing.filter { it.conditionLabel.equals("error", true) }.map { it.id }.toSet()
                return errEdges to if (errEdges.isNotEmpty()) "error" else null
            }
            return when (node.type) {
                NodeType.IF_CONDITION -> {
                    val isTrue = outcome.routeDecision?.equals("TRUE", true)
                        ?: outcome.outputPreview.equals("TRUE", true)
                    val want = if (isTrue) "true" else "false"
                    val matched = outgoing.filter { edge ->
                        val lbl = edge.conditionLabel.trim().lowercase()
                        if (isTrue) (lbl == "true" || lbl.isEmpty()) else (lbl == "false")
                    }.map { it.id }.toSet()
                    matched to want
                }
                NodeType.SWITCH -> {
                    val valStr = (outcome.routeDecision ?: outcome.outputPreview).trim()
                    val exact = outgoing.filter { edge ->
                        val lbl = edge.conditionLabel.trim()
                        lbl.isNotEmpty() && !lbl.equals("default", true) && lbl.equals(valStr, true)
                    }
                    val chosen = if (exact.isNotEmpty()) {
                        exact.map { it.id }.toSet() to valStr
                    } else {
                        val fallback = outgoing.filter { it.conditionLabel.trim().equals("default", true) }
                        fallback.map { it.id }.toSet() to "default"
                    }
                    chosen
                }
                else -> {
                    val normal = outgoing.filter { !it.conditionLabel.equals("error", true) }.map { it.id }.toSet()
                    normal to null
                }
            }
        }

        fun interpolateTemplate(template: String, ctx: Map<String, Map<String, String>>, last: String): String {
            val regex = Regex("\\{\\{\\s*([A-Za-z0-9_\\-]+)(?:\\.([A-Za-z0-9_\\-]+))?\\s*}}")
            return regex.replace(template) { m ->
                val nodeId = m.groupValues[1]
                val field = m.groupValues[2].ifEmpty { "output" }
                if (nodeId == "last") last else ctx[nodeId]?.get(field) ?: ctx[nodeId]?.get("output") ?: m.value
            }
        }

        /**
         * Pure DAG execution core with parallel waves, TRUE/FALSE/SWITCH routing,
         * branch merging, error isolation, timeout, and cancellation support.
         */
        suspend fun executeGraph(
            executionId: String,
            nodes: List<WorkflowNode>,
            edges: List<WorkflowEdge>,
            workflowRequiresApproval: Boolean,
            resumeFromNodeIndex: Int = 0,
            existingLogs: List<NodeExecutionLog> = emptyList(),
            bypassApprovalOnce: Boolean = false,
            knownSecrets: List<String> = emptyList(),
            isCancelled: () -> Boolean = { false },
            onProgress: suspend (NodeExecutionLog) -> Unit = {},
            nodeExecutor: suspend (WorkflowNode, Map<String, Map<String, String>>, String) -> NodeExecOutcome
        ): WorkflowRunResult {
            val ordered = topologicalSort(nodes, edges)
                ?: return WorkflowRunResult(
                    executionId, "FAILED", existingLogs, 0L,
                    errorSummary = "Cannot execute workflow: graph contains a cycle."
                )

            val nodeMap = ordered.associateBy { it.id }
            val indexById = ordered.withIndex().associate { it.value.id to it.index }
            val validEdges = edges.filter { it.fromNodeId in nodeMap && it.toNodeId in nodeMap }
            val incomingByNode = ordered.associate { it.id to validEdges.filter { e -> e.toNodeId == it.id } }
            val outgoingByNode = ordered.associate { it.id to validEdges.filter { e -> e.fromNodeId == it.id } }

            val logs = existingLogs.toMutableList()
            val ctx = mutableMapOf<String, Map<String, String>>()
            val edgeState = validEdges.associate { it.id to true }.toMutableMap() // populated progressively
            val resolvedEdges = mutableSetOf<String>()
            val completedNodes = mutableSetOf<String>()
            val branchErrors = mutableListOf<String>()

            // Seed resumed state for nodes strictly before resumeFromNodeIndex
            for (log in existingLogs) {
                ctx[log.nodeId] = mapOf("output" to log.outputPreview, "body" to log.outputPreview)
                if (log.status == "SUCCESS" || log.status == "SKIPPED") {
                    completedNodes.add(log.nodeId)
                    val out = outgoingByNode[log.nodeId].orEmpty()
                    val node = nodeMap[log.nodeId]
                    if (log.status == "SUCCESS" && node != null && (node.type == NodeType.IF_CONDITION || node.type == NodeType.SWITCH)) {
                        val seededOutcome = NodeExecOutcome(
                            isSuccess = true,
                            inputPreview = log.inputPreview,
                            outputPreview = log.outputPreview,
                            routeDecision = log.outputPreview
                        )
                        val (activeIds, _) = resolveOutgoingEdges(node, out, seededOutcome)
                        out.forEach { e ->
                            resolvedEdges.add(e.id)
                            edgeState[e.id] = e.id in activeIds
                        }
                    } else {
                        out.forEach { e ->
                            resolvedEdges.add(e.id)
                            edgeState[e.id] = (log.status == "SUCCESS")
                        }
                    }
                }
            }

            val totalStart = System.currentTimeMillis()
            var lastOutput = existingLogs.lastOrNull { it.status == "SUCCESS" }?.outputPreview.orEmpty()

            // Process DAG in topological waves for true parallel execution + clean merge synchronization
            while (completedNodes.size < ordered.size) {
                if (isCancelled()) {
                    return WorkflowRunResult(
                        executionId = executionId,
                        status = "CANCELLED",
                        logs = logs,
                        totalDurationMs = System.currentTimeMillis() - totalStart,
                        errorSummary = "Workflow execution cancelled."
                    )
                }

                val ready = ordered.filter { node ->
                    node.id !in completedNodes &&
                        incomingByNode[node.id].orEmpty().all { it.id in resolvedEdges }
                }
                if (ready.isEmpty()) break

                // Check if any ready node needs an approval pause before launching parallel wave
                for (node in ready) {
                    val idx = indexById[node.id] ?: 0
                    val inc = incomingByNode[node.id].orEmpty()
                    val hasActiveIncoming = inc.isEmpty() || inc.any { edgeState[it.id] == true }
                    if (hasActiveIncoming && idx >= resumeFromNodeIndex &&
                        shouldPauseAtNode(node, idx, workflowRequiresApproval, bypassApprovalOnce, resumeFromNodeIndex)
                    ) {
                        val nodeStart = System.currentTimeMillis()
                        val rawPreview = interpolateTemplate(
                            node.config["message"] ?: node.config["body"] ?: node.config["text"] ?: lastOutput,
                            ctx, lastOutput
                        )
                        val pausedLog = NodeExecutionLog(
                            nodeId = node.id,
                            label = node.label,
                            typeName = node.type.name,
                            status = "AWAITING_APPROVAL",
                            durationMs = System.currentTimeMillis() - nodeStart,
                            inputPreview = SecretRedactor.redact(lastOutput.take(800), knownSecrets),
                            outputPreview = "Paused waiting for human approval."
                        )
                        logs.add(pausedLog)
                        onProgress(pausedLog)
                        return WorkflowRunResult(
                            executionId = executionId,
                            status = "AWAITING_APPROVAL",
                            logs = logs,
                            totalDurationMs = System.currentTimeMillis() - totalStart,
                            pausedNode = node,
                            approvalPreview = SecretRedactor.redact(rawPreview, knownSecrets)
                        )
                    }
                }

                // Snapshot immutable read context for safe parallel wave execution
                val ctxSnapshot = ctx.toMap()
                val lastSnapshot = lastOutput

                data class WaveOutcome(
                    val node: WorkflowNode,
                    val skipped: Boolean,
                    val outcome: NodeExecOutcome?,
                    val log: NodeExecutionLog
                )

                val waveResults = coroutineScope {
                    ready.map { node ->
                        async {
                            val inc = incomingByNode[node.id].orEmpty()
                            val hasActiveIncoming = inc.isEmpty() || inc.any { edgeState[it.id] == true }
                            val activeInputs = inc.filter { edgeState[it.id] == true }
                                .mapNotNull { ctxSnapshot[it.fromNodeId]?.get("output") }
                            val nodeLast = if (activeInputs.size > 1) activeInputs.joinToString("\n")
                                else activeInputs.firstOrNull() ?: lastSnapshot

                            if (!hasActiveIncoming) {
                                val skippedLog = NodeExecutionLog(
                                    nodeId = node.id,
                                    label = node.label,
                                    typeName = node.type.name,
                                    status = "SKIPPED",
                                    durationMs = 0L,
                                    inputPreview = "",
                                    outputPreview = "Skipped (inactive branch)"
                                )
                                return@async WaveOutcome(node, true, null, skippedLog)
                            }

                            val nodeStart = System.currentTimeMillis()
                            val timeoutMs = node.timeoutSec.coerceIn(1, 120) * 1000L
                            val maxRetries = node.retryCount.coerceIn(0, 3)
                            var finalOutcome: NodeExecOutcome? = null

                            for (attempt in 0..maxRetries) {
                                finalOutcome = try {
                                    withTimeoutOrNull(timeoutMs) {
                                        nodeExecutor(node, ctxSnapshot, nodeLast)
                                    } ?: NodeExecOutcome(
                                        isSuccess = false,
                                        inputPreview = node.label,
                                        outputPreview = "",
                                        error = "Node '${node.label}' timed out after ${node.timeoutSec}s."
                                    )
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (e: Exception) {
                                    NodeExecOutcome(
                                        isSuccess = false,
                                        inputPreview = node.label,
                                        outputPreview = "",
                                        error = e.message ?: "Unexpected node error"
                                    )
                                }
                                if (finalOutcome.isSuccess || attempt == maxRetries) break
                                delay(25L * (attempt + 1))
                            }

                            val out = finalOutcome!!
                            val duration = System.currentTimeMillis() - nodeStart
                            val logEntry = NodeExecutionLog(
                                nodeId = node.id,
                                label = node.label,
                                typeName = node.type.name,
                                status = if (out.isSuccess) "SUCCESS" else "FAILED",
                                durationMs = duration,
                                inputPreview = SecretRedactor.redact(out.inputPreview, knownSecrets),
                                outputPreview = SecretRedactor.redact(out.outputPreview, knownSecrets),
                                error = SecretRedactor.redact(out.error, knownSecrets)
                            )
                            WaveOutcome(node, false, out, logEntry)
                        }
                    }.awaitAll()
                }

                // Commit wave results deterministically in topological order
                for (res in waveResults) {
                    completedNodes.add(res.node.id)
                    logs.add(res.log)
                    onProgress(res.log)

                    val outgoing = outgoingByNode[res.node.id].orEmpty()
                    if (res.skipped) {
                        outgoing.forEach { e ->
                            resolvedEdges.add(e.id)
                            edgeState[e.id] = false
                        }
                        continue
                    }

                    val outcome = res.outcome!!
                    if (outcome.isSuccess) {
                        ctx[res.node.id] = outcome.fields
                        lastOutput = outcome.outputPreview
                    } else {
                        val hasErrorEdge = outgoing.any { it.conditionLabel.equals("error", true) }
                        if (!hasErrorEdge && res.node.config["continueOnError"] != "true") {
                            branchErrors.add("Node '${res.node.label}' failed: ${res.log.error}")
                        }
                    }

                    val (activeIds, _) = resolveOutgoingEdges(res.node, outgoing, outcome)
                    outgoing.forEach { e ->
                        resolvedEdges.add(e.id)
                        edgeState[e.id] = (e.id in activeIds) ||
                            (!outcome.isSuccess && res.node.config["continueOnError"] == "true" && !e.conditionLabel.equals("error", true))
                    }
                }
            }

            return WorkflowRunResult(
                executionId = executionId,
                status = if (branchErrors.isEmpty()) "SUCCESS" else "FAILED",
                logs = logs,
                totalDurationMs = System.currentTimeMillis() - totalStart,
                errorSummary = if (branchErrors.isEmpty()) null else branchErrors.joinToString(" | ")
            )
        }
    }

    suspend fun runWorkflow(
        workflow: WorkflowDoc,
        agents: List<AiAgentDoc>,
        credentials: List<CredentialMetaDoc>,
        resumeFromNodeIndex: Int = 0,
        existingLogs: List<NodeExecutionLog> = emptyList(),
        existingExecutionId: String? = null,
        bypassApprovalOnce: Boolean = false,
        allWorkflows: List<WorkflowDoc> = emptyList(),
        depth: Int = 0,
        isCancelled: () -> Boolean = { false },
        onProgress: suspend (NodeExecutionLog) -> Unit = {}
    ): WorkflowRunResult {
        val executionId = existingExecutionId ?: "exec_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val knownSecrets = vault.allStoredSecrets()
        return executeGraph(
            executionId = executionId,
            nodes = workflow.parsedNodes(),
            edges = workflow.parsedEdges(),
            workflowRequiresApproval = workflow.requiresApproval,
            resumeFromNodeIndex = resumeFromNodeIndex,
            existingLogs = existingLogs,
            bypassApprovalOnce = bypassApprovalOnce,
            knownSecrets = knownSecrets,
            isCancelled = isCancelled,
            onProgress = onProgress,
            nodeExecutor = { node, ctx, last ->
                executeNode(node, ctx, last, agents, credentials, knownSecrets, allWorkflows, depth, isCancelled)
            }
        )
    }

    private suspend fun executeNode(
        node: WorkflowNode,
        ctx: Map<String, Map<String, String>>,
        lastOutput: String,
        agents: List<AiAgentDoc>,
        credentials: List<CredentialMetaDoc>,
        knownSecrets: List<String>,
        allWorkflows: List<WorkflowDoc>,
        depth: Int,
        isCancelled: () -> Boolean
    ): NodeExecOutcome {
        return when (node.type) {
            NodeType.MANUAL_TRIGGER,
            NodeType.WEBHOOK_TRIGGER,
            NodeType.SCHEDULE_TRIGGER,
            NodeType.GMAIL_TRIGGER -> {
                val sample = node.config["samplePayload"]?.ifBlank {
                    """{"trigger":"${node.type.name}","status":"received"}"""
                } ?: """{"trigger":"${node.type.name}","status":"received"}"""
                NodeExecOutcome(
                    isSuccess = true,
                    inputPreview = node.type.title,
                    outputPreview = sample,
                    fields = mapOf("body" to sample, "output" to sample)
                )
            }

            NodeType.HTTP_REQUEST, NodeType.CUSTOM_CONNECTOR -> {
                val url = interpolateTemplate(node.config["url"].orEmpty(), ctx, lastOutput)
                val draft = HttpRequestDraft(
                    method = node.config["method"] ?: "GET",
                    url = url,
                    headersText = node.config["headers"].orEmpty(),
                    bodyJson = interpolateTemplate(node.config["body"].orEmpty(), ctx, lastOutput),
                    authType = node.config["authType"] ?: "NONE",
                    credentialId = node.config["credentialId"].orEmpty(),
                    jsonPathExpr = node.config["jsonPath"].orEmpty(),
                    timeoutSec = node.timeoutSec,
                    retryCount = node.retryCount
                )
                val res = apiClient.execute(draft)
                val text = if (res.extractedValue.isNotBlank()) res.extractedValue else res.bodyRedacted
                NodeExecOutcome(
                    isSuccess = res.isSuccess,
                    inputPreview = "${draft.method} $url",
                    outputPreview = text.take(2500),
                    fields = mapOf("body" to res.bodyRedacted.take(2500), "output" to text.take(2500), "status" to res.statusCode.toString()),
                    error = res.errorMessage
                )
            }

            NodeType.AI_PROMPT -> {
                val prompt = interpolateTemplate(
                    node.config["prompt"]?.ifBlank { "Summarize clearly: {{last}}" } ?: "Summarize clearly: {{last}}",
                    ctx,
                    lastOutput
                )
                val safeInput = SecretRedactor.wrapUntrusted("workflow_node_input", prompt)
                val aiRes = geminiAi.runTextPrompt(safeInput)
                if (aiRes.isSuccess) {
                    val out = aiRes.getOrThrow()
                    NodeExecOutcome(true, prompt.take(600), out.take(2500), mapOf("output" to out, "body" to out))
                } else {
                    NodeExecOutcome(false, prompt.take(600), "", error = aiRes.exceptionOrNull()?.message ?: "AI execution failed.")
                }
            }

            NodeType.AI_AGENT -> {
                val agentId = node.config["agentId"].orEmpty()
                val agent = agents.firstOrNull { it.id == agentId } ?: agents.firstOrNull()
                if (agent == null) {
                    return NodeExecOutcome(false, "No agent configured", "", error = "Create an AI agent in Agent Studio first.")
                }
                val task = interpolateTemplate(node.config["task"]?.ifBlank { lastOutput } ?: lastOutput, ctx, lastOutput)
                val res = runAgent(agent, task, credentials)
                if (res.isSuccess) {
                    val out = res.getOrThrow()
                    NodeExecOutcome(true, "${agent.name}: ${task.take(400)}", out.take(2500), mapOf("output" to out, "body" to out))
                } else {
                    NodeExecOutcome(false, agent.name, "", error = res.exceptionOrNull()?.message ?: "Agent call failed.")
                }
            }

            NodeType.TRANSFORM_JSON -> {
                val tpl = node.config["template"]?.ifBlank { lastOutput } ?: lastOutput
                val result = interpolateTemplate(tpl, ctx, lastOutput)
                NodeExecOutcome(true, lastOutput.take(400), result.take(2500), mapOf("output" to result, "body" to result))
            }

            NodeType.IF_CONDITION -> {
                val (matched, expr) = evaluateCondition(node.config, ctx, lastOutput)
                val out = if (matched) "TRUE" else "FALSE"
                NodeExecOutcome(true, expr, out, mapOf("output" to out, "result" to out, "body" to lastOutput), routeDecision = out)
            }

            NodeType.SWITCH -> {
                val rawExpr = node.config["expression"]?.ifBlank { lastOutput } ?: lastOutput
                val value = interpolateTemplate(rawExpr, ctx, lastOutput).trim()
                NodeExecOutcome(
                    isSuccess = true,
                    inputPreview = "SWITCH($value)",
                    outputPreview = value,
                    fields = mapOf("output" to value, "case" to value, "body" to lastOutput),
                    routeDecision = value
                )
            }

            NodeType.SUB_WORKFLOW -> {
                if (depth >= MAX_SUB_WORKFLOW_DEPTH) {
                    return NodeExecOutcome(false, "Sub-workflow depth exceeded", "", error = "Max chaining depth ($MAX_SUB_WORKFLOW_DEPTH) exceeded.")
                }
                val targetId = node.config["targetWorkflowId"].orEmpty()
                val target = allWorkflows.firstOrNull { it.id == targetId }
                    ?: return NodeExecOutcome(false, targetId, "", error = "Target sub-workflow '$targetId' not found.")
                val sub = runWorkflow(
                    workflow = target,
                    agents = agents,
                    credentials = credentials,
                    allWorkflows = allWorkflows,
                    depth = depth + 1,
                    isCancelled = isCancelled
                )
                val finalOut = sub.logs.lastOrNull { it.status == "SUCCESS" }?.outputPreview.orEmpty()
                NodeExecOutcome(
                    isSuccess = sub.status == "SUCCESS",
                    inputPreview = "Chain → ${target.name}",
                    outputPreview = finalOut,
                    fields = mapOf("output" to finalOut, "body" to finalOut, "status" to sub.status),
                    error = sub.errorSummary.orEmpty()
                )
            }

            NodeType.WAIT_DELAY -> {
                val ms = (node.config["seconds"]?.toLongOrNull() ?: 1L).coerceIn(0L, 5L) * 1000L
                delay(ms)
                NodeExecOutcome(true, "Wait ${ms}ms", lastOutput, mapOf("output" to lastOutput, "body" to lastOutput))
            }

            NodeType.APPROVAL_GATE -> {
                NodeExecOutcome(true, "Approved by user", lastOutput, mapOf("output" to lastOutput, "body" to lastOutput))
            }

            NodeType.SHEETS_APPEND, NodeType.TELEGRAM_NOTIFY, NodeType.GMAIL_SEND -> {
                val preview = interpolateTemplate(
                    node.config["text"] ?: node.config["body"] ?: node.config["row"] ?: lastOutput,
                    ctx,
                    lastOutput
                )
                val providerNote = when (node.type) {
                    NodeType.TELEGRAM_NOTIFY -> "PREVIEW ONLY — Telegram Bot API dispatch requires bot token & chatId in Vault or Desktop Backend."
                    NodeType.GMAIL_SEND -> "PREVIEW ONLY — Gmail delivery requires Google OAuth gmail.send scope."
                    else -> "PREVIEW ONLY — Google Sheets write requires Google OAuth spreadsheets scope."
                }
                NodeExecOutcome(
                    isSuccess = true,
                    inputPreview = SecretRedactor.redact(preview.take(400), knownSecrets),
                    outputPreview = "$providerNote\n\nPayload:\n${preview.take(1200)}",
                    fields = mapOf("output" to preview, "body" to preview)
                )
            }
        }
    }

    suspend fun runAgent(
        agent: AiAgentDoc,
        userInput: String,
        credentials: List<CredentialMetaDoc>
    ): Result<String> {
        val wrapped = SecretRedactor.wrapUntrusted("agent_task_input", userInput)
        val system = buildString {
            append(agent.systemInstructions.ifBlank { "You are a disciplined, factual enterprise automation agent." })
            append("\nAllowed tools: ${agent.allowedTools.joinToString(", ").ifEmpty { "none (text reasoning only)" }}.")
            append("\nNever fabricate credentials, facts, or external actions.")
        }
        return when (agent.provider) {
            "GEMINI" -> geminiAi.runTextPrompt("$system\n\nObjective: ${agent.objective}\n\n$wrapped")
            "OPENAI" -> {
                val cred = credentials.firstOrNull { it.provider.equals("openai", true) && it.status == "ACTIVE" }
                    ?: return Result.failure(IllegalStateException("Add your OpenAI BYOK API key in the Credential Vault first."))
                val secret = vault.readSecret(cred.id)
                    ?: return Result.failure(IllegalStateException("OpenAI key missing from on-device vault."))
                apiClient.callOpenAiCompatible(
                    "https://api.openai.com/v1", secret, agent.modelName, system, wrapped,
                    agent.temperature, agent.maxTokens.toInt()
                )
            }
            "GROQ" -> {
                val cred = credentials.firstOrNull { it.provider.equals("groq", true) && it.status == "ACTIVE" }
                    ?: return Result.failure(IllegalStateException("Add your Groq BYOK API key in the Credential Vault first."))
                val secret = vault.readSecret(cred.id)
                    ?: return Result.failure(IllegalStateException("Groq key missing from on-device vault."))
                apiClient.callOpenAiCompatible(
                    "https://api.groq.com/openai/v1", secret, agent.modelName, system, wrapped,
                    agent.temperature, agent.maxTokens.toInt()
                )
            }
            "ANTHROPIC" -> {
                val cred = credentials.firstOrNull { it.provider.equals("anthropic", true) && it.status == "ACTIVE" }
                    ?: return Result.failure(IllegalStateException("Add your Anthropic BYOK API key in the Credential Vault first."))
                val secret = vault.readSecret(cred.id)
                    ?: return Result.failure(IllegalStateException("Anthropic key missing from on-device vault."))
                apiClient.callAnthropic(secret, agent.modelName, system, wrapped, agent.maxTokens.toInt())
            }
            else -> Result.failure(IllegalStateException("Provider '${agent.provider}' requires a configured BYOK key."))
        }
    }
}
