package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PendingActions
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Dashboard
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.PendingActions
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.core.CredentialVault
import com.example.core.configureAppCheck
import com.example.data.AiflowRepository
import com.example.data.GeminiAiService
import com.example.data.UiState
import com.example.data.UniversalApiClient
import com.example.data.WorkflowEngine
import com.example.ui.AiflowViewModel
import com.example.ui.auth.AuthScreen
import com.example.ui.auth.performSignOut
import com.example.ui.screens.AgentStudioScreen
import com.example.ui.screens.ApprovalsAndLogsScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.MarketplaceScreen
import com.example.ui.screens.ReportsAndHealthScreen
import com.example.ui.screens.WorkflowEditorScreen
import com.example.ui.screens.WorkflowsScreen
import com.example.ui.theme.AiflowTheme
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

private enum class AiflowTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME("Home", Icons.Rounded.Dashboard, Icons.Outlined.Dashboard),
    FLOWS("Flows", Icons.Rounded.AccountTree, Icons.Outlined.AccountTree),
    ACTIVITY("Activity", Icons.Rounded.PendingActions, Icons.Outlined.PendingActions),
    CONNECT("Connect", Icons.Rounded.Hub, Icons.Outlined.Hub),
    STUDIO("Studio", Icons.Rounded.AutoAwesome, Icons.Outlined.AutoAwesome)
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Configure App Check with launch intent BEFORE Compose UI, ViewModels, or Firebase calls
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            var darkTheme by remember { mutableStateOf(true) }
            AiflowTheme(darkTheme = darkTheme) {
                AiflowRoot(
                    darkTheme = darkTheme,
                    onToggleTheme = { darkTheme = !darkTheme }
                )
            }
        }
    }
}

@Composable
private fun AiflowRoot(
    darkTheme: Boolean,
    onToggleTheme: () -> Unit
) {
    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }
    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth -> currentUser = auth.currentUser }
        Firebase.auth.addAuthStateListener(listener)
        onDispose { Firebase.auth.removeAuthStateListener(listener) }
    }

    if (currentUser == null) {
        AuthScreen(onAuthSuccess = { currentUser = Firebase.auth.currentUser })
    } else {
        val uid = currentUser!!.uid
        val email = currentUser!!.email.orEmpty()
        val displayName = currentUser!!.displayName.orEmpty()
        key(uid) {
            AiflowAuthenticatedShell(
                uid = uid,
                userEmail = email,
                displayName = displayName,
                darkTheme = darkTheme,
                onToggleTheme = onToggleTheme
            )
        }
    }
}

