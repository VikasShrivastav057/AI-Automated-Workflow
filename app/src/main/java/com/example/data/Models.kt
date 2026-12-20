package com.example.data

import androidx.annotation.Keep
import com.google.firebase.Timestamp
import com.google.firebase.firestore.DocumentId
import com.google.firebase.firestore.IgnoreExtraProperties
import com.google.firebase.firestore.ServerTimestamp
import org.json.JSONArray
import org.json.JSONObject

// --- Firestore Persisted Models (1:1 parity with firestore.rules) ---

@Keep
@IgnoreExtraProperties
data class UserProfileDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val workspaceName: String = "Personal Workspace",
    val displayName: String = "",
    val planTier: String = "Free",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class WorkflowDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val description: String = "",
    val status: String = "DRAFT", // DRAFT, ACTIVE, PAUSED
    val triggerType: String = "MANUAL", // MANUAL, WEBHOOK, SCHEDULE, GMAIL, SHEETS, TELEGRAM
    val scheduleExpr: String? = null,
    val missedRunPolicy: String = "SKIP", // SKIP, RUN_ON_RESUME, ALERT
    val nodesJson: String = "[]",
    val edgesJson: String = "[]",
    val version: Long = 1L,
    val runCount: Long = 0L,
    val lastRunStatus: String = "NEVER", // NEVER, SUCCESS, FAILED, AWAITING_APPROVAL, RUNNING
    val requiresApproval: Boolean = true,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedNodes(): List<WorkflowNode> = WorkflowCodec.decodeNodes(nodesJson)
    fun parsedEdges(): List<WorkflowEdge> = WorkflowCodec.decodeEdges(edgesJson)
}

@Keep
@IgnoreExtraProperties
data class ExecutionDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val workflowId: String = "",
    val workflowName: String = "",
    val mode: String = "TEST", // TEST, LIVE
    val status: String = "RUNNING", // RUNNING, AWAITING_APPROVAL, SUCCESS, FAILED, CANCELLED
    val triggerSummary: String = "",
    val nodeLogsJson: String = "[]",
    val totalDurationMs: Long = 0L,
    val errorSummary: String? = null,
    val idempotencyKey: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedLogs(): List<NodeExecutionLog> = WorkflowCodec.decodeNodeLogs(nodeLogsJson)
}

@Keep
@IgnoreExtraProperties
data class ApprovalDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val executionId: String = "",
    val workflowId: String = "",
    val workflowName: String = "",
    val nodeId: String = "",
    val nodeLabel: String = "",
    val sideEffectLevel: String = "EXTERNAL_MESSAGE", // WRITE, DESTRUCTIVE, EXTERNAL_MESSAGE
    val payloadPreview: String = "",
    val status: String = "PENDING", // PENDING, APPROVED, REJECTED
    val decisionNote: String? = null,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class ConnectorDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val key: String = "",
    val name: String = "",
    val category: String = "API", // API, AI, COMMUNICATION, PRODUCTIVITY, CRM, DATABASE, WEB, CAREER
    val description: String = "",
    val baseUrl: String = "",
    val authType: String = "NONE", // NONE, API_KEY, BEARER, BASIC, CUSTOM_HEADER, OAUTH2
    val actionsJson: String = "[]",
    val status: String = "AVAILABLE", // CONNECTED, AVAILABLE, ERROR
    val source: String = "CUSTOM", // NATIVE, CUSTOM, OPENAPI, AI_BUILT, MCP
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
) {
    fun parsedActions(): List<ConnectorActionDef> = WorkflowCodec.decodeActions(actionsJson)
}

