package com.example

import com.example.core.SecretRedactor
import com.example.core.SsrfCheckResult
import com.example.core.SsrfGuard
import com.example.data.NodeType
import com.example.data.WorkflowCodec
import com.example.data.WorkflowEdge
import com.example.data.WorkflowNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiflowCoreUnitTest {
    @Test
    fun ssrfGuard_blocksLocalhostPrivateAndMetadata() {
        assertTrue(SsrfGuard.validateUrlSyntax("http://localhost:8080/admin") is SsrfCheckResult.Blocked)
        assertTrue(SsrfGuard.validateUrlSyntax("http://127.0.0.1/secret") is SsrfCheckResult.Blocked)
        assertTrue(SsrfGuard.validateUrlSyntax("http://169.254.169.254/latest/meta-data") is SsrfCheckResult.Blocked)
        assertTrue(SsrfGuard.validateUrlSyntax("http://10.0.0.5/internal") is SsrfCheckResult.Blocked)
        assertTrue(SsrfGuard.validateUrlSyntax("http://192.168.1.1/router") is SsrfCheckResult.Blocked)
        assertTrue(SsrfGuard.validateUrlSyntax("file:///etc/passwd") is SsrfCheckResult.Blocked)
    }

    @Test
    fun ssrfGuard_allowsPublicHttpsApi() {
        assertTrue(SsrfGuard.validateUrlSyntax("https://api.openai.com/v1/models") is SsrfCheckResult.Allowed)
        assertTrue(SsrfGuard.validateUrlSyntax("https://jsonplaceholder.typicode.com/posts/1") is SsrfCheckResult.Allowed)
    }

    @Test
    fun secretRedactor_masksKnownAndPatternSecrets() {
        val raw = "Authorization: Bearer super_secret_token_987654321 and key sk-proj1234567890abcdef"
        val redacted = SecretRedactor.redact(raw, listOf("super_secret_token_987654321"))
        assertFalse(redacted.contains("super_secret_token_987654321"))
        assertFalse(redacted.contains("sk-proj1234567890abcdef"))
        assertTrue(redacted.contains("[REDACTED]"))
        assertEquals("sk-••••cdef", SecretRedactor.maskHint("sk-proj1234567890abcdef"))
    }

    @Test
    fun workflowCodec_roundTripsNodesAndEdges() {
        val nodes = listOf(
            WorkflowNode("n1", NodeType.MANUAL_TRIGGER, "Start", mapOf("samplePayload" to "{}")),
            WorkflowNode("n2", NodeType.AI_PROMPT, "Summarize", mapOf("prompt" to "Hi {{n1.body}}"))
        )
        val edges = listOf(WorkflowEdge("e1", "n1", "n2"))
        val decodedNodes = WorkflowCodec.decodeNodes(WorkflowCodec.encodeNodes(nodes))
        val decodedEdges = WorkflowCodec.decodeEdges(WorkflowCodec.encodeEdges(edges))
        assertEquals(2, decodedNodes.size)
        assertEquals(NodeType.AI_PROMPT, decodedNodes[1].type)
        assertEquals(1, decodedEdges.size)
        assertEquals("n2", decodedEdges[0].toNodeId)
    }

    @Test
    fun dailyReport_countsOnlySuccessAsCompletedAndNeutralizesCsv() {
        val now = com.google.firebase.Timestamp.now()
        val executions = listOf(
            com.example.data.ExecutionDoc(id = "e1", workflowId = "w1", workflowName = "Invoice Flow", status = "SUCCESS", totalDurationMs = 120, createdAt = now),
            com.example.data.ExecutionDoc(id = "e2", workflowId = "w1", workflowName = "Invoice Flow", status = "FAILED", totalDurationMs = 80, createdAt = now),
            com.example.data.ExecutionDoc(id = "e3", workflowId = "w2", workflowName = "Lead Hook", status = "CANCELLED", totalDurationMs = 40, createdAt = now),
            com.example.data.ExecutionDoc(id = "e4", workflowId = "w2", workflowName = "Lead Hook", status = "AWAITING_APPROVAL", totalDurationMs = 60, createdAt = now)
        )
        val report = com.example.data.DailyReportGenerator.generate(
            executions = executions,
            approvals = emptyList(),
            range = com.example.data.ReportRange.ALL_TIME,
            timezone = com.example.data.ReportTimezone.IST
        )
        assertEquals(4, report.totalRuns)
        assertEquals(1, report.completedRuns)
        assertEquals(1, report.failedRuns)
        assertEquals(1, report.cancelledRuns)
        assertEquals(1, report.awaitingApprovalRuns)
        assertEquals("Asia/Kolkata", report.timezone.tzId)

        val formulaSafe = com.example.data.DailyReportGenerator.csvCell("=CMD|' /C calc'!A0")
        assertTrue(formulaSafe.startsWith("\"'="))
        val csv = com.example.data.DailyReportGenerator.buildCsvContent(report)
        assertTrue(csv.contains("Completed (SUCCESS only),1"))
    }

    @Test
    fun localBackup_verifiesChecksumAndBlocksTamperedRestore() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val mgr = com.example.data.LocalBackupManager(ctx)
        val wf = com.example.data.WorkflowDoc(
            id = "wf_1",
            name = "Public Status Monitor",
            triggerType = "SCHEDULE",
            missedRunPolicy = "RUN_ON_RESUME",
            nodesJson = WorkflowCodec.encodeNodes(listOf(WorkflowNode("n1", NodeType.MANUAL_TRIGGER, "Start")))
        )
        val meta = mgr.createBackup("Test WS", listOf(wf), emptyList(), emptyList(), emptyList()).getOrThrow()
        assertTrue(meta.integrityOk)
        val loaded = mgr.loadVerifiedBackup(meta.fileName).getOrThrow()
        assertEquals(1, loaded.workflows.size)
        assertEquals("RUN_ON_RESUME", loaded.workflows.first().missedRunPolicy)

        // Tamper with backup file and confirm integrity rejection
        val file = mgr.getFile(meta.fileName)!!
        file.writeText(file.readText().replace("Public Status Monitor", "Tampered Name"))
        val tamperedList = mgr.listBackups().first { it.fileName == meta.fileName }
        assertFalse(tamperedList.integrityOk)
        assertTrue(mgr.loadVerifiedBackup(meta.fileName).isFailure)
        assertTrue(mgr.deleteBackup(meta.fileName))
    }

    @Test
    fun workflowEngine_validateBlocksSsrfUrls() {
        val nodes = listOf(
            WorkflowNode("n1", NodeType.HTTP_REQUEST, "Unsafe Call", mapOf("url" to "http://169.254.169.254/latest/meta-data"))
        )
        val issues = com.example.data.WorkflowEngine.validateGraph(nodes, emptyList())
        assertTrue(issues.any { it.severity == "ERROR" && it.message.contains("Blocked") })
    }
}