@Composable
private fun AiflowAuthenticatedShell(
    uid: String,
    userEmail: String,
    displayName: String,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val vm: AiflowViewModel = viewModel(
        key = uid,
        factory = viewModelFactory {
            initializer {
                val appCtx = context.applicationContext
                val db = FirebaseFirestore.getInstance(appCtx.getString(R.string.firestore_database_id))
                val vault = CredentialVault(appCtx)
                val apiClient = UniversalApiClient(vault)
                val gemini = GeminiAiService()
                val engine = WorkflowEngine(apiClient, gemini, vault)
                val backupManager = com.example.data.LocalBackupManager(appCtx)
                AiflowViewModel(
                    displayName = displayName,
                    repo = AiflowRepository(db),
                    vault = vault,
                    apiClient = apiClient,
                    geminiAi = gemini,
                    engine = engine,
                    backupManager = backupManager
                )
            }
        }
    )

    val profileState by vm.profileState.collectAsStateWithLifecycle()
    val workflowsState by vm.workflowsState.collectAsStateWithLifecycle()
    val executionsState by vm.executionsState.collectAsStateWithLifecycle()
    val approvalsState by vm.approvalsState.collectAsStateWithLifecycle()
    val connectorsState by vm.connectorsState.collectAsStateWithLifecycle()
    val credentialsState by vm.credentialsState.collectAsStateWithLifecycle()
    val agentsState by vm.agentsState.collectAsStateWithLifecycle()
    val auditLogsState by vm.auditLogsState.collectAsStateWithLifecycle()

    val editingWorkflowId by vm.editingWorkflowId.collectAsStateWithLifecycle()
    val runningWorkflow by vm.runningWorkflow.collectAsStateWithLifecycle()
    val liveNodeStatuses by vm.liveNodeStatuses.collectAsStateWithLifecycle()

    val nlBusy by vm.nlBusy.collectAsStateWithLifecycle()
    val nlPreview by vm.nlPreview.collectAsStateWithLifecycle()
    val nlError by vm.nlError.collectAsStateWithLifecycle()

    val apiBusy by vm.apiBusy.collectAsStateWithLifecycle()
    val apiTestResult by vm.apiTestResult.collectAsStateWithLifecycle()

    val connBuildBusy by vm.connBuildBusy.collectAsStateWithLifecycle()
    val connBuildPreview by vm.connBuildPreview.collectAsStateWithLifecycle()
    val connBuildError by vm.connBuildError.collectAsStateWithLifecycle()

    val agentBusy by vm.agentBusy.collectAsStateWithLifecycle()
    val agentOutput by vm.agentOutput.collectAsStateWithLifecycle()
    val agentError by vm.agentError.collectAsStateWithLifecycle()

    val webBusy by vm.webBusy.collectAsStateWithLifecycle()
    val webOutput by vm.webOutput.collectAsStateWithLifecycle()
    val webError by vm.webError.collectAsStateWithLifecycle()

    val careerBusy by vm.careerBusy.collectAsStateWithLifecycle()
    val careerOutput by vm.careerOutput.collectAsStateWithLifecycle()
    val careerError by vm.careerError.collectAsStateWithLifecycle()

    val backups by vm.backups.collectAsStateWithLifecycle()
    val healthSnapshot by vm.healthSnapshot.collectAsStateWithLifecycle()
    val geminiValidation by vm.geminiValidation.collectAsStateWithLifecycle()

    val profile = (profileState as? UiState.Success)?.data
    val workflows = (workflowsState as? UiState.Success)?.data.orEmpty()
    val executions = (executionsState as? UiState.Success)?.data.orEmpty()
    val approvals = (approvalsState as? UiState.Success)?.data.orEmpty()
    val connectors = (connectorsState as? UiState.Success)?.data.orEmpty()
    val credentials = (credentialsState as? UiState.Success)?.data.orEmpty()
    val agents = (agentsState as? UiState.Success)?.data.orEmpty()
    val auditLogs = (auditLogsState as? UiState.Success)?.data.orEmpty()
    val pendingApprovals = approvals.count { it.status == "PENDING" }

    var currentTab by remember { mutableStateOf(AiflowTab.HOME) }
    var openNlInitially by remember { mutableStateOf(false) }
    var openApiInitially by remember { mutableStateOf(false) }
    var openVaultInitially by remember { mutableStateOf(false) }
    var showReportsScreen by remember { mutableStateOf(false) }
    var reportsInitialTab by remember { mutableStateOf(0) }

    val snackbarHost = remember { SnackbarHostState() }
    LaunchedEffect(vm) {
        vm.toastEvents.collect { msg -> snackbarHost.showSnackbar(msg) }
    }

    val editingWorkflow = editingWorkflowId?.let { id -> workflows.firstOrNull { it.id == id } }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp

        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHost) },
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useRail && editingWorkflow == null && !showReportsScreen) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        AiflowTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    val icon = if (selected) tab.selectedIcon else tab.unselectedIcon
                                    if (tab == AiflowTab.ACTIVITY && pendingApprovals > 0) {
                                        BadgedBox(badge = { Badge { Text("$pendingApprovals") } }) {
                                            Icon(icon, contentDescription = tab.label)
                                        }
                                    } else {
                                        Icon(icon, contentDescription = tab.label)
                                    }
                                },
                                label = { Text(tab.label, maxLines = 1) },
                                modifier = Modifier.testTag("nav_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail && editingWorkflow == null && !showReportsScreen) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        AiflowTab.entries.forEach { tab ->
                            val selected = currentTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { currentTab = tab },
                                icon = {
                                    val icon = if (selected) tab.selectedIcon else tab.unselectedIcon
                                    if (tab == AiflowTab.ACTIVITY && pendingApprovals > 0) {
                                        BadgedBox(badge = { Badge { Text("$pendingApprovals") } }) {
                                            Icon(icon, contentDescription = tab.label)
                                        }
                                    } else {
                                        Icon(icon, contentDescription = tab.label)
                                    }
                                },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    if (editingWorkflow != null) {
                        WorkflowEditorScreen(
                            workflow = editingWorkflow,
                            isRunning = runningWorkflow,
                            liveStatuses = liveNodeStatuses,
                            onValidate = vm::validateGraph,
                            onSave = { n, d, t, nodes, edges, st, reqApp, sched, missed ->
                                vm.saveWorkflow(editingWorkflow, n, d, t, nodes, edges, st, reqApp, sched, missed)
                            },
                            onRun = vm::runWorkflow,
                            onBack = { vm.openWorkflowEditor(null) }
                        )
                    } else if (showReportsScreen) {
                        ReportsAndHealthScreen(
                            initialTab = reportsInitialTab,
                            userEmail = userEmail,
                            workspaceName = profile?.workspaceName ?: "AIFlow Studio",
                            executions = executions,
                            approvals = approvals,
                            health = healthSnapshot,
                            backups = backups,
                            onRefreshHealthAndBackups = { vm.refreshHealthAndBackups(context) },
                            onExportCsv = { r, tz -> vm.exportReportCsv(context, r, tz) },
                            onExportPdf = { r, tz -> vm.exportReportPdf(context, r, tz) },
                            onCreateBackup = { vm.createLocalBackup(context) },
                            onRestoreBackup = { name -> vm.restoreLocalBackup(context, name) },
                            onShareBackup = { name -> vm.shareLocalBackup(context, name) },
                            onDeleteBackup = { name -> vm.deleteLocalBackup(context, name) },
                            geminiValidation = geminiValidation,
                            onRunGeminiValidation = vm::runGeminiValidation,
                            onBack = { showReportsScreen = false }
                        )
                    } else {
                        when (currentTab) {
                            AiflowTab.HOME -> DashboardScreen(
                                profile = profile,
                                userEmail = userEmail,
                                workflows = workflows,
                                executions = executions,
                                approvals = approvals,
                                connectors = connectors,
                                agents = agents,
                                darkTheme = darkTheme,
                                onToggleTheme = onToggleTheme,
                                onRenameWorkspace = vm::updateWorkspaceName,
                                onOpenWorkflow = { vm.openWorkflowEditor(it) },
                                onNavigateWorkflows = { currentTab = AiflowTab.FLOWS },
                                onOpenNlBuilder = {
                                    openNlInitially = true
                                    currentTab = AiflowTab.FLOWS
                                },
                                onNavigateApiBuilder = {
                                    openApiInitially = true
                                    currentTab = AiflowTab.CONNECT
                                },
                                onNavigateApprovals = { currentTab = AiflowTab.ACTIVITY },
                                onNavigateVault = {
                                    openVaultInitially = true
                                    currentTab = AiflowTab.STUDIO
                                },
                                onNavigateReports = { tab ->
                                    reportsInitialTab = tab
                                    vm.refreshHealthAndBackups(context)
                                    showReportsScreen = true
                                },
                                onSignOut = {
                                    performSignOut(credentialManager, scope)
                                }
                            )

                            AiflowTab.FLOWS -> WorkflowsScreen(
                                workflows = workflows,
                                templates = vm.templates(),
                                nlBusy = nlBusy,
                                nlPreview = nlPreview,
                                nlError = nlError,
                                openNlSheetInitially = openNlInitially,
                                onNlSheetConsumed = { openNlInitially = false },
                                onOpenWorkflow = { vm.openWorkflowEditor(it) },
                                onCreateBlank = vm::createBlankWorkflow,
                                onInstallTemplate = vm::installTemplate,
                                onToggleStatus = vm::toggleWorkflowStatus,
                                onDeleteWorkflow = vm::deleteWorkflow,
                                onGenerateWithAi = vm::generateWorkflowWithAi,
                                onAcceptGenerated = vm::acceptGeneratedWorkflow,
                                onClearNlPreview = vm::clearNlPreview
                            )

                            AiflowTab.ACTIVITY -> ApprovalsAndLogsScreen(
                                approvals = approvals,
                                executions = executions,
                                auditLogs = auditLogs,
                                workflows = workflows,
                                onDecideApproval = vm::decideApproval,
                                onRetryWorkflow = vm::runWorkflow,
                                onOpenReports = {
                                    reportsInitialTab = 0
                                    vm.refreshHealthAndBackups(context)
                                    showReportsScreen = true
                                }
                            )

                            AiflowTab.CONNECT -> MarketplaceScreen(
                                nativeCatalog = vm.nativeCatalog(),
                                userConnectors = connectors,
                                credentials = credentials,
                                apiBusy = apiBusy,
                                apiResult = apiTestResult,
                                connBuildBusy = connBuildBusy,
                                connBuildPreview = connBuildPreview,
                                connBuildError = connBuildError,
                                openApiBuilderInitially = openApiInitially,
                                onApiBuilderConsumed = { openApiInitially = false },
                                onConnectNative = vm::connectNativeSeed,
                                onSendApiTest = vm::sendApiTest,
                                onSaveApiAsConnector = vm::saveApiAsConnector,
                                onImportOpenApi = vm::importOpenApi,
                                onBuildConnectorWithAi = vm::buildConnectorWithAi,
                                onSaveBuiltConnector = vm::saveBuiltConnector,
                                onClearConnectorPreview = vm::clearConnectorPreview,
                                webBusy = webBusy,
                                webOutput = webOutput,
                                webError = webError,
                                onInspectWebsite = vm::inspectWebsite,
                                onCreateMonitorWorkflow = vm::createMonitoringWorkflow,
                                onClearWebsite = vm::clearWebsiteState
                            )

                            AiflowTab.STUDIO -> AgentStudioScreen(
                                agents = agents,
                                credentials = credentials,
                                agentBusy = agentBusy,
                                agentOutput = agentOutput,
                                agentError = agentError,
                                openVaultInitially = openVaultInitially,
                                onVaultConsumed = { openVaultInitially = false },
                                isSecretPresentLocally = vm::isSecretPresentLocally,
                                onSaveAgent = vm::saveAgent,
                                onDeleteAgent = vm::deleteAgent,
                                onRunAgent = vm::runAgentPlayground,
                                onConvertAgentToWorkflow = vm::convertAgentToWorkflow,
                                onClearPlayground = vm::clearAgentPlayground,
                                onSaveCredential = vm::saveCredential,
                                onRevokeCredential = vm::revokeCredential,
                                careerBusy = careerBusy,
                                careerOutput = careerOutput,
                                careerError = careerError,
                                onAnalyzeCareer = vm::analyzeJobDescription,
                                onClearCareer = vm::clearCareerState
                            )
                        }
                    }
                }
            }
        }
    }
}
