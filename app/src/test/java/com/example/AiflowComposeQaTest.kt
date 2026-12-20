package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import com.example.core.HealthCheckItem
import com.example.core.SystemHealthSnapshot
import com.example.data.ExecutionDoc
import com.example.data.UserProfileDoc
import com.example.data.WorkflowDoc
import com.example.ui.auth.AuthScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.ReportsAndHealthScreen
import com.example.ui.screens.WorkflowsScreen
import com.example.ui.theme.AiflowTheme
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-xhdpi")
class AiflowComposeQaTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun dashboardScreen_emptyStateShowsNoRunsYetNot100Percent() {
        composeRule.setContent {
            AiflowTheme(darkTheme = true) {
                DashboardScreen(
                    profile = UserProfileDoc(workspaceName = "QA Studio", planTier = "Free"),
                    userEmail = "qa@example.com",
                    workflows = emptyList(),
                    executions = emptyList(),
                    approvals = emptyList(),
                    connectors = emptyList(),
                    agents = emptyList(),
                    darkTheme = true,
                    onToggleTheme = {},
                    onRenameWorkspace = {},
                    onOpenWorkflow = {},
                    onNavigateWorkflows = {},
                    onOpenNlBuilder = {},
                    onNavigateApiBuilder = {},
                    onNavigateApprovals = {},
                    onNavigateVault = {},
                    onNavigateReports = {},
                    onSignOut = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("No runs yet").assertIsDisplayed()
        composeRule.onNodeWithTag("hero_nl_build_button").assertIsDisplayed()
        composeRule.onNodeWithTag("hero_api_builder_button").assertIsDisplayed()
    }

    @Test
    fun workflowsScreen_searchFiltersAndDeleteRequiresConfirmation() {
        var deletedId: String? = null
        val wf1 = WorkflowDoc(id = "wf_1", name = "Invoice Monitor", triggerType = "SCHEDULE", status = "ACTIVE")
        val wf2 = WorkflowDoc(id = "wf_2", name = "Lead Qualifier", triggerType = "WEBHOOK", status = "DRAFT")

        composeRule.setContent {
            AiflowTheme(darkTheme = true) {
                WorkflowsScreen(
                    workflows = listOf(wf1, wf2),
                    templates = emptyList(),
                    nlBusy = false,
                    nlPreview = null,
                    nlError = null,
                    openNlSheetInitially = false,
                    onNlSheetConsumed = {},
                    onOpenWorkflow = {},
                    onCreateBlank = { _, _ -> },
                    onInstallTemplate = {},
                    onToggleStatus = {},
                    onDeleteWorkflow = { deletedId = it },
                    onGenerateWithAi = {},
                    onAcceptGenerated = {},
                    onClearNlPreview = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Invoice Monitor").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText("Lead Qualifier"))
        composeRule.onNodeWithText("Lead Qualifier").assertIsDisplayed()

        // Search narrows list
        composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("workflow_search_input"))
        composeRule.onNodeWithTag("workflow_search_input").performTextInput("Invoice")
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Invoice Monitor").assertIsDisplayed()
        composeRule.onNodeWithText("Lead Qualifier").assertDoesNotExist()

        // Delete button opens confirmation dialog; Cancel must NOT delete
        composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("delete_workflow_wf_1"))
        composeRule.onNodeWithTag("delete_workflow_wf_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Delete Workflow?").assertIsDisplayed()
        composeRule.onNodeWithTag("cancel_delete_workflow_button").performClick()
        composeRule.waitForIdle()
        assertNull(deletedId)

        // Confirm Delete invokes callback
        composeRule.onNodeWithTag("delete_workflow_wf_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("confirm_delete_workflow_button").performClick()
        composeRule.waitForIdle()
        assertEquals("wf_1", deletedId)
    }

    @Test
    fun reportsAndHealthScreen_switchesAcrossAllFourTabsWithoutCrash() {
        val sampleHealth = SystemHealthSnapshot(
            capturedAtMs = System.currentTimeMillis(),
            jvmUsedMb = 64,
            jvmMaxMb = 512,
            diskFreeGb = 12.5,
            diskTotalGb = 64.0,
            cpuCores = 4,
            networkStatus = "Wi-Fi",
            isOnline = true,
            vaultSecretCount = 1,
            localStorageKb = 8,
            backupCount = 1,
            reportCount = 2,
            failureRatePct = 0,
            pendingApprovals = 0,
            activeWorkflows = 1,
            checks = listOf(HealthCheckItem("Workflow Engine", "HEALTHY", "0% failure rate"))
        )
        val exec = ExecutionDoc(
            id = "e1",
            workflowId = "w1",
            workflowName = "Morning Sync",
            status = "SUCCESS",
            totalDurationMs = 240,
            createdAt = Timestamp.now()
        )

        composeRule.setContent {
            AiflowTheme(darkTheme = true) {
                ReportsAndHealthScreen(
                    initialTab = 0,
                    userEmail = "qa@example.com",
                    workspaceName = "QA Studio",
                    executions = listOf(exec),
                    approvals = emptyList(),
                    health = sampleHealth,
                    backups = emptyList(),
                    onRefreshHealthAndBackups = {},
                    onExportCsv = { _, _ -> },
                    onExportPdf = { _, _ -> },
                    onCreateBackup = {},
                    onRestoreBackup = {},
                    onShareBackup = {},
                    onDeleteBackup = {},
                    onBack = {}
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("export_csv_button").assertIsDisplayed()
        composeRule.onNodeWithTag("export_pdf_button").assertIsDisplayed()

        // Health tab
        composeRule.onNodeWithTag("reports_tab_1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Live Runtime Telemetry").assertIsDisplayed()

        // Privacy & Backups tab
        composeRule.onNodeWithTag("reports_tab_2").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Where Your Data Lives").assertIsDisplayed()
        composeRule.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasTestTag("create_backup_button"))
        composeRule.onNodeWithTag("create_backup_button").assertIsDisplayed()

        // Governance Policy tab
        composeRule.onNodeWithTag("reports_tab_3").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Zero-Trust Privacy & Role Boundary").assertIsDisplayed()
    }

    @Test
    fun authScreen_rendersGoogleSignInButton() {
        composeRule.setContent {
            AiflowTheme(darkTheme = true) {
                AuthScreen(onAuthSuccess = {})
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("google_sign_in_button").performScrollTo().assertIsDisplayed()
    }
}