@Keep
@IgnoreExtraProperties
data class CredentialMetaDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val provider: String = "",
    val label: String = "",
    val authType: String = "API_KEY", // API_KEY, BEARER, BASIC, CUSTOM_HEADER, OAUTH2
    val keyHint: String = "",
    val keyVersion: Long = 1L,
    val status: String = "ACTIVE", // ACTIVE, NEEDS_ROTATION, REVOKED
    val scopes: String = "",
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AiAgentDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val name: String = "",
    val description: String = "",
    val objective: String = "",
    val systemInstructions: String = "",
    val provider: String = "GEMINI", // GEMINI, OPENAI, ANTHROPIC, GROQ, MISTRAL
    val modelName: String = "gemini-4-hydrogen",
    val temperature: Double = 0.3,
    val maxTokens: Long = 2048L,
    val allowedTools: List<String> = emptyList(),
    val requiresApproval: Boolean = true,
    val executionBudgetUsd: Double = 1.0,
    @ServerTimestamp val createdAt: Timestamp? = null,
    @ServerTimestamp val updatedAt: Timestamp? = null
)

@Keep
@IgnoreExtraProperties
data class AuditLogDoc(
    @DocumentId val id: String = "",
    val userId: String = "",
    val action: String = "",
    val target: String = "",
    val summary: String = "",
    val severity: String = "INFO", // INFO, WARN, SECURITY
    @ServerTimestamp val createdAt: Timestamp? = null
)

// --- In-Memory Graph & Engine Models ---

enum class NodeCategory(val label: String) {
    TRIGGER("Trigger"),
    AI("AI"),
    API("Web & API"),
    DATA("Data"),
    LOGIC("Logic"),
    ACTION("Action")
}

enum class SideEffectLevel(val label: String, val requiresApprovalDefault: Boolean) {
    READ("READ", false),
    WRITE("WRITE", false),
    DESTRUCTIVE("DESTRUCTIVE", true),
    EXTERNAL_MESSAGE("EXTERNAL_MESSAGE", true)
}

enum class NodeType(
    val title: String,
    val category: NodeCategory,
    val sideEffect: SideEffectLevel,
    val description: String
) {
    MANUAL_TRIGGER("Manual Trigger", NodeCategory.TRIGGER, SideEffectLevel.READ, "Start run manually with test JSON payload."),
    WEBHOOK_TRIGGER("Webhook Trigger", NodeCategory.TRIGGER, SideEffectLevel.READ, "Receive signed inbound HTTP POST events."),
    SCHEDULE_TRIGGER("Schedule (Cron)", NodeCategory.TRIGGER, SideEffectLevel.READ, "Run on a recurring cron expression."),
    GMAIL_TRIGGER("Gmail New Email", NodeCategory.TRIGGER, SideEffectLevel.READ, "Trigger on matching inbox messages (OAuth required)."),
    HTTP_REQUEST("HTTP / API Request", NodeCategory.API, SideEffectLevel.READ, "Call any authorised REST API with SSRF protection."),
    AI_PROMPT("AI Reasoning (Gemini / BYOK)", NodeCategory.AI, SideEffectLevel.READ, "Summarize, classify, extract, or draft via AI."),
    AI_AGENT("AI Agent Step", NodeCategory.AI, SideEffectLevel.READ, "Run a configured bounded agent from Studio."),
    TRANSFORM_JSON("Transform / Map", NodeCategory.DATA, SideEffectLevel.READ, "Map fields with {{node.path}} expressions."),
    IF_CONDITION("IF Condition", NodeCategory.LOGIC, SideEffectLevel.READ, "Branch execution along TRUE or FALSE edges with AND/OR logic."),
    SWITCH("Switch / Router", NodeCategory.LOGIC, SideEffectLevel.READ, "Route execution to matching case branch or default edge."),
    SUB_WORKFLOW("Chain Sub-Workflow", NodeCategory.LOGIC, SideEffectLevel.READ, "Invoke another workflow by ID and pass output downstream."),
    WAIT_DELAY("Wait / Delay", NodeCategory.LOGIC, SideEffectLevel.READ, "Pause workflow execution for bounded duration."),
    APPROVAL_GATE("Approval Gate", NodeCategory.LOGIC, SideEffectLevel.EXTERNAL_MESSAGE, "Pause run and request human approval before continuing."),
    SHEETS_APPEND("Google Sheets Append", NodeCategory.ACTION, SideEffectLevel.WRITE, "Append structured row data to Google Sheets."),
    TELEGRAM_NOTIFY("Telegram Notify", NodeCategory.ACTION, SideEffectLevel.EXTERNAL_MESSAGE, "Send notification via Telegram Bot API."),
    GMAIL_SEND("Gmail Draft / Send", NodeCategory.ACTION, SideEffectLevel.EXTERNAL_MESSAGE, "Prepare or send email response with approval gate."),
    CUSTOM_CONNECTOR("Custom Connector", NodeCategory.API, SideEffectLevel.WRITE, "Invoke an imported OpenAPI or AI-built connector.");

    companion object {
        fun safeParse(raw: String): NodeType =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: TRANSFORM_JSON
    }
}

