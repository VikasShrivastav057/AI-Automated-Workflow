package com.example.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.CredentialVault
import com.example.core.SecretRedactor
import com.example.data.AiAgentDoc
import com.example.data.AiflowRepository
import com.example.data.ApprovalDoc
import com.example.data.AuditLogDoc
import com.example.data.CatalogSeeds
import com.example.data.ConnectorDoc
import com.example.data.CredentialMetaDoc
import com.example.data.ExecutionDoc
import com.example.data.GeminiAiService
import com.example.data.GeneratedConnectorResult
import com.example.data.GeneratedWorkflowResult
import com.example.data.HttpRequestDraft
import com.example.data.HttpTestResult
import com.example.data.NativeConnectorSeed
import com.example.data.NodeExecutionLog
import com.example.data.NodeType
import com.example.data.TemplateDef
import com.example.data.UiState
import com.example.data.UniversalApiClient
import com.example.data.UserProfileDoc
import com.example.data.WorkflowDoc
import com.example.data.WorkflowEdge
import com.example.data.WorkflowEngine
import com.example.data.WorkflowNode
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

data class GeminiValidationState(
    val status: String = "IDLE", // IDLE, RUNNING, SUCCESS, FAILED
    val appCheckStatus: String = "NOT_CHECKED",
    val primaryModel: String = GeminiAiService.PRIMARY_MODEL,
    val fallbackModel: String = GeminiAiService.FALLBACK_MODEL,
    val durationMs: Long = 0L,
    val responsePreview: String = "",
    val errorMessage: String = "",
    val checkedAtMs: Long = 0L
)

