package com.example

import com.example.data.NodeExecOutcome
import com.example.data.NodeType
import com.example.data.WorkflowEdge
import com.example.data.WorkflowEngine
import com.example.data.WorkflowNode
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AiflowBranchingEngineTest {

    private fun n(
        id: String,
        type: NodeType,
        label: String = id,
        config: Map<String, String> = emptyMap(),
        retryCount: Int = 0,
        timeoutSec: Int = 10
    ) = WorkflowNode(
        id = id,
        type = type,
        label = label,
        config = config,
        retryCount = retryCount,
        timeoutSec = timeoutSec
    )

    private fun e(from: String, to: String, label: String = "") =
        WorkflowEdge(id = "${from}_to_${to}_$label", fromNodeId = from, toNodeId = to, conditionLabel = label)

    @Test
    fun ifCondition_trueBranchRuns_falseBranchSkipped() = runTest {
        val nodes = listOf(
            n("trig", NodeType.MANUAL_TRIGGER),
            n("cond", NodeType.IF_CONDITION, config = mapOf("left" to "{{last}}", "operator" to "contains", "right" to "urgent")),
            n("yes", NodeType.TRANSFORM_JSON, config = mapOf("template" to "HIGH")),
            n("no", NodeType.TRANSFORM_JSON, config = mapOf("template" to "LOW"))
        )
        val edges = listOf(
            e("trig", "cond"),
            e("cond", "yes", "true"),
            e("cond", "no", "false")
        )
        val res = WorkflowEngine.executeGraph(
            executionId = "exec_if_true",
            nodes = nodes,
            edges = edges,
            workflowRequiresApproval = false
        ) { node, ctx, last ->
            when (node.type) {
                NodeType.MANUAL_TRIGGER -> NodeExecOutcome(true, "manual", "urgent ticket", mapOf("output" to "urgent ticket"))
                NodeType.IF_CONDITION -> {
                    val (ok, expr) = WorkflowEngine.evaluateCondition(node.config, ctx, last)
                    val out = if (ok) "TRUE" else "FALSE"
                    NodeExecOutcome(true, expr, out, mapOf("output" to out), routeDecision = out)
                }
                else -> NodeExecOutcome(true, node.id, node.config["template"].orEmpty(), mapOf("output" to node.config["template"].orEmpty()))
            }
        }
        assertEquals("SUCCESS", res.status)
        assertEquals("SUCCESS", res.logs.first { it.nodeId == "yes" }.status)
        assertEquals("SKIPPED", res.logs.first { it.nodeId == "no" }.status)
    }

    @Test
    fun ifCondition_falseBranchExecutesInsteadOfSkippingEverything() = runTest {
        val nodes = listOf(
            n("trig", NodeType.MANUAL_TRIGGER),
            n("cond", NodeType.IF_CONDITION, config = mapOf("left" to "10", "operator" to "gt", "right" to "50")),
            n("yes", NodeType.TRANSFORM_JSON, config = mapOf("template" to "BIG")),
            n("no", NodeType.TRANSFORM_JSON, config = mapOf("template" to "SMALL")),
            n("after_no", NodeType.TRANSFORM_JSON, config = mapOf("template" to "SMALL_DONE"))
        )
        val edges = listOf(
            e("trig", "cond"),
            e("cond", "yes", "true"),
            e("cond", "no", "false"),
            e("no", "after_no")
        )
        val res = WorkflowEngine.executeGraph(
            executionId = "exec_if_false",
            nodes = nodes,
            edges = edges,
            workflowRequiresApproval = false
        ) { node, ctx, last ->
            when (node.type) {
                NodeType.IF_CONDITION -> {
                    val (ok, expr) = WorkflowEngine.evaluateCondition(node.config, ctx, last)
                    val out = if (ok) "TRUE" else "FALSE"
                    NodeExecOutcome(true, expr, out, mapOf("output" to out), routeDecision = out)
                }
                else -> NodeExecOutcome(true, node.id, node.config["template"] ?: "ok", mapOf("output" to (node.config["template"] ?: "ok")))
            }
        }
        assertEquals("SUCCESS", res.status)
        assertEquals("SKIPPED", res.logs.first { it.nodeId == "yes" }.status)
        assertEquals("SUCCESS", res.logs.first { it.nodeId == "no" }.status)
        assertEquals("SUCCESS", res.logs.first { it.nodeId == "after_no" }.status)
        assertEquals("SMALL_DONE", res.logs.first { it.nodeId == "after_no" }.outputPreview)
    }

    @Test
    fun multipleAndNestedIfConditions_routeCorrectly() = runTest {
        val nodes = listOf(
            n("trig", NodeType.MANUAL_TRIGGER),
            n("if1", NodeType.IF_CONDITION, config = mapOf("left" to "25", "operator" to "gte", "right" to "18")),
            n("if2", NodeType.IF_CONDITION, config = mapOf("left" to "vip", "operator" to "equals", "right" to "standard")),
            n("t1", NodeType.TRANSFORM_JSON),
            n("t2", NodeType.TRANSFORM_JSON),
            n("t3", NodeType.TRANSFORM_JSON)
        )
        val edges = listOf(
            e("trig", "if1"),
            e("if1", "if2", "true"),
            e("if1", "t1", "false"),
            e("if2", "t2", "true"),
            e("if2", "t3", "false")
        )
        val res = WorkflowEngine.executeGraph(
            executionId = "exec_nested",
            nodes = nodes,
            edges = edges,
            workflowRequiresApproval = false
        ) { node, ctx, last ->
            if (node.type == NodeType.IF_CONDITION) {
                val (ok, expr) = WorkflowEngine.evaluateCondition(node.config, ctx, last)
                val out = if (ok) "TRUE" else "FALSE"
                NodeExecOutcome(true, expr, out, mapOf("output" to out), routeDecision = out)
            } else {
                NodeExecOutcome(true, node.id, node.id, mapOf("output" to node.id))
            }
        }
        assertEquals("SUCCESS", res.status)
        assertEquals("SKIPPED", res.logs.first { it.nodeId == "t1" }.status)
        assertEquals("SKIPPED", res.logs.first { it.nodeId == "t2" }.status)
        assertEquals("SUCCESS", res.logs.first { it.nodeId == "t3" }.status)
    }

    @Test
    fun evaluateCondition_supportsCompoundAndOrAndRegexOperators() {
        val andTrue = WorkflowEngine.evaluateCondition(
            mapOf(
                "left" to "100", "operator" to "gt", "right" to "50",
                "combinator" to "AND",
                "left2" to "invoice-99", "operator2" to "regex", "right2" to "^invoice-\\d+$"
            ),
            emptyMap(), ""
        )
        assertTrue(andTrue.first)

        val andFalse = WorkflowEngine.evaluateCondition(
            mapOf(
                "left" to "100", "operator" to "gt", "right" to "50",
                "combinator" to "AND",
                "left2" to "hello", "operator2" to "equals", "right2" to "world"
            ),
            emptyMap(), ""
        )
        assertFalse(andFalse.first)

        val orTrue = WorkflowEngine.evaluateCondition(
            mapOf(
                "left" to "10", "operator" to "gt", "right" to "50",
                "combinator" to "OR",
                "left2" to "alpha", "operator2" to "not_equals", "right2" to "beta"
            ),
            emptyMap(), ""
        )
        assertTrue(orTrue.first)
    }

    @Test
    fun switchRouting_matchesCaseAndFallsBackToDefault() = runTest {
        val nodes = listOf(
            n("trig", NodeType.MANUAL_TRIGGER),
            n("sw", NodeType.SWITCH, config = mapOf("expression" to "{{last}}")),
            n("c_billing", NodeType.TRANSFORM_JSON),
            n("c_sales", NodeType.TRANSFORM_JSON),
            n("c_def", NodeType.TRANSFORM_JSON)
        )
        val edges = listOf(
            e("trig", "sw"),
            e("sw", "c_billing", "billing"),
            e("sw", "c_sales", "sales"),
            e("sw", "c_def", "default")
        )

        val matchRes = WorkflowEngine.executeGraph("sw_match", nodes, edges, false) { node, _, last ->
            when (node.type) {
                NodeType.MANUAL_TRIGGER -> NodeExecOutcome(true, "in", "sales", mapOf("output" to "sales"))
                NodeType.SWITCH -> NodeExecOutcome(true, "sw", last, mapOf("output" to last), routeDecision = last)
                else -> NodeExecOutcome(true, node.id, node.id, mapOf("output" to node.id))
            }
        }
        assertEquals("SUCCESS", matchRes.status)
        assertEquals("SKIPPED", matchRes.logs.first { it.nodeId == "c_billing" }.status)
        assertEquals("SUCCESS", matchRes.logs.first { it.nodeId == "c_sales" }.status)
        assertEquals("SKIPPED", matchRes.logs.first { it.nodeId == "c_def" }.status)

        val defRes = WorkflowEngine.executeGraph("sw_def", nodes, edges, false) { node, _, last ->
            when (node.type) {
                NodeType.MANUAL_TRIGGER -> NodeExecOutcome(true, "in", "unknown_dept", mapOf("output" to "unknown_dept"))
                NodeType.SWITCH -> NodeExecOutcome(true, "sw", last, mapOf("output" to last), routeDecision = last)
                else -> NodeExecOutcome(true, node.id, node.id, mapOf("output" to node.id))
            }
        }
        assertEquals("SUCCESS", defRes.status)
        assertEquals("SKIPPED", defRes.logs.first { it.nodeId == "c_billing" }.status)
        assertEquals("SKIPPED", defRes.logs.first { it.nodeId == "c_sales" }.status)
        assertEquals("SUCCESS", defRes.logs.first { it.nodeId == "c_def" }.status)
    }

    @Test
    fun parallelFanOutAndMerge_combinesAllActiveBranches() = runTest {
        val nodes = listOf(
            n("trig", NodeType.MANUAL_TRIGGER),
            n("b1", NodeType.TRANSFORM_JSON),
            n("b2", NodeType.TRANSFORM_JSON),
            n("merge", NodeType.TRANSFORM_JSON)
        )
        val edges = listOf(
            e("trig", "b1"),
            e("trig", "b2"),
            e("b1", "merge"),
            e("b2", "merge")
        )
        var mergedInput = ""
        val res = WorkflowEngine.executeGraph("exec_parallel", nodes, edges, false) { node, _, last ->
            when (node.id) {
                "b1" -> NodeExecOutcome(true, "b1", "PART_A", mapOf("output" to "PART_A"))
                "b2" -> NodeExecOutcome(true, "b2", "PART_B", mapOf("output" to "PART_B"))
                "merge" -> {
                    mergedInput = last
                    NodeExecOutcome(true, last, "MERGED:$last", mapOf("output" to "MERGED:$last"))
                }
                else -> NodeExecOutcome(true, "t", "START", mapOf("output" to "START"))
            }
        }
        assertEquals("SUCCESS", res.status)
        assertTrue(mergedInput.contains("PART_A"))
        assertTrue(mergedInput.contains("PART_B"))
        assertEquals(4, res.logs.size)
    }

    @Test
    fun branchErrorRouting_isolatesFailureWhenErrorEdgePresent() = runTest {
        val nodes = listOf(
            n("trig", NodeType.MANUAL_TRIGGER),
            n("risky", NodeType.TRANSFORM_JSON),
            n("ok_next", NodeType.TRANSFORM_JSON),
            n("recover", NodeType.TRANSFORM_JSON),
            n("sibling", NodeType.TRANSFORM_JSON)
        )
        val edges = listOf(
            e("trig", "risky"),
            e("trig", "sibling"),
            e("risky", "ok_next"),
            e("risky", "recover", "error")
        )
        val res = WorkflowEngine.executeGraph("exec_err_route", nodes, edges, false) { node, _, _ ->
            if (node.id == "risky") {
                NodeExecOutcome(false, "risky", "", error = "boom")
            } else {
                NodeExecOutcome(true, node.id, "ok", mapOf("output" to "ok"))
            }
        }
        assertEquals("SUCCESS", res.status)
        assertEquals("FAILED", res.logs.first { it.nodeId == "risky" }.status)
        assertEquals("SKIPPED", res.logs.first { it.nodeId == "ok_next" }.status)
        assertEquals("SUCCESS", res.logs.first { it.nodeId == "recover" }.status)
        assertEquals("SUCCESS", res.logs.first { it.nodeId == "sibling" }.status)
    }

    @Test
    fun unhandledBranchFailure_marksWorkflowFailed() = runTest {
        val nodes = listOf(
            n("trig", NodeType.MANUAL_TRIGGER),
            n("bad", NodeType.TRANSFORM_JSON)
        )
        val edges = listOf(e("trig", "bad"))
        val res = WorkflowEngine.executeGraph("exec_fail", nodes, edges, false) { node, _, _ ->
            if (node.id == "bad") NodeExecOutcome(false, "bad", "", error = "crash")
            else NodeExecOutcome(true, "trig", "go", mapOf("output" to "go"))
        }
        assertEquals("FAILED", res.status)
        assertNotNull(res.errorSummary)
        assertTrue(res.errorSummary!!.contains("crash"))
    }

    @Test
    fun retrySucceedsOnSecondAttempt_andCancellationHalts() = runTest {
        val attempts = AtomicInteger(0)
        val retryNodes = listOf(n("flaky", NodeType.MANUAL_TRIGGER, retryCount = 2))
        val retryRes = WorkflowEngine.executeGraph("exec_retry", retryNodes, emptyList(), false) { _, _, _ ->
            if (attempts.incrementAndGet() < 2) NodeExecOutcome(false, "try", "", error = "transient")
            else NodeExecOutcome(true, "try", "recovered", mapOf("output" to "recovered"))
        }
        assertEquals("SUCCESS", retryRes.status)
        assertEquals(2, attempts.get())

        val cancelNodes = listOf(n("a", NodeType.MANUAL_TRIGGER))
        val cancelRes = WorkflowEngine.executeGraph("exec_cancel", cancelNodes, emptyList(), false, isCancelled = { true }) { _, _, _ ->
            delay(10)
            NodeExecOutcome(true, "a", "a")
        }
        assertEquals("CANCELLED", cancelRes.status)
    }

    @Test
    fun resumeAfterApproval_preservesPriorIfBranchDecision() = runTest {
        val nodes = listOf(
            n("trig", NodeType.MANUAL_TRIGGER),
            n("cond", NodeType.IF_CONDITION, config = mapOf("left" to "no", "operator" to "equals", "right" to "yes")),
            n("yes_gate", NodeType.APPROVAL_GATE),
            n("no_action", NodeType.TRANSFORM_JSON)
        )
        val edges = listOf(
            e("trig", "cond"),
            e("cond", "yes_gate", "true"),
            e("cond", "no_action", "false")
        )
        val existingLogs = listOf(
            com.example.data.NodeExecutionLog("trig", "trig", "MANUAL_TRIGGER", "SUCCESS", 1L, "", "no"),
            com.example.data.NodeExecutionLog("cond", "cond", "IF_CONDITION", "SUCCESS", 1L, "(no equals yes)", "FALSE")
        )
        val res = WorkflowEngine.executeGraph(
            executionId = "exec_resume",
            nodes = nodes,
            edges = edges,
            workflowRequiresApproval = true,
            resumeFromNodeIndex = 2,
            existingLogs = existingLogs,
            bypassApprovalOnce = true
        ) { node, _, _ ->
            NodeExecOutcome(true, node.id, "done", mapOf("output" to "done"))
        }
        assertEquals("SUCCESS", res.status)
        assertEquals("SKIPPED", res.logs.first { it.nodeId == "yes_gate" }.status)
        assertEquals("SUCCESS", res.logs.first { it.nodeId == "no_action" }.status)
    }

    @Test
    fun validateGraph_flagsSubWorkflowAndSwitchWarnings() {
        val nodes = listOf(
            n("sw", NodeType.SWITCH),
            n("sub", NodeType.SUB_WORKFLOW),
            n("ok", NodeType.TRANSFORM_JSON)
        )
        val edges = listOf(e("sw", "ok", "vip"))
        val issues = WorkflowEngine.validateGraph(nodes, edges)
        assertTrue(issues.any { it.severity == "ERROR" && it.message.contains("targetWorkflowId") })
        assertTrue(issues.any { it.severity == "WARN" && it.message.contains("default") })
    }
}