data class WorkflowNode(
    val id: String,
    val type: NodeType,
    val label: String,
    val config: Map<String, String> = emptyMap(),
    val sideEffect: SideEffectLevel = type.sideEffect,
    val retryCount: Int = 1,
    val timeoutSec: Int = 20
)

data class WorkflowEdge(
    val id: String,
    val fromNodeId: String,
    val toNodeId: String,
    val conditionLabel: String = ""
)

data class NodeExecutionLog(
    val nodeId: String,
    val label: String,
    val typeName: String,
    val status: String, // SUCCESS, FAILED, AWAITING_APPROVAL, SKIPPED
    val durationMs: Long,
    val inputPreview: String,
    val outputPreview: String,
    val error: String = ""
)

data class ConnectorActionDef(
    val id: String,
    val name: String,
    val method: String,
    val path: String,
    val description: String = "",
    val sideEffect: SideEffectLevel = SideEffectLevel.READ
)

data class HttpRequestDraft(
    val method: String = "GET",
    val url: String = "https://jsonplaceholder.typicode.com/todos/1",
    val headersText: String = "Accept: application/json",
    val queryParamsText: String = "",
    val bodyJson: String = "",
    val authType: String = "NONE", // NONE, API_KEY, BEARER, BASIC, CUSTOM_HEADER
    val credentialId: String = "",
    val customHeaderName: String = "X-API-Key",
    val jsonPathExpr: String = "$.title",
    val timeoutSec: Int = 15,
    val retryCount: Int = 1
)

data class HttpTestResult(
    val statusCode: Int,
    val durationMs: Long,
    val headersSummary: String,
    val bodyRedacted: String,
    val extractedValue: String,
    val isSuccess: Boolean,
    val errorMessage: String = ""
)

data class NativeConnectorSeed(
    val key: String,
    val name: String,
    val category: String,
    val description: String,
    val baseUrl: String,
    val authType: String,
    val isBeta: Boolean,
    val actions: List<ConnectorActionDef>,
    val docsNote: String
)

data class TemplateDef(
    val id: String,
    val name: String,
    val category: String,
    val description: String,
    val triggerType: String,
    val nodes: List<WorkflowNode>,
    val edges: List<WorkflowEdge>
)

data class GeneratedWorkflowResult(
    val name: String,
    val description: String,
    val triggerType: String,
    val summary: String,
    val missingCredentials: List<String>,
    val nodes: List<WorkflowNode>,
    val edges: List<WorkflowEdge>
)

data class GeneratedConnectorResult(
    val key: String,
    val name: String,
    val category: String,
    val description: String,
    val baseUrl: String,
    val authType: String,
    val actions: List<ConnectorActionDef>,
    val missingInfo: List<String>
)

// --- Safe JSON Codecs ---

object WorkflowCodec {
    fun encodeNodes(nodes: List<WorkflowNode>): String {
        val arr = JSONArray()
        for (node in nodes) {
            val obj = JSONObject()
            obj.put("id", node.id)
            obj.put("type", node.type.name)
            obj.put("label", node.label)
            obj.put("sideEffect", node.sideEffect.name)
            obj.put("retryCount", node.retryCount)
            obj.put("timeoutSec", node.timeoutSec)
            val cfg = JSONObject()
            node.config.forEach { (k, v) -> cfg.put(k, v) }
            obj.put("config", cfg)
            arr.put(obj)
        }
        return arr.toString()
    }