class AiflowViewModel(
    private val displayName: String,
    private val repo: AiflowRepository,
    private val vault: CredentialVault,
    private val apiClient: UniversalApiClient,
    private val geminiAi: GeminiAiService,
    private val engine: WorkflowEngine,
    private val backupManager: com.example.data.LocalBackupManager
) : ViewModel() {

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    // Reactive Firestore streams with two-tier Flow unwrapping
    val profileState: StateFlow<UiState<UserProfileDoc?>> =
        repo.observeProfile().asUiState("Failed to load workspace profile")

    val workflowsState: StateFlow<UiState<List<WorkflowDoc>>> =
        repo.observeWorkflows().asUiState("Failed to load workflows")

    val executionsState: StateFlow<UiState<List<ExecutionDoc>>> =
        repo.observeExecutions().asUiState("Failed to load execution logs")

    val approvalsState: StateFlow<UiState<List<ApprovalDoc>>> =
        repo.observeApprovals().asUiState("Failed to load approvals")

    val connectorsState: StateFlow<UiState<List<ConnectorDoc>>> =
        repo.observeConnectors().asUiState("Failed to load connectors")

    val credentialsState: StateFlow<UiState<List<CredentialMetaDoc>>> =
        repo.observeCredentials().asUiState("Failed to load credential vault")

    val agentsState: StateFlow<UiState<List<AiAgentDoc>>> =
        repo.observeAgents().asUiState("Failed to load AI agents")

    val auditLogsState: StateFlow<UiState<List<AuditLogDoc>>> =
        repo.observeAuditLogs().asUiState("Failed to load audit logs")

    // Active workflow editor selection
    private val _editingWorkflowId = MutableStateFlow<String?>(null)
    val editingWorkflowId: StateFlow<String?> = _editingWorkflowId.asStateFlow()

    // Execution state for live editor status feedback
    private val _runningWorkflow = MutableStateFlow(false)
    val runningWorkflow: StateFlow<Boolean> = _runningWorkflow.asStateFlow()
    @Volatile
    private var activeCancelRequested = false

    private val _liveNodeStatuses = MutableStateFlow<Map<String, String>>(emptyMap())
    val liveNodeStatuses: StateFlow<Map<String, String>> = _liveNodeStatuses.asStateFlow()

    // Natural Language → Workflow AI builder state
    private val _nlBusy = MutableStateFlow(false)
    val nlBusy: StateFlow<Boolean> = _nlBusy.asStateFlow()
    private val _nlPreview = MutableStateFlow<GeneratedWorkflowResult?>(null)
    val nlPreview: StateFlow<GeneratedWorkflowResult?> = _nlPreview.asStateFlow()
    private val _nlError = MutableStateFlow<String?>(null)
    val nlError: StateFlow<String?> = _nlError.asStateFlow()

    // Universal API Request Builder state
    private val _apiBusy = MutableStateFlow(false)
    val apiBusy: StateFlow<Boolean> = _apiBusy.asStateFlow()
    private val _apiTestResult = MutableStateFlow<HttpTestResult?>(null)
    val apiTestResult: StateFlow<HttpTestResult?> = _apiTestResult.asStateFlow()

    // AI Connector Builder state
    private val _connBuildBusy = MutableStateFlow(false)
    val connBuildBusy: StateFlow<Boolean> = _connBuildBusy.asStateFlow()
    private val _connBuildPreview = MutableStateFlow<GeneratedConnectorResult?>(null)
    val connBuildPreview: StateFlow<GeneratedConnectorResult?> = _connBuildPreview.asStateFlow()
    private val _connBuildError = MutableStateFlow<String?>(null)
    val connBuildError: StateFlow<String?> = _connBuildError.asStateFlow()

    // Agent Playground state
    private val _agentBusy = MutableStateFlow(false)
    val agentBusy: StateFlow<Boolean> = _agentBusy.asStateFlow()
    private val _agentOutput = MutableStateFlow<String?>(null)
    val agentOutput: StateFlow<String?> = _agentOutput.asStateFlow()
    private val _agentError = MutableStateFlow<String?>(null)
    val agentError: StateFlow<String?> = _agentError.asStateFlow()

    // Website Automation Studio state
    private val _webBusy = MutableStateFlow(false)
    val webBusy: StateFlow<Boolean> = _webBusy.asStateFlow()
    private val _webOutput = MutableStateFlow<String?>(null)
    val webOutput: StateFlow<String?> = _webOutput.asStateFlow()
    private val _webError = MutableStateFlow<String?>(null)
    val webError: StateFlow<String?> = _webError.asStateFlow()

    // Optional Career Agent module state
    private val _careerBusy = MutableStateFlow(false)
    val careerBusy: StateFlow<Boolean> = _careerBusy.asStateFlow()
    private val _careerOutput = MutableStateFlow<String?>(null)
    val careerOutput: StateFlow<String?> = _careerOutput.asStateFlow()
    private val _careerError = MutableStateFlow<String?>(null)
    val careerError: StateFlow<String?> = _careerError.asStateFlow()

    // Local Backups & System Health state (v3)
    private val _backups = MutableStateFlow<List<com.example.data.LocalBackupMeta>>(emptyList())
    val backups: StateFlow<List<com.example.data.LocalBackupMeta>> = _backups.asStateFlow()
    private val _healthSnapshot = MutableStateFlow<com.example.core.SystemHealthSnapshot?>(null)
    val healthSnapshot: StateFlow<com.example.core.SystemHealthSnapshot?> = _healthSnapshot.asStateFlow()

    // Multi-Provider AI & Gemini Firebase AI Logic validation state
    private val _geminiValidation = MutableStateFlow(GeminiValidationState())
    val geminiValidation: StateFlow<GeminiValidationState> = _geminiValidation.asStateFlow()

    init {
        viewModelScope.launch {
            repo.ensureProfileInitialized(displayName)
        }
        _backups.value = backupManager.listBackups()
    }

    fun runGeminiValidation() {
        if (_geminiValidation.value.status == "RUNNING") return
        val appCheckState = inspectAppCheckState()
        _geminiValidation.value = GeminiValidationState(
            status = "RUNNING",
            appCheckStatus = appCheckState,
            primaryModel = GeminiAiService.PRIMARY_MODEL,
            fallbackModel = GeminiAiService.FALLBACK_MODEL
        )
        viewModelScope.launch {
            val startMs = System.currentTimeMillis()
            val result = geminiAi.runTextPrompt("Reply with the exact word: VERIFIED")
            val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
            result.onSuccess { text ->
                _geminiValidation.value = GeminiValidationState(
                    status = "SUCCESS",
                    appCheckStatus = appCheckState,
                    primaryModel = GeminiAiService.PRIMARY_MODEL,
                    fallbackModel = GeminiAiService.FALLBACK_MODEL,
                    durationMs = elapsedMs,
                    responsePreview = text.trim().take(120),
                    errorMessage = "",
                    checkedAtMs = System.currentTimeMillis()
                )
                repo.logAudit(
                    action = "GEMINI_VALIDATION_OK",
                    target = GeminiAiService.PRIMARY_MODEL,
                    summary = "Live Firebase AI Logic check passed in ${elapsedMs}ms (appCheck=$appCheckState)",
                    severity = "INFO"
                )
                toast("Gemini AI Logic verified in ${elapsedMs}ms")
            }.onFailure { err ->
                val msg = SecretRedactor.redact(err.message ?: "Gemini validation failed.").take(240)
                _geminiValidation.value = GeminiValidationState(
                    status = "FAILED",
                    appCheckStatus = appCheckState,
                    primaryModel = GeminiAiService.PRIMARY_MODEL,
                    fallbackModel = GeminiAiService.FALLBACK_MODEL,
                    durationMs = elapsedMs,
                    responsePreview = "",
                    errorMessage = msg,
                    checkedAtMs = System.currentTimeMillis()
                )
                repo.logAudit(
                    action = "GEMINI_VALIDATION_FAILED",
                    target = GeminiAiService.PRIMARY_MODEL,
                    summary = "Check failed in ${elapsedMs}ms: $msg",
                    severity = "WARN"
                )
                toast("Gemini check failed")
            }
        }
    }

    private fun inspectAppCheckState(): String = try {
        val instance = com.google.firebase.appcheck.FirebaseAppCheck.getInstance()
        val mode = if (com.example.BuildConfig.DEBUG) "DEBUG_PROVIDER" else "RECAPTCHA_PROVIDER"
        "INITIALIZED ($mode) [${instance.javaClass.simpleName}]"
    } catch (e: Exception) {
        "UNAVAILABLE: ${e.message?.take(80) ?: "not initialized"}"
    }

    companion object {
        val PRESERVED_GEMINI_MODELS = listOf(
            GeminiAiService.PRIMARY_MODEL,
            GeminiAiService.FALLBACK_MODEL
        )
        const val DEFAULT_GROQ_MODEL = "openai/gpt-oss-20b"

        /**
         * Strict provider resolution helper: returns requested provider without
         * silently falling back to another provider unless explicitly enabled.
         */
        fun resolveAgentProvider(
            requestedProvider: String?,
            defaultProvider: String = "GEMINI",
            enabledProviders: Set<String> = setOf("GEMINI", "GROQ"),
            autoSwitch: Boolean = false
        ): Result<String> {
            val target = (requestedProvider?.trim()?.uppercase().orEmpty()).ifBlank {
                defaultProvider.trim().uppercase()
            }
            if (target in enabledProviders) return Result.success(target)
            if (autoSwitch) {
                val fallback = defaultProvider.trim().uppercase()
                if (fallback in enabledProviders) return Result.success(fallback)
            }
            return Result.failure(
                IllegalStateException("Provider '$target' is disabled or unavailable; automatic switching is disabled.")
            )
        }
    }

    private fun <T> Flow<T>.asUiState(fallbackMsg: String): StateFlow<UiState<T>> =
        map<T, UiState<T>> { UiState.Success(it) }
            .catch { error ->
                val fsError = generateSequence(error) { it.cause }
                    .filterIsInstance<FirebaseFirestoreException>()
                    .firstOrNull()
                if (fsError == null && error is CancellationException) throw error
                emit(UiState.Error((fsError ?: error).message ?: fallbackMsg))
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000L),
                initialValue = UiState.Loading
            )

    private fun toast(msg: String) {
        _toastEvents.tryEmit(msg)
    }

    fun openWorkflowEditor(workflowId: String?) {
        _editingWorkflowId.value = workflowId
        _liveNodeStatuses.value = emptyMap()
    }

    fun updateWorkspaceName(name: String) {
        viewModelScope.launch {
            repo.updateWorkspaceName(name)
                .onSuccess { toast("Workspace updated") }
                .onFailure { toast(it.message ?: "Failed to rename workspace") }
        }
    }

    fun createBlankWorkflow(name: String, triggerType: String) {
        val triggerNodeType = when (triggerType) {
            "WEBHOOK" -> NodeType.WEBHOOK_TRIGGER
            "SCHEDULE" -> NodeType.SCHEDULE_TRIGGER
            "GMAIL" -> NodeType.GMAIL_TRIGGER
            else -> NodeType.MANUAL_TRIGGER
        }
        val nodes = listOf(
            WorkflowNode("n1", triggerNodeType, triggerNodeType.title, mapOf("samplePayload" to """{"source":"aiflow","message":"Hello"}""")),
            WorkflowNode("n2", NodeType.AI_PROMPT, "AI Analysis", mapOf("prompt" to "Summarize this event in 2 concise bullets: {{n1.body}}"))
        )
        val edges = listOf(WorkflowEdge("e1", "n1", "n2"))
        viewModelScope.launch {
            repo.createWorkflow(name, "Custom automation workflow", triggerType, nodes, edges)
                .onSuccess { id ->
                    toast("Created '$name'")
                    _editingWorkflowId.value = id
                }
                .onFailure { toast(it.message ?: "Could not create workflow") }
        }
    }

    fun installTemplate(template: TemplateDef) {
        viewModelScope.launch {
            repo.createWorkflow(
                name = template.name,
                description = template.description,
                triggerType = template.triggerType,
                nodes = template.nodes,
                edges = template.edges,
                requiresApproval = true
            ).onSuccess { id ->
                toast("Installed '${template.name}'")
                _editingWorkflowId.value = id
            }.onFailure { toast(it.message ?: "Failed to install template") }
        }
    }

    fun saveWorkflow(
        workflow: WorkflowDoc,
        name: String,
        description: String,
        triggerType: String,
        nodes: List<WorkflowNode>,
        edges: List<WorkflowEdge>,
        status: String = workflow.status,
        requiresApproval: Boolean = workflow.requiresApproval,
        scheduleExpr: String? = workflow.scheduleExpr,
        missedRunPolicy: String = workflow.missedRunPolicy
    ) {
        viewModelScope.launch {
            repo.updateWorkflowGraph(
                workflowId = workflow.id,
                name = name,
                description = description,
                triggerType = triggerType,
                nodes = nodes,
                edges = edges,
                nextVersion = workflow.version + 1L,
                status = status,
                requiresApproval = requiresApproval,
                scheduleExpr = scheduleExpr,
                missedRunPolicy = missedRunPolicy
            ).onSuccess { toast("Saved v${workflow.version + 1L}") }
                .onFailure { toast(it.message ?: "Save failed") }
        }
    }

    fun toggleWorkflowStatus(workflow: WorkflowDoc) {
        val next = if (workflow.status == "ACTIVE") "PAUSED" else "ACTIVE"
        viewModelScope.launch {
            repo.setWorkflowStatus(workflow.id, next)
                .onSuccess { toast("Workflow ${next.lowercase()}") }
                .onFailure { toast(it.message ?: "Status update failed") }
        }
    }

    fun deleteWorkflow(workflowId: String) {
        viewModelScope.launch {
            repo.deleteWorkflow(workflowId)
                .onSuccess {
                    if (_editingWorkflowId.value == workflowId) _editingWorkflowId.value = null
                    toast("Workflow deleted")
                }
                .onFailure { toast(it.message ?: "Delete failed") }
        }
    }

    fun validateGraph(nodes: List<WorkflowNode>, edges: List<WorkflowEdge>) = engine.validate(nodes, edges)

    fun cancelRunningWorkflow() {
        activeCancelRequested = true
    }

    fun runWorkflow(workflow: WorkflowDoc) {
        if (_runningWorkflow.value) return
        _runningWorkflow.value = true
        activeCancelRequested = false
        _liveNodeStatuses.value = emptyMap()
        val agents = (agentsState.value as? UiState.Success)?.data.orEmpty()
        val creds = (credentialsState.value as? UiState.Success)?.data.orEmpty()
        val allWorkflows = (workflowsState.value as? UiState.Success)?.data.orEmpty()
        val idempotencyKey = "idem_${workflow.id}_${System.currentTimeMillis()}"

        viewModelScope.launch {
            try {
                val result = engine.runWorkflow(
                    workflow = workflow,
                    agents = agents,
                    credentials = creds,
                    allWorkflows = allWorkflows,
                    isCancelled = { activeCancelRequested },
                    onProgress = { log ->
                        _liveNodeStatuses.value = _liveNodeStatuses.value + (log.nodeId to log.status)
                    }
                )
                repo.saveExecution(
                    executionId = result.executionId,
                    workflowId = workflow.id,
                    workflowName = workflow.name,
                    mode = if (workflow.status == "ACTIVE") "LIVE" else "TEST",
                    status = result.status,
                    triggerSummary = "${workflow.triggerType} run",
                    logs = result.logs,
                    totalDurationMs = result.totalDurationMs,
                    idempotencyKey = idempotencyKey,
                    errorSummary = result.errorSummary
                )
                repo.recordWorkflowRunMeta(workflow.id, result.status)

                if (result.status == "AWAITING_APPROVAL" && result.pausedNode != null) {
                    repo.createApproval(
                        executionId = result.executionId,
                        workflowId = workflow.id,
                        workflowName = workflow.name,
                        nodeId = result.pausedNode.id,
                        nodeLabel = result.pausedNode.label,
                        sideEffectLevel = result.pausedNode.sideEffect,
                        payloadPreview = result.approvalPreview
                    )
                    toast("Paused at '${result.pausedNode.label}' — review in Approvals")
                } else if (result.status == "SUCCESS") {
                    toast("Run succeeded in ${result.totalDurationMs}ms")
                } else {
                    toast(result.errorSummary ?: "Workflow run failed")
                }
            } finally {
                _runningWorkflow.value = false
            }
        }
    }

    fun decideApproval(approval: ApprovalDoc, approved: Boolean, note: String) {
        viewModelScope.launch {
            val res = repo.decideApproval(approval.id, approved, note)
            if (res.isFailure) {
                toast(res.exceptionOrNull()?.message ?: "Could not save decision")
                return@launch
            }
            val workflows = (workflowsState.value as? UiState.Success)?.data.orEmpty()
            val executions = (executionsState.value as? UiState.Success)?.data.orEmpty()
            val agents = (agentsState.value as? UiState.Success)?.data.orEmpty()
            val creds = (credentialsState.value as? UiState.Success)?.data.orEmpty()
            val execution = executions.firstOrNull { it.id == approval.executionId }
            val workflow = workflows.firstOrNull { it.id == approval.workflowId }

            if (!approved) {
                if (execution != null) {
                    repo.updateExecution(execution.id, "CANCELLED", execution.parsedLogs(), execution.totalDurationMs, "Rejected by user: $note")
                }
                if (workflow != null) repo.recordWorkflowRunMeta(workflow.id, "FAILED")
                toast("Approval rejected — run cancelled")
                return@launch
            }

            if (workflow != null && execution != null) {
                val ordered = engine.topologicalOrder(workflow.parsedNodes(), workflow.parsedEdges()).orEmpty()
                val pausedIdx = ordered.indexOfFirst { it.id == approval.nodeId }.coerceAtLeast(0)
                val priorLogs = execution.parsedLogs().dropLastWhile { it.nodeId == approval.nodeId }
                val resumeRes = engine.runWorkflow(
                    workflow = workflow,
                    agents = agents,
                    credentials = creds,
                    resumeFromNodeIndex = pausedIdx,
                    existingLogs = priorLogs,
                    existingExecutionId = execution.id,
                    bypassApprovalOnce = true,
                    allWorkflows = workflows
                )
                repo.updateExecution(
                    executionId = execution.id,
                    status = resumeRes.status,
                    logs = resumeRes.logs,
                    totalDurationMs = execution.totalDurationMs + resumeRes.totalDurationMs,
                    errorSummary = resumeRes.errorSummary
                )
                repo.recordWorkflowRunMeta(workflow.id, resumeRes.status)
                toast(if (resumeRes.status == "SUCCESS") "Approved & completed" else "Resumed (${resumeRes.status})")
            } else {
                toast("Approval recorded")
            }
        }
    }

    // --- Natural Language → Workflow ---
    fun generateWorkflowWithAi(prompt: String) {
        if (prompt.isBlank()) return
        _nlBusy.value = true
        _nlError.value = null
        _nlPreview.value = null
        viewModelScope.launch {
            geminiAi.generateWorkflowFromPrompt(prompt)
                .onSuccess { _nlPreview.value = it }
                .onFailure { _nlError.value = it.message ?: "AI workflow generation failed." }
            _nlBusy.value = false
        }
    }

    fun clearNlPreview() {
        _nlPreview.value = null
        _nlError.value = null
    }

    fun acceptGeneratedWorkflow(gen: GeneratedWorkflowResult) {
        viewModelScope.launch {
            repo.createWorkflow(
                name = gen.name,
                description = gen.description.ifBlank { gen.summary },
                triggerType = gen.triggerType,
                nodes = gen.nodes,
                edges = gen.edges,
                requiresApproval = true
            ).onSuccess { id ->
                _nlPreview.value = null
                _editingWorkflowId.value = id
                toast("Created AI workflow '${gen.name}'")
            }.onFailure { toast(it.message ?: "Failed to save generated workflow") }
        }
    }

    // --- Universal API Request Builder ---
    fun sendApiTest(draft: HttpRequestDraft) {
        _apiBusy.value = true
        viewModelScope.launch {
            val res = apiClient.execute(draft)
            _apiTestResult.value = res
            _apiBusy.value = false
            repo.logAudit(
                action = "API_TEST_REQUEST",
                target = draft.url.take(120),
                summary = "${draft.method} -> HTTP ${res.statusCode} (${res.durationMs}ms)",
                severity = if (res.errorMessage.contains("SSRF", true) || res.errorMessage.contains("Blocked", true)) "SECURITY" else "INFO"
            )
        }
    }

    fun saveApiAsConnector(name: String, draft: HttpRequestDraft) {
        val base = draft.url.substringBefore("?").ifBlank { "https://api.example.com" }
        val key = name.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').ifEmpty { "custom_api" }
        viewModelScope.launch {
            repo.saveConnector(
                key = key,
                name = name.ifBlank { "Custom API" },
                category = "API",
                description = "Saved from Universal API Request Builder (${draft.method} $base).",
                baseUrl = base,
                authType = draft.authType,
                actions = listOf(
                    com.example.data.ConnectorActionDef(
                        id = "act_1",
                        name = "${draft.method} Request",
                        method = draft.method,
                        path = "/",
                        description = draft.jsonPathExpr.ifBlank { "Custom request" }
                    )
                ),
                status = "CONNECTED",
                source = "CUSTOM"
            ).onSuccess { toast("Saved '$name' to Marketplace") }
                .onFailure { toast(it.message ?: "Failed to save connector") }
        }
    }

    fun connectNativeSeed(seed: NativeConnectorSeed) {
        viewModelScope.launch {
            repo.saveConnector(
                key = seed.key,
                name = seed.name,
                category = seed.category,
                description = seed.description,
                baseUrl = seed.baseUrl,
                authType = seed.authType,
                actions = seed.actions,
                status = "CONNECTED",
                source = "NATIVE"
            ).onSuccess { toast("Connected ${seed.name}") }
                .onFailure { toast(it.message ?: "Failed to connect") }
        }
    }

    fun importOpenApi(specJson: String) {
        _connBuildError.value = null
        apiClient.importOpenApiSpec(specJson)
            .onSuccess { _connBuildPreview.value = it }
            .onFailure { _connBuildError.value = it.message ?: "Invalid OpenAPI JSON." }
    }

    fun buildConnectorWithAi(docsText: String) {
        if (docsText.isBlank()) return
        _connBuildBusy.value = true
        _connBuildError.value = null
        _connBuildPreview.value = null
        viewModelScope.launch {
            geminiAi.buildConnectorFromDocs(docsText)
                .onSuccess { _connBuildPreview.value = it }
                .onFailure { _connBuildError.value = it.message ?: "AI Connector Builder failed." }
            _connBuildBusy.value = false
        }
    }

    fun saveBuiltConnector(result: GeneratedConnectorResult, source: String = "AI_BUILT") {
        viewModelScope.launch {
            repo.saveConnector(
                key = result.key,
                name = result.name,
                category = result.category,
                description = result.description,
                baseUrl = result.baseUrl,
                authType = result.authType,
                actions = result.actions,
                status = "CONNECTED",
                source = source
            ).onSuccess {
                _connBuildPreview.value = null
                toast("Added connector '${result.name}'")
            }.onFailure { toast(it.message ?: "Failed to save connector") }
        }
    }

    fun clearConnectorPreview() {
        _connBuildPreview.value = null
        _connBuildError.value = null
    }

    // --- Credential Vault (Encrypted AES-256-GCM on-device) ---
    fun saveCredential(provider: String, label: String, authType: String, rawSecret: String, scopes: String) {
        val id = "cred_${provider.lowercase().replace(Regex("[^a-z0-9]+"), "_")}_${UUID.randomUUID().toString().take(6)}"
        val encryptRes = vault.storeSecret(id, rawSecret)
        if (encryptRes.isFailure) {
            toast("Encryption failed: ${encryptRes.exceptionOrNull()?.message}")
            return
        }
        val hint = encryptRes.getOrDefault(SecretRedactor.maskHint(rawSecret))
        viewModelScope.launch {
            repo.saveCredentialMeta(id, provider.lowercase(), label, authType, hint, scopes)
                .onSuccess { toast("Encrypted & saved $label ($hint)") }
                .onFailure {
                    vault.deleteSecret(id)
                    toast(it.message ?: "Failed to save metadata")
                }
        }
    }

    fun revokeCredential(cred: CredentialMetaDoc) {
        vault.deleteSecret(cred.id)
        viewModelScope.launch {
            repo.revokeCredentialMeta(cred.id, cred.provider)
                .onSuccess { toast("Revoked ${cred.label}") }
                .onFailure { toast(it.message ?: "Failed to revoke") }
        }
    }

    // --- AI Agent Studio ---
    fun saveAgent(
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
        budgetUsd: Double
    ) {
        viewModelScope.launch {
            repo.saveAgent(
                agentId, name, description, objective, systemInstructions,
                provider, modelName, temperature, maxTokens, allowedTools,
                requiresApproval, budgetUsd
            ).onSuccess { toast("Saved agent '$name'") }
                .onFailure { toast(it.message ?: "Could not save agent") }
        }
    }

    fun deleteAgent(agentId: String) {
        viewModelScope.launch {
            repo.deleteAgent(agentId)
                .onSuccess { toast("Agent deleted") }
                .onFailure { toast(it.message ?: "Failed to delete agent") }
        }
    }

    fun runAgentPlayground(agent: AiAgentDoc, taskPrompt: String) {
        if (taskPrompt.isBlank()) return
        _agentBusy.value = true
        _agentError.value = null
        _agentOutput.value = null
        val creds = (credentialsState.value as? UiState.Success)?.data.orEmpty()
        viewModelScope.launch {
            engine.runAgent(agent, taskPrompt, creds)
                .onSuccess { out ->
                    _agentOutput.value = out
                    repo.logAudit("AGENT_RUN", agent.name, "Executed with ${agent.provider}/${agent.modelName}", "INFO")
                }
                .onFailure { _agentError.value = it.message ?: "Agent run failed." }
            _agentBusy.value = false
        }
    }

    fun convertAgentToWorkflow(agent: AiAgentDoc) {
        val nodes = buildList {
            add(WorkflowNode("n1", NodeType.MANUAL_TRIGGER, "Agent Input", mapOf("samplePayload" to """{"task":"Run ${agent.name}"}""")))
            add(WorkflowNode("n2", NodeType.AI_AGENT, agent.name, mapOf("agentId" to agent.id, "task" to "{{n1.body}}")))
            if (agent.requiresApproval) {
                add(WorkflowNode("n3", NodeType.APPROVAL_GATE, "Approve Agent Output", mapOf("message" to "{{n2.output}}")))
            }
        }
        val edges = nodes.zipWithNext().mapIndexed { idx, (a, b) -> WorkflowEdge("e${idx + 1}", a.id, b.id) }
        viewModelScope.launch {
            repo.createWorkflow(
                name = "${agent.name} Workflow",
                description = "Converted from AI Agent Studio (${agent.provider}/${agent.modelName})",
                triggerType = "MANUAL",
                nodes = nodes,
                edges = edges,
                requiresApproval = agent.requiresApproval
            ).onSuccess { id ->
                _editingWorkflowId.value = id
                toast("Converted '${agent.name}' into a workflow")
            }.onFailure { toast(it.message ?: "Conversion failed") }
        }
    }

    fun clearAgentPlayground() {
        _agentOutput.value = null
        _agentError.value = null
    }

    // --- Website Automation Studio (API-first & SSRF-guarded) ---
    fun inspectWebsite(url: String, goal: String) {
        if (url.isBlank() || goal.isBlank()) return
        _webBusy.value = true
        _webError.value = null
        _webOutput.value = null
        viewModelScope.launch {
            val fetch = apiClient.execute(HttpRequestDraft(method = "GET", url = url.trim(), timeoutSec = 15, retryCount = 0))
            if (!fetch.isSuccess) {
                _webError.value = fetch.errorMessage.ifBlank { "Unable to fetch page (HTTP ${fetch.statusCode})." }
                _webBusy.value = false
                repo.logAudit("WEBSITE_FETCH_BLOCKED", url.take(120), fetch.errorMessage, "SECURITY")
                return@launch
            }
            // Strip script/style/HTML tags safely to plain text without executing any web scripts
            val plainText = fetch.bodyRedacted
                .replace(Regex("(?is)<script.*?>.*?</script>"), " ")
                .replace(Regex("(?is)<style.*?>.*?</style>"), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(4000)
            val wrapped = SecretRedactor.wrapUntrusted("public_webpage", plainText)
            val prompt = """
                You are AIFlow's Website Automation Studio.
                1. First state whether this URL already returns structured JSON/API data (prefer API over scraping).
                2. Propose clean extraction rules for the goal: "$goal"
                3. Extract a brief preview of matching public facts found below.
                $wrapped
            """.trimIndent()
            geminiAi.runTextPrompt(prompt)
                .onSuccess {
                    _webOutput.value = it
                    repo.logAudit("WEBSITE_INSPECTED", url.take(120), "HTTP ${fetch.statusCode} • ${fetch.durationMs}ms", "INFO")
                }
                .onFailure { _webError.value = it.message ?: "AI extraction analysis failed." }
            _webBusy.value = false
        }
    }

    fun createMonitoringWorkflow(url: String, goal: String) {
        val nodes = listOf(
            WorkflowNode("n1", NodeType.SCHEDULE_TRIGGER, "Hourly Monitor", mapOf("cron" to "0 * * * *", "samplePayload" to """{"url":"$url"}""")),
            WorkflowNode("n2", NodeType.HTTP_REQUEST, "Fetch Public Page", mapOf("method" to "GET", "url" to url.trim())),
            WorkflowNode("n3", NodeType.AI_PROMPT, "Extract & Check Changes", mapOf("prompt" to "Goal: $goal. Extract structured JSON from: {{n2.body}}")),
            WorkflowNode("n4", NodeType.APPROVAL_GATE, "Review Alert", mapOf("message" to "Approve sending monitor alert: {{n3.output}}"))
        )
        val edges = nodes.zipWithNext().mapIndexed { idx, (a, b) -> WorkflowEdge("e${idx + 1}", a.id, b.id) }
        viewModelScope.launch {
            repo.createWorkflow(
                name = "Monitor: ${url.removePrefix("https://").removePrefix("http://").take(32)}",
                description = goal.take(400),
                triggerType = "SCHEDULE",
                nodes = nodes,
                edges = edges,
                scheduleExpr = "0 * * * *",
                requiresApproval = true
            ).onSuccess { id ->
                _editingWorkflowId.value = id
                toast("Created monitoring workflow")
            }.onFailure { toast(it.message ?: "Failed to create workflow") }
        }
    }

    fun clearWebsiteState() {
        _webOutput.value = null
        _webError.value = null
    }

    // --- Optional Career Agent Module (strict factual accuracy) ---
    fun analyzeJobDescription(profileSummary: String, jobDescription: String) {
        if (profileSummary.isBlank() || jobDescription.isBlank()) return
        _careerBusy.value = true
        _careerError.value = null
        _careerOutput.value = null
        viewModelScope.launch {
            val wrappedProfile = SecretRedactor.wrapUntrusted("user_profile", profileSummary)
            val wrappedJd = SecretRedactor.wrapUntrusted("job_description", jobDescription)
            val prompt = """
                You are AIFlow's optional Career Agent. Strict rule: NEVER invent experience, certifications, employers,
                skills, or work authorization not stated in the candidate profile.
                Return:
                1. Relevance Score (0-100%) with concise justification
                2. Matching Strengths (strictly grounded in profile)
                3. Gaps to Clarify or Learn
                4. 3 Targeted Interview Prep Questions
                $wrappedProfile
                $wrappedJd
            """.trimIndent()
            geminiAi.runTextPrompt(prompt)
                .onSuccess {
                    _careerOutput.value = it
                    repo.logAudit("CAREER_JD_ANALYZED", "career_agent", "Ran factual job description evaluation", "INFO")
                }
                .onFailure { _careerError.value = it.message ?: "Analysis failed." }
            _careerBusy.value = false
        }
    }

    fun clearCareerState() {
        _careerOutput.value = null
        _careerError.value = null
    }

    // --- Reports, System Health, and SHA-256 Verified Local Backups (v3) ---
    fun refreshHealthAndBackups(context: android.content.Context) {
        val workflows = (workflowsState.value as? UiState.Success)?.data.orEmpty()
        val executions = (executionsState.value as? UiState.Success)?.data.orEmpty()
        val approvals = (approvalsState.value as? UiState.Success)?.data.orEmpty()
        _backups.value = backupManager.listBackups()
        _healthSnapshot.value = com.example.core.SystemHealthMonitor.capture(
            context = context.applicationContext,
            workflows = workflows,
            executions = executions,
            approvals = approvals,
            vaultSecretCount = vault.allStoredSecrets().size
        )
    }

    fun exportReportCsv(context: android.content.Context, range: com.example.data.ReportRange, tz: com.example.data.ReportTimezone) {
        val executions = (executionsState.value as? UiState.Success)?.data.orEmpty()
        val approvals = (approvalsState.value as? UiState.Success)?.data.orEmpty()
        val report = com.example.data.DailyReportGenerator.generate(executions, approvals, range, tz)
        com.example.data.DailyReportGenerator.exportCsvFile(context, report)
            .onSuccess { file ->
                toast("Saved ${file.name}")
                com.example.data.DailyReportGenerator.shareFile(context, file, "text/csv", "AIFlow Daily Report (CSV)")
                viewModelScope.launch {
                    repo.logAudit("REPORT_EXPORTED_CSV", range.name, "Exported ${report.activityRows.size} real records (${tz.tzId})", "INFO")
                }
                refreshHealthAndBackups(context)
            }
            .onFailure { toast(it.message ?: "CSV export failed") }
    }

    fun exportReportPdf(context: android.content.Context, range: com.example.data.ReportRange, tz: com.example.data.ReportTimezone) {
        val executions = (executionsState.value as? UiState.Success)?.data.orEmpty()
        val approvals = (approvalsState.value as? UiState.Success)?.data.orEmpty()
        val report = com.example.data.DailyReportGenerator.generate(executions, approvals, range, tz)
        com.example.data.DailyReportGenerator.exportPdfFile(context, report)
            .onSuccess { file ->
                toast("Saved ${file.name}")
                com.example.data.DailyReportGenerator.shareFile(context, file, "application/pdf", "AIFlow Daily Report (PDF)")
                viewModelScope.launch {
                    repo.logAudit("REPORT_EXPORTED_PDF", range.name, "Exported ${report.activityRows.size} real records (${tz.tzId})", "INFO")
                }
                refreshHealthAndBackups(context)
            }
            .onFailure { toast(it.message ?: "PDF export failed") }
    }

    fun createLocalBackup(context: android.content.Context) {
        val wsName = (profileState.value as? UiState.Success)?.data?.workspaceName ?: "AIFlow Studio"
        val workflows = (workflowsState.value as? UiState.Success)?.data.orEmpty()
        val agents = (agentsState.value as? UiState.Success)?.data.orEmpty()
        val connectors = (connectorsState.value as? UiState.Success)?.data.orEmpty()
        val creds = (credentialsState.value as? UiState.Success)?.data.orEmpty()
        backupManager.createBackup(wsName, workflows, agents, connectors, creds)
            .onSuccess { meta ->
                toast("Created verified backup (${meta.sha256Prefix})")
                viewModelScope.launch {
                    repo.logAudit("BACKUP_CREATED", meta.fileName, "SHA-256 ${meta.sha256Prefix} • ${meta.workflowCount} workflows", "SECURITY")
                }
                refreshHealthAndBackups(context)
            }
            .onFailure { toast(it.message ?: "Backup failed") }
    }

    fun restoreLocalBackup(context: android.content.Context, fileName: String) {
        backupManager.loadVerifiedBackup(fileName)
            .onSuccess { payload ->
                viewModelScope.launch {
                    val existingWorkflowNames = (workflowsState.value as? UiState.Success)?.data.orEmpty()
                        .map { it.name.trim().lowercase() }.toMutableSet()
                    val existingAgentNames = (agentsState.value as? UiState.Success)?.data.orEmpty()
                        .map { it.name.trim().lowercase() }.toMutableSet()
                    var restored = 0
                    var skipped = 0
                    payload.workflows.forEach { wf ->
                        val norm = wf.name.trim().lowercase()
                        if (norm in existingWorkflowNames) {
                            skipped++
                        } else {
                            val res = repo.createWorkflow(
                                name = wf.name,
                                description = wf.description,
                                triggerType = wf.triggerType,
                                nodes = wf.parsedNodes(),
                                edges = wf.parsedEdges(),
                                scheduleExpr = wf.scheduleExpr,
                                requiresApproval = wf.requiresApproval,
                                missedRunPolicy = wf.missedRunPolicy
                            )
                            if (res.isSuccess) {
                                restored++
                                existingWorkflowNames.add(norm)
                            }
                        }
                    }
                    payload.agents.forEach { ag ->
                        val norm = ag.name.trim().lowercase()
                        if (norm in existingAgentNames) {
                            skipped++
                        } else {
                            val res = repo.saveAgent(
                                agentId = null,
                                name = ag.name,
                                description = ag.description,
                                objective = ag.objective,
                                systemInstructions = ag.systemInstructions,
                                provider = ag.provider,
                                modelName = ag.modelName,
                                temperature = ag.temperature,
                                maxTokens = ag.maxTokens,
                                allowedTools = ag.allowedTools,
                                requiresApproval = ag.requiresApproval,
                                executionBudgetUsd = ag.executionBudgetUsd
                            )
                            if (res.isSuccess) {
                                restored++
                                existingAgentNames.add(norm)
                            }
                        }
                    }
                    payload.connectors.forEach { c ->
                        val res = repo.saveConnector(
                            key = c.key,
                            name = c.name,
                            category = c.category,
                            description = c.description,
                            baseUrl = c.baseUrl,
                            authType = c.authType,
                            actions = c.parsedActions(),
                            status = "AVAILABLE",
                            source = c.source
                        )
                        if (res.isSuccess) restored++
                    }
                    repo.logAudit("BACKUP_RESTORED", fileName, "Restored $restored, skipped $skipped duplicate(s)", "SECURITY")
                    toast("Restored $restored item(s)" + if (skipped > 0) ", skipped $skipped duplicate(s)" else "")
                    refreshHealthAndBackups(context)
                }
            }
            .onFailure { toast(it.message ?: "Restore rejected") }
    }

    fun shareLocalBackup(context: android.content.Context, fileName: String) {
        val file = backupManager.getFile(fileName) ?: run {
            toast("Backup file not found")
            return
        }
        com.example.data.DailyReportGenerator.shareFile(context, file, "application/json", "AIFlow Local Backup")
    }

    fun deleteLocalBackup(context: android.content.Context, fileName: String) {
        if (backupManager.deleteBackup(fileName)) {
            toast("Deleted $fileName")
            refreshHealthAndBackups(context)
        } else {
            toast("Could not delete backup")
        }
    }

    fun nativeCatalog() = CatalogSeeds.nativeConnectors
    fun templates() = CatalogSeeds.workflowTemplates
    fun isSecretPresentLocally(credId: String) = vault.hasSecret(credId)
}
