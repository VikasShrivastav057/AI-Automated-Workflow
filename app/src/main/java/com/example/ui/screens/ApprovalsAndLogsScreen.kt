package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PendingActions
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.ApprovalDoc
import com.example.data.AuditLogDoc
import com.example.data.ExecutionDoc
import com.example.data.WorkflowDoc
import com.example.ui.components.AiflowCard
import com.example.ui.components.CodeBlock
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.StatusPill
import com.example.ui.components.statusColorFor
import com.example.ui.theme.LocalAiflowColors

@Composable
fun ApprovalsAndLogsScreen(
    approvals: List<ApprovalDoc>,
    executions: List<ExecutionDoc>,
    auditLogs: List<AuditLogDoc>,
    workflows: List<WorkflowDoc>,
    onDecideApproval: (ApprovalDoc, Boolean, String) -> Unit,
    onRetryWorkflow: (WorkflowDoc) -> Unit,
    onOpenReports: () -> Unit = {}
) {
    val ext = LocalAiflowColors.current
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Approvals", "Executions", "Audit")
    val pendingCount = approvals.count { it.status == "PENDING" }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Activity & Control", style = MaterialTheme.typography.headlineLarge)
                Text(
                    "Approvals, execution logs, and audit trail",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            OutlinedButton(
                onClick = onOpenReports,
                modifier = Modifier.testTag("activity_open_reports_button")
            ) {
                Text("Reports")
            }
        }
        Spacer(modifier = Modifier.height(12.dp))

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            tabs.forEachIndexed { idx, title ->
                val label = if (idx == 0 && pendingCount > 0) "$title ($pendingCount)" else title
                SegmentedButton(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    shape = SegmentedButtonDefaults.itemShape(idx, tabs.size),
                    modifier = Modifier.testTag("activity_tab_$idx")
                ) {
                    Text(label, maxLines = 1)
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        when (selectedTab) {
            0 -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    if (approvals.isEmpty()) {
                        item {
                            EmptyStatePanel(
                                icon = Icons.Rounded.PendingActions,
                                title = "All clear",
                                message = "When a workflow reaches an Approval Gate or external-message step, it pauses safely here for your review."
                            )
                        }
                    } else {
                        items(approvals, key = { it.id }) { approval ->
                            ApprovalCard(
                                approval = approval,
                                onDecide = { approved, note -> onDecideApproval(approval, approved, note) }
                            )
                        }
                    }
                }
            }
            1 -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    if (executions.isEmpty()) {
                        item {
                            EmptyStatePanel(
                                icon = Icons.Rounded.History,
                                title = "No executions yet",
                                message = "Run any workflow from the Visual Editor to inspect per-node inputs, redacted outputs, and timings."
                            )
                        }
                    } else {
                        items(executions, key = { it.id }) { exec ->
                            var expanded by remember(exec.id) { mutableStateOf(false) }
                            AiflowCard(onClick = { expanded = !expanded }, modifier = Modifier.fillMaxWidth()) {
                                Column(modifier = Modifier.padding(14.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(exec.workflowName, style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                "${exec.mode} • ${exec.totalDurationMs}ms • ${exec.parsedLogs().size} steps",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        StatusPill(exec.status.replace("_", " "), statusColorFor(exec.status))
                                    }

                                    if (!exec.errorSummary.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(6.dp))
                                        Text(exec.errorSummary, style = MaterialTheme.typography.bodySmall, color = ext.danger)
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(
                                                if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(18.dp)
                                            )
                                            Spacer(modifier = Modifier.width(4.dp))
                                            Text(
                                                if (expanded) "Hide step trace" else "Inspect step trace",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        val wf = workflows.firstOrNull { it.id == exec.workflowId }
                                        if (wf != null && exec.status == "FAILED") {
                                            Surface(
                                                onClick = { onRetryWorkflow(wf) },
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.primaryContainer
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Icon(Icons.Rounded.Refresh, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                                                    Spacer(modifier = Modifier.width(4.dp))
                                                    Text("Retry", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                                }
                                            }
                                        }
                                    }

                                    if (expanded) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        exec.parsedLogs().forEach { log ->
                                            Surface(
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                                shape = RoundedCornerShape(10.dp),
                                                border = BorderStroke(1.dp, ext.cardBorder),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .padding(bottom = 8.dp)
                                            ) {
                                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                    Row(
                                                        modifier = Modifier.fillMaxWidth(),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(log.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                                        Text("${log.durationMs}ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                        Spacer(modifier = Modifier.width(6.dp))
                                                        StatusPill(log.status, statusColorFor(log.status), showDot = false)
                                                    }
                                                    if (log.outputPreview.isNotBlank()) {
                                                        CodeBlock(log.outputPreview.take(900), label = "Output (redacted)")
                                                    }
                                                    if (log.error.isNotBlank()) {
                                                        Text(log.error, style = MaterialTheme.typography.bodySmall, color = ext.danger)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 24.dp)
                ) {
                    if (auditLogs.isEmpty()) {
                        item {
                            EmptyStatePanel(
                                icon = Icons.Rounded.Security,
                                title = "Audit log is empty",
                                message = "Security-sensitive actions, credential rotations, approvals, and API requests are logged here (append-only)."
                            )
                        }
                    } else {
                        items(auditLogs, key = { it.id }) { log ->
                            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(log.action, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                                        Text(log.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text("target: ${log.target}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    StatusPill(log.severity, statusColorFor(log.severity), showDot = false)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ApprovalCard(
    approval: ApprovalDoc,
    onDecide: (Boolean, String) -> Unit
) {
    val ext = LocalAiflowColors.current
    var note by remember(approval.id) { mutableStateOf("") }
    AiflowCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(approval.workflowName, style = MaterialTheme.typography.titleMedium)
                    Text("Paused at: ${approval.nodeLabel}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                StatusPill(approval.sideEffectLevel.replace("_", " "), statusColorFor(approval.sideEffectLevel))
            }

            CodeBlock(approval.payloadPreview, label = "Action Payload Preview (redacted)")

            if (approval.status == "PENDING") {
                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it },
                    label = { Text("Optional review note") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { onDecide(false, note) },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ext.danger),
                        border = BorderStroke(1.dp, ext.danger.copy(alpha = 0.6f)),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("approval_reject_${approval.id}")
                    ) {
                        Icon(Icons.Rounded.Close, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Reject")
                    }
                    Button(
                        onClick = { onDecide(true, note) },
                        colors = ButtonDefaults.buttonColors(containerColor = ext.success),
                        modifier = Modifier
                            .weight(1f)
                            .testTag("approval_approve_${approval.id}")
                    ) {
                        Icon(Icons.Rounded.Check, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Approve & Run")
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    StatusPill(approval.status, statusColorFor(approval.status))
                    if (!approval.decisionNote.isNullOrBlank()) {
                        Text(approval.decisionNote, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
