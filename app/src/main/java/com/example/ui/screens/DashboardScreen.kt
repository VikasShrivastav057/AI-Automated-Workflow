package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Logout
import androidx.compose.material.icons.rounded.PendingActions
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AiAgentDoc
import com.example.data.ApprovalDoc
import com.example.data.ConnectorDoc
import com.example.data.ExecutionDoc
import com.example.data.UserProfileDoc
import com.example.data.WorkflowDoc
import com.example.ui.components.AiflowCard
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.statusColorFor
import com.example.ui.theme.Cyan400
import com.example.ui.theme.Indigo400
import com.example.ui.theme.Indigo500
import com.example.ui.theme.LocalAiflowColors
import com.example.ui.theme.ObsidianBase

@Composable
fun DashboardScreen(
    profile: UserProfileDoc?,
    userEmail: String,
    workflows: List<WorkflowDoc>,
    executions: List<ExecutionDoc>,
    approvals: List<ApprovalDoc>,
    connectors: List<ConnectorDoc>,
    agents: List<AiAgentDoc>,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onRenameWorkspace: (String) -> Unit,
    onOpenWorkflow: (String) -> Unit,
    onNavigateWorkflows: () -> Unit,
    onOpenNlBuilder: () -> Unit,
    onNavigateApiBuilder: () -> Unit,
    onNavigateApprovals: () -> Unit,
    onNavigateVault: () -> Unit,
    onNavigateReports: (Int) -> Unit,
    onSignOut: () -> Unit
) {
    val ext = LocalAiflowColors.current
    val activeCount = workflows.count { it.status == "ACTIVE" }
    val pendingApprovals = approvals.filter { it.status == "PENDING" }
    val successRuns = executions.count { it.status == "SUCCESS" }
    val failedRuns = executions.count { it.status == "FAILED" }
    val successRate = if (executions.isEmpty()) 0 else (successRuns * 100) / executions.size
    val connectedCount = connectors.count { it.status == "CONNECTED" }

    var showWorkspaceDialog by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Hero Command Banner
        item {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(20.dp))
                    .background(ObsidianBase)
            ) {
                Image(
                    painter = painterResource(R.drawable.hero_aiflow_mesh_1797738595362),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .matchParentSize()
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.horizontalGradient(
                                listOf(
                                    ObsidianBase.copy(alpha = 0.94f),
                                    ObsidianBase.copy(alpha = 0.72f),
                                    ObsidianBase.copy(alpha = 0.45f)
                                )
                            )
                        )
                )
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Image(
                                painter = painterResource(R.drawable.ic_aiflow_icon_1797738575344),
                                contentDescription = "AIFlow",
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                Surface(
                                    onClick = { showWorkspaceDialog = true },
                                    color = Color.Transparent,
                                    shape = RoundedCornerShape(6.dp)
                                ) {
                                    Text(
                                        text = profile?.workspaceName ?: "AIFlow Studio",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    text = "${profile?.planTier ?: "Free"} • $userEmail",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Color(0xFF94A3B8),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                        Row {
                            IconButton(onClick = onToggleTheme, modifier = Modifier.testTag("toggle_theme_button")) {
                                Icon(
                                    imageVector = if (darkTheme) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                    contentDescription = "Toggle theme",
                                    tint = Color.White
                                )
                            }
                            IconButton(onClick = onSignOut, modifier = Modifier.testTag("sign_out_button")) {
                                Icon(
                                    imageVector = Icons.Rounded.Logout,
                                    contentDescription = "Sign out",
                                    tint = Color(0xFFCBD5E1)
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(18.dp))
                    Text(
                        text = "Automation Control Plane",
                        style = MaterialTheme.typography.headlineMedium,
                        color = Color.White
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Universal engine active • SSRF & secret redaction enforced",
                        style = MaterialTheme.typography.bodySmall,
                        color = Cyan400
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = onOpenNlBuilder,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = Indigo500, contentColor = Color.White),
                            modifier = Modifier.testTag("hero_nl_build_button")
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Build with AI")
                        }
                        Surface(
                            onClick = onNavigateApiBuilder,
                            shape = RoundedCornerShape(12.dp),
                            color = Color.White.copy(alpha = 0.12f),
                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.2f)),
                            modifier = Modifier.testTag("hero_api_builder_button")
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Rounded.Api, contentDescription = null, tint = Cyan400, modifier = Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text("API Builder", style = MaterialTheme.typography.labelLarge, color = Color.White)
                            }
                        }
                    }
                }
            }
        }

        // Pending Approvals Alert Banner
        if (pendingApprovals.isNotEmpty()) {
            item {
                Surface(
                    onClick = onNavigateApprovals,
                    shape = MaterialTheme.shapes.medium,
                    color = ext.warning.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, ext.warning.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("pending_approvals_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(ext.warning.copy(alpha = 0.2f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.PendingActions, contentDescription = null, tint = ext.warning)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${pendingApprovals.size} approval${if (pendingApprovals.size > 1) "s" else ""} waiting",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onBackground
                            )
                            Text(
                                text = "Paused before sending external messages or writes",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Icon(
                            Icons.AutoMirrored.Rounded.ArrowForward,
                            contentDescription = "Review approvals",
                            tint = ext.warning
                        )
                    }
                }
            }
        }

        // Metrics Grid
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricTile(
                        label = "Workflows",
                        value = "${workflows.size}",
                        hint = "$activeCount active",
                        icon = Icons.Rounded.AccountTree,
                        tint = Indigo400,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "Executions",
                        value = "${executions.size}",
                        hint = if (executions.isEmpty()) "No runs yet" else "$successRate% ok • $failedRuns failed",
                        icon = Icons.Rounded.CheckCircle,
                        tint = if (failedRuns > 0) ext.warning else ext.success,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                    MetricTile(
                        label = "Connected",
                        value = "$connectedCount",
                        hint = "Gemini AI live",
                        icon = Icons.Rounded.Hub,
                        tint = ext.info,
                        modifier = Modifier.weight(1f)
                    )
                    MetricTile(
                        label = "AI Agents",
                        value = "${agents.size}",
                        hint = "${pendingApprovals.size} pending gates",
                        icon = Icons.Rounded.Shield,
                        tint = ext.warning,
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }

        // Quick Module Shortcuts
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    QuickChip("Daily Reports", Icons.Rounded.CheckCircle) { onNavigateReports(0) }
                }
                item {
                    QuickChip("Health", Icons.Rounded.Shield) { onNavigateReports(1) }
                }
                item {
                    QuickChip("Backups", Icons.Rounded.Key) { onNavigateReports(2) }
                }
                item {
                    QuickChip("New Workflow", Icons.Rounded.PlayArrow, onNavigateWorkflows)
                }
                item {
                    QuickChip("BYOK Vault", Icons.Rounded.Key, onNavigateVault)
                }
                item {
                    QuickChip("Approvals", Icons.Rounded.PendingActions, onNavigateApprovals)
                }
                item {
                    QuickChip("API Request", Icons.Rounded.Api, onNavigateApiBuilder)
                }
            }
        }

        // Recent Workflows
        item {
            SectionHeader(
                title = "Your Workflows",
                subtitle = if (workflows.isEmpty()) "Install a starter template or describe one with AI" else "Tap to open the visual node canvas",
                actionLabel = "All",
                onAction = onNavigateWorkflows
            )
        }

        if (workflows.isEmpty()) {
            item {
                EmptyStatePanel(
                    icon = Icons.Rounded.AccountTree,
                    title = "No workflows yet",
                    message = "Start from a ready-made template (REST API → AI Brief, Invoice Extractor) or describe an automation in plain English.",
                    action = {
                        Button(onClick = onOpenNlBuilder, modifier = Modifier.testTag("empty_build_with_ai_button")) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Generate First Workflow")
                        }
                    }
                )
            }
        } else {
            items(workflows.take(3), key = { it.id }) { wf ->
                AiflowCard(onClick = { onOpenWorkflow(wf.id) }, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(42.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Rounded.AccountTree, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        }
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(wf.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${wf.parsedNodes().size} nodes • v${wf.version} • ${wf.runCount} runs",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(wf.status, statusColorFor(wf.status))
                    }
                }
            }
        }

        // Recent Executions
        item {
            SectionHeader(
                title = "Recent Executions",
                subtitle = "Live redacted execution telemetry",
                actionLabel = "Logs",
                onAction = onNavigateApprovals
            )
        }

        if (executions.isEmpty()) {
            item {
                AiflowCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "No executions recorded yet. Open any workflow and tap Test Run.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }
        } else {
            items(executions.take(4), key = { it.id }) { ex ->
                AiflowCard(onClick = onNavigateApprovals, modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(ex.workflowName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${ex.mode} • ${ex.parsedLogs().size} steps • ${ex.totalDurationMs}ms",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(ex.status.replace("_", " "), statusColorFor(ex.status))
                    }
                }
            }
        }

        item { Spacer(modifier = Modifier.height(16.dp)) }
    }

    if (showWorkspaceDialog) {
        var name by remember(profile) { mutableStateOf(profile?.workspaceName ?: "AIFlow Studio") }
        AlertDialog(
            onDismissRequest = { showWorkspaceDialog = false },
            title = { Text("Rename Workspace") },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Workspace Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onRenameWorkspace(name)
                    showWorkspaceDialog = false
                }) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showWorkspaceDialog = false }) { Text("Cancel") }
            }
        )
    }
}

@Composable
private fun MetricTile(
    label: String,
    value: String,
    hint: String,
    icon: ImageVector,
    tint: Color,
    modifier: Modifier = Modifier
) {
    AiflowCard(modifier = modifier) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            }
            Spacer(modifier = Modifier.height(8.dp))
            Text(value, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Bold)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = tint)
        }
    }
}

@Composable
private fun QuickChip(label: String, icon: ImageVector, onClick: () -> Unit) {
    val ext = LocalAiflowColors.current
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, ext.cardBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}
