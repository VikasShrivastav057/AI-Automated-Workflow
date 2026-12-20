package com.example.data

import android.content.Context
import com.example.R
import com.example.core.OperationType
import com.example.core.SecretRedactor
import com.example.core.handleFirestoreError
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import java.util.UUID

class AiflowRepository(private val db: FirebaseFirestore) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        )
    )

    private val auth = Firebase.auth

    private fun requireUserId(): String =
        auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")

    private fun userRoot(uid: String) = db.collection("users").document(uid)

    private fun <T> observeSubcollection(
        subcollection: String,
        clazz: Class<T>,
        orderByCreatedDesc: Boolean = true
    ): Flow<List<T>> = flow {
        val uid = requireUserId()
        val path = "users/$uid/$subcollection"
        val base = userRoot(uid).collection(subcollection)
        val query = if (orderByCreatedDesc) base.orderBy("createdAt", Query.Direction.DESCENDING) else base
        emitAll(
            query.snapshots()
                .map { snapshot ->
                    snapshot.toObjects(clazz, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
                }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    val toLog = fsError ?: (error as? Exception)
                    if (toLog != null && auth.currentUser?.uid == uid) {
                        handleFirestoreError(toLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    fun observeProfile(): Flow<UserProfileDoc?> = flow {
        val uid = requireUserId()
        val path = "users/$uid/profile/main"
        emitAll(
            userRoot(uid).collection("profile").document("main").snapshots()
                .map { snap -> snap.toObject(UserProfileDoc::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE) }
                .catch { error ->
                    val fsError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (fsError == null && error is CancellationException) throw error
                    if (auth.currentUser?.uid == uid) {
                        handleFirestoreError(fsError ?: error, OperationType.GET, path)
                    }
                    throw error
                }
        )
    }

    fun observeWorkflows(): Flow<List<WorkflowDoc>> =
        observeSubcollection("workflows", WorkflowDoc::class.java)

    fun observeExecutions(): Flow<List<ExecutionDoc>> =
        observeSubcollection("executions", ExecutionDoc::class.java)

    fun observeApprovals(): Flow<List<ApprovalDoc>> =
        observeSubcollection("approvals", ApprovalDoc::class.java)

    fun observeConnectors(): Flow<List<ConnectorDoc>> =
        observeSubcollection("connectors", ConnectorDoc::class.java)

    fun observeCredentials(): Flow<List<CredentialMetaDoc>> =
        observeSubcollection("credentials", CredentialMetaDoc::class.java)

    fun observeAgents(): Flow<List<AiAgentDoc>> =
        observeSubcollection("agents", AiAgentDoc::class.java)

    fun observeAuditLogs(): Flow<List<AuditLogDoc>> =
        observeSubcollection("auditLogs", AuditLogDoc::class.java)

    suspend fun ensureProfileInitialized(displayName: String): Result<Unit> = runFirestoreWrite("profile/main", OperationType.WRITE) { uid ->
        val ref = userRoot(uid).collection("profile").document("main")
        val existing = ref.get().await()
        if (!existing.exists()) {
            val payload = mapOf(
                "userId" to uid,
                "workspaceName" to "AIFlow Studio",
                "displayName" to displayName.take(80),
                "planTier" to "Free",
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
        }
    }

    suspend fun updateWorkspaceName(name: String): Result<Unit> = runFirestoreWrite("profile/main", OperationType.UPDATE) { uid ->
        val clean = name.trim().take(80)
        require(clean.isNotEmpty()) { "Workspace name cannot be empty." }
        userRoot(uid).collection("profile").document("main").update(
            mapOf("workspaceName" to clean, "updatedAt" to FieldValue.serverTimestamp())
        ).await()
        logAuditInternal(uid, "WORKSPACE_UPDATED", clean, "Renamed workspace to $clean", "INFO")
    }

    suspend fun createWorkflow(
        name: String,
        description: String,
        triggerType: String,
        nodes: List<WorkflowNode>,
        edges: List<WorkflowEdge>,
        scheduleExpr: String? = null,
        requiresApproval: Boolean = true,
        missedRunPolicy: String = "SKIP"
    ): Result<String> = runFirestoreResult("workflows", OperationType.CREATE) { uid ->
        val id = "wf_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val safePolicy = if (missedRunPolicy in listOf("SKIP", "RUN_ON_RESUME", "ALERT")) missedRunPolicy else "SKIP"
        val payload = mapOf(
            "userId" to uid,
            "name" to name.trim().ifEmpty { "Untitled Workflow" }.take(100),
            "description" to description.trim().take(500),
            "status" to "DRAFT",
            "triggerType" to triggerType,
            "scheduleExpr" to scheduleExpr?.take(80),
            "missedRunPolicy" to safePolicy,
            "nodesJson" to WorkflowCodec.encodeNodes(nodes).take(120_000),
            "edgesJson" to WorkflowCodec.encodeEdges(edges).take(40_000),
            "version" to 1L,
            "runCount" to 0L,
            "lastRunStatus" to "NEVER",
            "requiresApproval" to requiresApproval,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        ).filterValues { it != null }
        userRoot(uid).collection("workflows").document(id).set(payload).await()
        logAuditInternal(uid, "WORKFLOW_CREATED", id, "Created workflow '${name.take(60)}'", "INFO")
        id
    }

    suspend fun updateWorkflowGraph(
        workflowId: String,
        name: String,
        description: String,
        triggerType: String,
        nodes: List<WorkflowNode>,
        edges: List<WorkflowEdge>,
        nextVersion: Long,
        status: String,
        requiresApproval: Boolean,
        scheduleExpr: String? = null,
        missedRunPolicy: String = "SKIP"
    ): Result<Unit> = runFirestoreWrite("workflows/$workflowId", OperationType.UPDATE) { uid ->
        val safePolicy = if (missedRunPolicy in listOf("SKIP", "RUN_ON_RESUME", "ALERT")) missedRunPolicy else "SKIP"
        val updates = mutableMapOf<String, Any>(
            "name" to name.trim().ifEmpty { "Untitled Workflow" }.take(100),
            "description" to description.trim().take(500),
            "triggerType" to triggerType,
            "missedRunPolicy" to safePolicy,
            "nodesJson" to WorkflowCodec.encodeNodes(nodes).take(120_000),
            "edgesJson" to WorkflowCodec.encodeEdges(edges).take(40_000),
            "version" to nextVersion.coerceIn(1L, 10000L),
            "status" to status,
            "requiresApproval" to requiresApproval,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (!scheduleExpr.isNullOrBlank()) {
            updates["scheduleExpr"] = scheduleExpr.take(80)
        }
        userRoot(uid).collection("workflows").document(workflowId).update(updates).await()
    }

    suspend fun setWorkflowStatus(workflowId: String, status: String): Result<Unit> =
        runFirestoreWrite("workflows/$workflowId", OperationType.UPDATE) { uid ->
            userRoot(uid).collection("workflows").document(workflowId).update(
                mapOf("status" to status, "updatedAt" to FieldValue.serverTimestamp())
            ).await()
            logAuditInternal(uid, "WORKFLOW_STATUS", workflowId, "Set status to $status", "INFO")
        }

    suspend fun recordWorkflowRunMeta(workflowId: String, lastRunStatus: String): Result<Unit> =
        runFirestoreWrite("workflows/$workflowId", OperationType.UPDATE) { uid ->
            userRoot(uid).collection("workflows").document(workflowId).update(
                mapOf(
                    "runCount" to FieldValue.increment(1L),
                    "lastRunStatus" to lastRunStatus,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        }

    suspend fun deleteWorkflow(workflowId: String): Result<Unit> =
        runFirestoreWrite("workflows/$workflowId", OperationType.DELETE) { uid ->
            userRoot(uid).collection("workflows").document(workflowId).delete().await()
            logAuditInternal(uid, "WORKFLOW_DELETED", workflowId, "Deleted workflow", "WARN")
        }

    suspend fun saveExecution(
        executionId: String,
        workflowId: String,
        workflowName: String,
        mode: String,
        status: String,
        triggerSummary: String,
        logs: List<NodeExecutionLog>,
        totalDurationMs: Long,
        idempotencyKey: String,
        errorSummary: String? = null
    ): Result<Unit> = runFirestoreWrite("executions/$executionId", OperationType.CREATE) { uid ->
        val payload = mapOf(
            "userId" to uid,
            "workflowId" to workflowId.take(128),
            "workflowName" to workflowName.take(100),
            "mode" to mode,
            "status" to status,
            "triggerSummary" to SecretRedactor.redact(triggerSummary).take(300),
            "nodeLogsJson" to WorkflowCodec.encodeNodeLogs(logs).take(120_000),
            "totalDurationMs" to totalDurationMs.coerceAtLeast(0L),
            "errorSummary" to errorSummary?.let { SecretRedactor.redact(it).take(1000) },
            "idempotencyKey" to idempotencyKey.take(128),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        ).filterValues { it != null }
        userRoot(uid).collection("executions").document(executionId).set(payload).await()
    }

    suspend fun updateExecution(
        executionId: String,
        status: String,
        logs: List<NodeExecutionLog>,
        totalDurationMs: Long,
        errorSummary: String? = null
    ): Result<Unit> = runFirestoreWrite("executions/$executionId", OperationType.UPDATE) { uid ->
        val updates = mutableMapOf<String, Any>(
            "status" to status,
            "nodeLogsJson" to WorkflowCodec.encodeNodeLogs(logs).take(120_000),
            "totalDurationMs" to totalDurationMs.coerceAtLeast(0L),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (!errorSummary.isNullOrBlank()) {
            updates["errorSummary"] = SecretRedactor.redact(errorSummary).take(1000)
        }
        userRoot(uid).collection("executions").document(executionId).update(updates).await()
    }

    suspend fun createApproval(
        executionId: String,
        workflowId: String,
        workflowName: String,
        nodeId: String,
        nodeLabel: String,
        sideEffectLevel: SideEffectLevel,
        payloadPreview: String
    ): Result<String> = runFirestoreResult("approvals", OperationType.CREATE) { uid ->
        val id = "apr_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val level = if (sideEffectLevel == SideEffectLevel.READ) "EXTERNAL_MESSAGE" else sideEffectLevel.name
        val payload = mapOf(
            "userId" to uid,
            "executionId" to executionId.take(128),
            "workflowId" to workflowId.take(128),
            "workflowName" to workflowName.take(100),
            "nodeId" to nodeId.take(128),
            "nodeLabel" to nodeLabel.take(100),
            "sideEffectLevel" to level,
            "payloadPreview" to SecretRedactor.redact(payloadPreview).take(20_000),
            "status" to "PENDING",
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        userRoot(uid).collection("approvals").document(id).set(payload).await()
        logAuditInternal(uid, "APPROVAL_REQUESTED", id, "Paused $workflowName at '$nodeLabel'", "WARN")
        id
    }

    suspend fun decideApproval(approvalId: String, approved: Boolean, note: String): Result<Unit> =
        runFirestoreWrite("approvals/$approvalId", OperationType.UPDATE) { uid ->
            val status = if (approved) "APPROVED" else "REJECTED"
            val updates = mutableMapOf<String, Any>(
                "status" to status,
                "updatedAt" to FieldValue.serverTimestamp()
            )
            if (note.isNotBlank()) updates["decisionNote"] = note.trim().take(500)
            userRoot(uid).collection("approvals").document(approvalId).update(updates).await()
            logAuditInternal(uid, "APPROVAL_$status", approvalId, note.ifBlank { "Decision: $status" }, "SECURITY")
        }

    suspend fun saveConnector(
        key: String,
        name: String,
        category: String,
        description: String,
        baseUrl: String,
        authType: String,
        actions: List<ConnectorActionDef>,
        status: String,
        source: String
    ): Result<String> = runFirestoreResult("connectors", OperationType.CREATE) { uid ->
        val safeKey = key.lowercase().replace(Regex("[^a-z0-9_\\-]"), "_").take(60).ifEmpty { "custom_api" }
        val docId = "conn_$safeKey"
        val ref = userRoot(uid).collection("connectors").document(docId)
        val snap = ref.get().await()
        if (snap.exists()) {
            ref.update(
                mapOf(
                    "name" to name.take(100),
                    "category" to category,
                    "description" to description.take(500),
                    "baseUrl" to baseUrl.take(500),
                    "authType" to authType,
                    "actionsJson" to WorkflowCodec.encodeActions(actions).take(100_000),
                    "status" to status,
                    "source" to source,
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } else {
            val payload = mapOf(
                "userId" to uid,
                "key" to safeKey,
                "name" to name.take(100),
                "category" to category,
                "description" to description.take(500),
                "baseUrl" to baseUrl.take(500),
                "authType" to authType,
                "actionsJson" to WorkflowCodec.encodeActions(actions).take(100_000),
                "status" to status,
                "source" to source,
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
        }
        logAuditInternal(uid, "CONNECTOR_SAVED", safeKey, "Connector '$name' ($source) -> $status", "INFO")
        docId
    }

    suspend fun saveCredentialMeta(
        credentialId: String,
        provider: String,
        label: String,
        authType: String,
        keyHint: String,
        scopes: String
    ): Result<Unit> = runFirestoreWrite("credentials/$credentialId", OperationType.WRITE) { uid ->
        val ref = userRoot(uid).collection("credentials").document(credentialId)
        val snap = ref.get().await()
        if (snap.exists()) {
            val nextVersion = (snap.getLong("keyVersion") ?: 1L) + 1L
            ref.update(
                mapOf(
                    "label" to label.trim().take(80),
                    "authType" to authType,
                    "keyHint" to keyHint.take(24),
                    "keyVersion" to nextVersion,
                    "status" to "ACTIVE",
                    "scopes" to scopes.take(300),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
            logAuditInternal(uid, "CREDENTIAL_ROTATED", provider, "Rotated key v$nextVersion ($keyHint)", "SECURITY")
        } else {
            val payload = mapOf(
                "userId" to uid,
                "provider" to provider.trim().take(60),
                "label" to label.trim().take(80),
                "authType" to authType,
                "keyHint" to keyHint.take(24),
                "keyVersion" to 1L,
                "status" to "ACTIVE",
                "scopes" to scopes.take(300),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
            logAuditInternal(uid, "CREDENTIAL_ADDED", provider, "Added encrypted key ($keyHint)", "SECURITY")
        }
    }

    suspend fun revokeCredentialMeta(credentialId: String, provider: String): Result<Unit> =
        runFirestoreWrite("credentials/$credentialId", OperationType.DELETE) { uid ->
            userRoot(uid).collection("credentials").document(credentialId).delete().await()
            logAuditInternal(uid, "CREDENTIAL_REVOKED", provider, "Revoked and erased vault secret", "SECURITY")
        }

    suspend fun saveAgent(
        agentId: String?,
        name: String,
        description: String,
        objective: String,
        systemInstructions: String,
        provider: String,
        modelName: String,
        temperature: Double,
        maxTokens: Long,
        allowedTools: List<String>,
        requiresApproval: Boolean,
        executionBudgetUsd: Double
    ): Result<String> = runFirestoreResult("agents", OperationType.WRITE) { uid ->
        val id = agentId?.takeIf { it.isNotBlank() } ?: "agt_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val ref = userRoot(uid).collection("agents").document(id)
        val cleanTools = allowedTools.filter { it.isNotBlank() }.take(20)
        if (!agentId.isNullOrBlank()) {
            ref.update(
                mapOf(
                    "name" to name.trim().take(80),
                    "description" to description.trim().take(500),
                    "objective" to objective.trim().take(1000),
                    "systemInstructions" to systemInstructions.trim().take(8000),
                    "provider" to provider,
                    "modelName" to modelName.trim().take(80),
                    "temperature" to temperature.coerceIn(0.0, 2.0),
                    "maxTokens" to maxTokens.coerceIn(64L, 16384L),
                    "allowedTools" to cleanTools,
                    "requiresApproval" to requiresApproval,
                    "executionBudgetUsd" to executionBudgetUsd.coerceIn(0.0, 1000.0),
                    "updatedAt" to FieldValue.serverTimestamp()
                )
            ).await()
        } else {
            val payload = mapOf(
                "userId" to uid,
                "name" to name.trim().ifEmpty { "Untitled Agent" }.take(80),
                "description" to description.trim().take(500),
                "objective" to objective.trim().take(1000),
                "systemInstructions" to systemInstructions.trim().take(8000),
                "provider" to provider,
                "modelName" to modelName.trim().take(80),
                "temperature" to temperature.coerceIn(0.0, 2.0),
                "maxTokens" to maxTokens.coerceIn(64L, 16384L),
                "allowedTools" to cleanTools,
                "requiresApproval" to requiresApproval,
                "executionBudgetUsd" to executionBudgetUsd.coerceIn(0.0, 1000.0),
                "createdAt" to FieldValue.serverTimestamp(),
                "updatedAt" to FieldValue.serverTimestamp()
            )
            ref.set(payload).await()
        }
        logAuditInternal(uid, "AGENT_SAVED", id, "Saved agent '$name' ($provider/$modelName)", "INFO")
        id
    }

    suspend fun deleteAgent(agentId: String): Result<Unit> =
        runFirestoreWrite("agents/$agentId", OperationType.DELETE) { uid ->
            userRoot(uid).collection("agents").document(agentId).delete().await()
        }

    suspend fun logAudit(action: String, target: String, summary: String, severity: String = "INFO") {
        val uid = auth.currentUser?.uid ?: return
        try {
            logAuditInternal(uid, action, target, summary, severity)
        } catch (_: Exception) { }
    }

    private suspend fun logAuditInternal(uid: String, action: String, target: String, summary: String, severity: String) {
        val id = "log_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val payload = mapOf(
            "userId" to uid,
            "action" to action.take(100),
            "target" to target.take(200),
            "summary" to SecretRedactor.redact(summary).take(1000),
            "severity" to severity,
            "createdAt" to FieldValue.serverTimestamp()
        )
        userRoot(uid).collection("auditLogs").document(id).set(payload).await()
    }

    private suspend fun runFirestoreWrite(
        relPath: String,
        op: OperationType,
        block: suspend (uid: String) -> Unit
    ): Result<Unit> = runFirestoreResult(relPath, op) { uid -> block(uid) }

    private suspend fun <T> runFirestoreResult(
        relPath: String,
        op: OperationType,
        block: suspend (uid: String) -> T
    ): Result<T> {
        var fullPath = "users/${auth.currentUser?.uid ?: "unauthenticated"}/$relPath"
        return try {
            val uid = requireUserId()
            fullPath = "users/$uid/$relPath"
            Result.success(block(uid))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, op, fullPath)
            Result.failure(e)
        }
    }
}
