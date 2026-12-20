package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Schema
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.GraphValidationIssue
import com.example.data.NodeCategory
import com.example.data.NodeType
import com.example.data.WorkflowDoc
import com.example.data.WorkflowEdge
import com.example.data.WorkflowNode
import com.example.ui.components.StatusPill
import com.example.ui.components.statusColorFor
import com.example.ui.theme.LocalAiflowColors
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowEditorScreen(
    workflow: WorkflowDoc,
    isRunning: Boolean,
    liveStatuses: Map<String, String>,
    onValidate: (List<WorkflowNode>, List<WorkflowEdge>) -> List<GraphValidationIssue>,
    onSave: (name: String, description: String, triggerType: String, nodes: List<WorkflowNode>, edges: List<WorkflowEdge>, status: String, requiresApproval: Boolean, scheduleExpr: String?, missedRunPolicy: String) -> Unit,
    onRun: (WorkflowDoc) -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val ext = LocalAiflowColors.current
    var name by remember(workflow.id) { mutableStateOf(workflow.name) }
    var description by remember(workflow.id) { mutableStateOf(workflow.description) }
    var triggerType by remember(workflow.id) { mutableStateOf(workflow.triggerType) }
    var status by remember(workflow.id) { mutableStateOf(workflow.status) }
    var requiresApproval by remember(workflow.id) { mutableStateOf(workflow.requiresApproval) }
    var scheduleExpr by remember(workflow.id) { mutableStateOf(workflow.scheduleExpr.orEmpty()) }
    var missedRunPolicy by remember(workflow.id) { mutableStateOf(workflow.missedRunPolicy) }
    var nodes by remember(workflow.id, workflow.version) { mutableStateOf(workflow.parsedNodes()) }
    var edges by remember(workflow.id, workflow.version) { mutableStateOf(workflow.parsedEdges()) }

    var selectedNode by remember { mutableStateOf<WorkflowNode?>(null) }
    var showAddNodeSheet by remember { mutableStateOf(false) }
    var showSettingsSheet by remember { mutableStateOf(false) }

    val issues = remember(nodes, edges) { onValidate(nodes, edges) }

    fun rebuildSequentialEdges(updatedNodes: List<WorkflowNode>): List<WorkflowEdge> =
        updatedNodes.zipWithNext().mapIndexed { idx, (a, b) ->
            WorkflowEdge("e_${idx + 1}", a.id, b.id)
        }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Editor Top Bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(1.dp, ext.cardBorder),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("editor_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "v${workflow.version} • ${nodes.size} nodes • $status",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(onClick = { showSettingsSheet = true }) {
                        Icon(Icons.Rounded.Tune, contentDescription = "Workflow settings")
                    }
                    IconButton(
                        onClick = {
                            onSave(name, description, triggerType, nodes, edges, status, requiresApproval, scheduleExpr.ifBlank { null }, missedRunPolicy)
                        },
                        modifier = Modifier.testTag("editor_save_button")
                    ) {
                        Icon(Icons.Rounded.Save, contentDescription = "Save workflow", tint = MaterialTheme.colorScheme.primary)
                    }
                }

                // Action Row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Button(
                        onClick = {
                            val snapshot = workflow.copy(
                                name = name,
                                description = description,
                                triggerType = triggerType,
                                nodesJson = com.example.data.WorkflowCodec.encodeNodes(nodes),
                                edgesJson = com.example.data.WorkflowCodec.encodeEdges(edges),
                                requiresApproval = requiresApproval,
                                status = status,
                                missedRunPolicy = missedRunPolicy
                            )
                            onSave(name, description, triggerType, nodes, edges, status, requiresApproval, scheduleExpr.ifBlank { null }, missedRunPolicy)
                            onRun(snapshot)
                        },
                        enabled = !isRunning && issues.none { it.severity == "ERROR" },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("editor_test_run_button")
                    ) {
                        if (isRunning) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Executing…")
                        } else {
                            Icon(Icons.Rounded.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Test Run")
                        }
                    }

                    Surface(
                        onClick = { showAddNodeSheet = true },
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.testTag("editor_add_node_button")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Node", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }

        // Validation Banner
        if (issues.isNotEmpty()) {
            val isErr = issues.any { it.severity == "ERROR" }
            val tint = if (isErr) ext.danger else ext.warning
            Surface(
                color = tint.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, tint.copy(alpha = 0.35f)),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        if (isErr) Icons.Rounded.ErrorOutline else Icons.Rounded.WarningAmber,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = issues.joinToString(" • ") { it.message },
                        style = MaterialTheme.typography.bodySmall,
                        color = tint
                    )
                }
            }
        }

        // Blueprint Grid Visual Node Canvas
        val gridColor = ext.canvasGrid
        val lineColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val step = 28.dp.toPx()
                    var x = 0f
                    while (x < size.width) {
                        var y = 0f
                        while (y < size.height) {
                            drawCircle(
                                color = gridColor,
                                radius = 1.4.dp.toPx(),
                                center = Offset(x, y)
                            )
                            y += step
                        }
                        x += step
                    }
                },
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            itemsIndexed(nodes, key = { _, n -> n.id }) { idx, node ->
                val liveState = liveStatuses[node.id]
                val nodeTint = when (node.type.category) {
                    NodeCategory.TRIGGER -> ext.success
                    NodeCategory.AI -> MaterialTheme.colorScheme.primary
                    NodeCategory.API -> ext.info
                    NodeCategory.LOGIC -> ext.warning
                    NodeCategory.DATA -> MaterialTheme.colorScheme.secondary
                    NodeCategory.ACTION -> ext.danger
                }

                // Node Card
                Surface(
                    onClick = { selectedNode = node },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(
                        width = if (liveState != null) 2.dp else 1.2.dp,
                        color = if (liveState != null) statusColorFor(liveState) else nodeTint.copy(alpha = 0.5f)
                    ),
                    tonalElevation = 2.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("canvas_node_${node.id}")
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(nodeTint.copy(alpha = 0.16f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = when (node.type.category) {
                                            NodeCategory.AI -> Icons.Rounded.AutoAwesome
                                            NodeCategory.API -> Icons.Rounded.Api
                                            NodeCategory.LOGIC -> Icons.Rounded.Shield
                                            NodeCategory.TRIGGER -> Icons.Rounded.PlayArrow
                                            else -> Icons.Rounded.Schema
                                        },
                                        contentDescription = null,
                                        tint = nodeTint,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column {
                                    Text(
                                        text = "${idx + 1}. ${node.label}",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${node.type.category.label} • id:${node.id}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (liveState != null) {
                                StatusPill(liveState.replace("_", " "), statusColorFor(liveState))
                            } else {
                                StatusPill(node.sideEffect.label, statusColorFor(node.sideEffect.label), showDot = false)
                            }
                        }

                        val preview = node.config["url"] ?: node.config["prompt"] ?: node.config["message"]
                            ?: node.config["query"] ?: node.config["template"] ?: node.config["samplePayload"]
                        if (!preview.isNullOrBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = preview,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // Connecting Bézier flow line to next node
                if (idx < nodes.lastIndex) {
                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(34.dp)
                    ) {
                        val cx = size.width / 2f
                        val path = Path().apply {
                            moveTo(cx, 0f)
                            cubicTo(cx, size.height * 0.4f, cx, size.height * 0.6f, cx, size.height)
                        }
                        drawPath(path, color = lineColor, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))
                        drawCircle(color = lineColor, radius = 4.dp.toPx(), center = Offset(cx, size.height - 2.dp.toPx()))
                    }
                }
            }

            item {
                Spacer(modifier = Modifier.height(16.dp))
                Surface(
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, ext.cardBorder),
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Branching Edges (${edges.size})", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Set edge labels to 'true', 'false', 'error', 'default', or a SWITCH case value.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        edges.forEach { edge ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    "${edge.fromNodeId} → ${edge.toNodeId}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                FilterChip(
                                    selected = edge.conditionLabel.isNotBlank(),
                                    onClick = {
                                        val nextLabel = when (edge.conditionLabel.lowercase()) {
                                            "" -> "true"
                                            "true" -> "false"
                                            "false" -> "default"
                                            "default" -> "error"
                                            else -> ""
                                        }
                                        edges = edges.map {
                                            if (it.id == edge.id) it.copy(conditionLabel = nextLabel) else it
                                        }
                                    },
                                    label = { Text(edge.conditionLabel.ifBlank { "always" }) }
                                )
                                IconButton(
                                    onClick = { edges = edges.filterNot { it.id == edge.id } }
                                ) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "Remove edge", tint = ext.danger)
                                }
                            }
                        }
                        if (nodes.size >= 2) {
                            TextButton(
                                onClick = {
                                    val from = nodes.first().id
                                    val to = nodes.last().id
                                    edges = edges + WorkflowEdge("e_${UUID.randomUUID().toString().take(6)}", from, to, "")
                                },
                                modifier = Modifier.testTag("editor_add_edge_button")
                            ) {
                                Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Add Edge (${nodes.size} nodes)")
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(14.dp))
                Surface(
                    onClick = { showAddNodeSheet = true },
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.8f),
                    border = BorderStroke(1.dp, ext.cardBorder)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Append step", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                }
                Spacer(modifier = Modifier.height(24.dp))
            }
        }
    }

    // Add Node Palette Sheet
    if (showAddNodeSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAddNodeSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Add Workflow Node", style = MaterialTheme.typography.headlineSmall)
                NodeType.entries.forEach { nt ->
                    Surface(
                        onClick = {
                            val newId = "n${nodes.size + 1}_${UUID.randomUUID().toString().take(3)}"
                            val defaultCfg = when (nt) {
                                NodeType.HTTP_REQUEST -> mapOf("method" to "GET", "url" to "https://jsonplaceholder.typicode.com/todos/1", "jsonPath" to "$.title")
                                NodeType.AI_PROMPT -> mapOf("prompt" to "Summarize concisely: {{n1.body}}")
                                NodeType.APPROVAL_GATE -> mapOf("message" to "Approve action before proceeding.")
                                else -> emptyMap()
                            }
                            val updated = nodes + WorkflowNode(newId, nt, nt.title, defaultCfg)
                            nodes = updated
                            edges = rebuildSequentialEdges(updated)
                            showAddNodeSheet = false
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        border = BorderStroke(1.dp, ext.cardBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(nt.title, style = MaterialTheme.typography.titleSmall)
                                Text(nt.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            StatusPill(nt.category.label, ext.info, showDot = false)
                        }
                    }
                }
            }
        }
    }

    // Node Config Inspector Sheet
    val editingNode = selectedNode
    if (editingNode != null) {
        var label by remember(editingNode.id) { mutableStateOf(editingNode.label) }
        var primaryField by remember(editingNode.id) {
            mutableStateOf(
                when (editingNode.type) {
                    NodeType.HTTP_REQUEST -> editingNode.config["url"].orEmpty()
                    NodeType.AI_PROMPT -> editingNode.config["prompt"].orEmpty()
                    NodeType.APPROVAL_GATE -> editingNode.config["message"].orEmpty()
                    NodeType.TRANSFORM_JSON -> editingNode.config["template"].orEmpty()
                    NodeType.TELEGRAM_NOTIFY -> editingNode.config["text"].orEmpty()
                    NodeType.GMAIL_SEND -> editingNode.config["body"].orEmpty()
                    NodeType.SHEETS_APPEND -> editingNode.config["row"].orEmpty()
                    NodeType.IF_CONDITION -> editingNode.config["right"].orEmpty()
                    NodeType.SWITCH -> editingNode.config["expression"].orEmpty()
                    NodeType.SUB_WORKFLOW -> editingNode.config["targetWorkflowId"].orEmpty()
                    else -> editingNode.config["samplePayload"].orEmpty()
                }
            )
        }
        var httpMethod by remember(editingNode.id) { mutableStateOf(editingNode.config["method"] ?: "GET") }
        var jsonPath by remember(editingNode.id) { mutableStateOf(editingNode.config["jsonPath"].orEmpty()) }
        var condOp by remember(editingNode.id) { mutableStateOf(editingNode.config["operator"] ?: "contains") }
        var condCombinator by remember(editingNode.id) { mutableStateOf(editingNode.config["combinator"].orEmpty()) }
        var condRight2 by remember(editingNode.id) { mutableStateOf(editingNode.config["right2"].orEmpty()) }

        ModalBottomSheet(
            onDismissRequest = { selectedNode = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(editingNode.type.title, style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
                    Row {
                        val nodeIdx = nodes.indexOfFirst { it.id == editingNode.id }
                        IconButton(
                            onClick = {
                                if (nodeIdx > 0) {
                                    val mutable = nodes.toMutableList()
                                    val tmp = mutable[nodeIdx - 1]
                                    mutable[nodeIdx - 1] = mutable[nodeIdx]
                                    mutable[nodeIdx] = tmp
                                    nodes = mutable
                                    edges = rebuildSequentialEdges(mutable)
                                }
                            },
                            enabled = nodeIdx > 0
                        ) {
                            Icon(Icons.Rounded.ArrowUpward, contentDescription = "Move node up")
                        }
                        IconButton(
                            onClick = {
                                if (nodeIdx in 0 until nodes.lastIndex) {
                                    val mutable = nodes.toMutableList()
                                    val tmp = mutable[nodeIdx + 1]
                                    mutable[nodeIdx + 1] = mutable[nodeIdx]
                                    mutable[nodeIdx] = tmp
                                    nodes = mutable
                                    edges = rebuildSequentialEdges(mutable)
                                }
                            },
                            enabled = nodeIdx in 0 until nodes.lastIndex
                        ) {
                            Icon(Icons.Rounded.ArrowDownward, contentDescription = "Move node down")
                        }
                        IconButton(onClick = {
                            val updated = nodes.filterNot { it.id == editingNode.id }
                            nodes = updated
                            edges = rebuildSequentialEdges(updated)
                            selectedNode = null
                        }) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete node", tint = ext.danger)
                        }
                    }
                }

                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Node Label") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (editingNode.type == NodeType.HTTP_REQUEST) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("GET", "POST", "PUT", "PATCH", "DELETE").forEach { m ->
                            item {
                                FilterChip(selected = httpMethod == m, onClick = { httpMethod = m }, label = { Text(m) })
                            }
                        }
                    }
                    OutlinedTextField(
                        value = primaryField,
                        onValueChange = { primaryField = it },
                        label = { Text("Endpoint URL (SSRF-guarded)") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = jsonPath,
                        onValueChange = { jsonPath = it },
                        label = { Text("JSONPath Extractor (optional)") },
                        placeholder = { Text("$.data.title") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                } else if (editingNode.type == NodeType.IF_CONDITION) {
                    Text("Condition Operator", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("contains", "equals", "not_equals", "gt", "lt", "not_empty", "regex").forEach { op ->
                            item { FilterChip(selected = condOp == op, onClick = { condOp = op }, label = { Text(op) }) }
                        }
                    }
                    OutlinedTextField(
                        value = primaryField,
                        onValueChange = { primaryField = it },
                        label = { Text("Compare Value (right operand)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Compound Logic (optional)", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("", "AND", "OR").forEach { comb ->
                            FilterChip(
                                selected = condCombinator == comb,
                                onClick = { condCombinator = comb },
                                label = { Text(comb.ifBlank { "NONE" }) }
                            )
                        }
                    }
                    if (condCombinator.isNotBlank()) {
                        OutlinedTextField(
                            value = condRight2,
                            onValueChange = { condRight2 = it },
                            label = { Text("Second Condition Value (contains)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                } else {
                    val fieldLabel = when (editingNode.type) {
                        NodeType.AI_PROMPT -> "Prompt Template (use {{n1.body}})"
                        NodeType.APPROVAL_GATE -> "Approval Preview Message"
                        NodeType.SWITCH -> "Switch Expression (e.g. {{n1.body}})"
                        NodeType.SUB_WORKFLOW -> "Target Workflow ID"
                        NodeType.TRANSFORM_JSON -> "Output Template"
                        else -> "Payload / Message Template"
                    }
                    OutlinedTextField(
                        value = primaryField,
                        onValueChange = { primaryField = it },
                        label = { Text(fieldLabel) },
                        minLines = if (editingNode.type == NodeType.SUB_WORKFLOW) 1 else 3,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                Button(
                    onClick = {
                        val updatedCfg = editingNode.config.toMutableMap()
                        when (editingNode.type) {
                            NodeType.HTTP_REQUEST -> {
                                updatedCfg["method"] = httpMethod
                                updatedCfg["url"] = primaryField
                                updatedCfg["jsonPath"] = jsonPath
                            }
                            NodeType.AI_PROMPT -> updatedCfg["prompt"] = primaryField
                            NodeType.APPROVAL_GATE -> updatedCfg["message"] = primaryField
                            NodeType.TRANSFORM_JSON -> updatedCfg["template"] = primaryField
                            NodeType.TELEGRAM_NOTIFY -> updatedCfg["text"] = primaryField
                            NodeType.GMAIL_SEND -> updatedCfg["body"] = primaryField
                            NodeType.SHEETS_APPEND -> updatedCfg["row"] = primaryField
                            NodeType.IF_CONDITION -> {
                                updatedCfg["operator"] = condOp
                                updatedCfg["right"] = primaryField
                                updatedCfg["combinator"] = condCombinator
                                updatedCfg["right2"] = condRight2
                            }
                            NodeType.SWITCH -> updatedCfg["expression"] = primaryField
                            NodeType.SUB_WORKFLOW -> updatedCfg["targetWorkflowId"] = primaryField
                            else -> updatedCfg["samplePayload"] = primaryField
                        }
                        nodes = nodes.map {
                            if (it.id == editingNode.id) it.copy(label = label.ifBlank { it.label }, config = updatedCfg) else it
                        }
                        selectedNode = null
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Rounded.CheckCircle, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Apply Node Config")
                }
            }
        }
    }

    // Workflow Settings Sheet
    if (showSettingsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSettingsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Workflow Settings", style = MaterialTheme.typography.headlineSmall)
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = description, onValueChange = { description = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("DRAFT", "ACTIVE", "PAUSED").forEach { st ->
                        FilterChip(selected = status == st, onClick = { status = st }, label = { Text(st) })
                    }
                }
                if (triggerType == "SCHEDULE") {
                    OutlinedTextField(
                        value = scheduleExpr,
                        onValueChange = { scheduleExpr = it },
                        label = { Text("Cron Expression") },
                        placeholder = { Text("0 9 * * *") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Missed-Run Policy (if offline)", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("SKIP", "RUN_ON_RESUME", "ALERT").forEach { pol ->
                            FilterChip(
                                selected = missedRunPolicy == pol,
                                onClick = { missedRunPolicy = pol },
                                label = { Text(pol.replace("_", " ")) }
                            )
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Require Approval Gate", style = MaterialTheme.typography.titleSmall)
                        Text("Pause before external messages or destructive steps", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = requiresApproval, onCheckedChange = { requiresApproval = it })
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = { showSettingsSheet = false }) { Text("Close") }
                    Button(onClick = {
                        onSave(name, description, triggerType, nodes, edges, status, requiresApproval, scheduleExpr.ifBlank { null }, missedRunPolicy)
                        showSettingsSheet = false
                    }) { Text("Save Settings") }
                }
            }
        }
    }
}