    fun decodeNodes(raw: String): List<WorkflowNode> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val cfgMap = mutableMapOf<String, String>()
                    val cfg = obj.optJSONObject("config")
                    if (cfg != null) {
                        val keys = cfg.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            cfgMap[k] = cfg.optString(k, "")
                        }
                    }
                    val type = NodeType.safeParse(obj.optString("type", "TRANSFORM_JSON"))
                    val sideEffect = SideEffectLevel.entries.firstOrNull {
                        it.name.equals(obj.optString("sideEffect", ""), ignoreCase = true)
                    } ?: type.sideEffect
                    add(
                        WorkflowNode(
                            id = obj.optString("id", "n_${i + 1}"),
                            type = type,
                            label = obj.optString("label", type.title),
                            config = cfgMap,
                            sideEffect = sideEffect,
                            retryCount = obj.optInt("retryCount", 1).coerceIn(0, 5),
                            timeoutSec = obj.optInt("timeoutSec", 20).coerceIn(5, 120)
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encodeEdges(edges: List<WorkflowEdge>): String {
        val arr = JSONArray()
        for (edge in edges) {
            arr.put(JSONObject().apply {
                put("id", edge.id)
                put("fromNodeId", edge.fromNodeId)
                put("toNodeId", edge.toNodeId)
                put("conditionLabel", edge.conditionLabel)
            })
        }
        return arr.toString()
    }

    fun decodeEdges(raw: String): List<WorkflowEdge> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        WorkflowEdge(
                            id = obj.optString("id", "e_${i + 1}"),
                            fromNodeId = obj.optString("fromNodeId"),
                            toNodeId = obj.optString("toNodeId"),
                            conditionLabel = obj.optString("conditionLabel", "")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encodeNodeLogs(logs: List<NodeExecutionLog>): String {
        val arr = JSONArray()
        for (log in logs) {
            arr.put(JSONObject().apply {
                put("nodeId", log.nodeId)
                put("label", log.label)
                put("typeName", log.typeName)
                put("status", log.status)
                put("durationMs", log.durationMs)
                put("inputPreview", log.inputPreview.take(4000))
                put("outputPreview", log.outputPreview.take(4000))
                put("error", log.error.take(600))
            })
        }
        return arr.toString()
    }

    fun decodeNodeLogs(raw: String): List<NodeExecutionLog> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    add(
                        NodeExecutionLog(
                            nodeId = obj.optString("nodeId"),
                            label = obj.optString("label"),
                            typeName = obj.optString("typeName"),
                            status = obj.optString("status"),
                            durationMs = obj.optLong("durationMs", 0L),
                            inputPreview = obj.optString("inputPreview"),
                            outputPreview = obj.optString("outputPreview"),
                            error = obj.optString("error")
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun encodeActions(actions: List<ConnectorActionDef>): String {
        val arr = JSONArray()
        for (action in actions) {
            arr.put(JSONObject().apply {
                put("id", action.id)
                put("name", action.name)
                put("method", action.method)
                put("path", action.path)
                put("description", action.description)
                put("sideEffect", action.sideEffect.name)
            })
        }
        return arr.toString()
    }

    fun decodeActions(raw: String): List<ConnectorActionDef> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val se = SideEffectLevel.entries.firstOrNull {
                        it.name.equals(obj.optString("sideEffect"), ignoreCase = true)
                    } ?: SideEffectLevel.READ
                    add(
                        ConnectorActionDef(
                            id = obj.optString("id", "act_$i"),
                            name = obj.optString("name", "Action"),
                            method = obj.optString("method", "GET"),
                            path = obj.optString("path", "/"),
                            description = obj.optString("description", ""),
                            sideEffect = se
                        )
                    )
                }
            }
        } catch (_: Exception) {
            emptyList()
        }
    }
}

sealed interface UiState<out T> {
    data object Loading : UiState<Nothing>
    data class Success<T>(val data: T) : UiState<T>
    data class Error(val message: String) : UiState<Nothing>
}
