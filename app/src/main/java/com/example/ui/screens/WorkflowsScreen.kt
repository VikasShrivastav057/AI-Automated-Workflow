package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.GeneratedWorkflowResult
import com.example.data.TemplateDef
import com.example.data.WorkflowDoc
import com.example.ui.components.AiflowCard
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.StatusPill
import com.example.ui.components.statusColorFor
import com.example.ui.theme.LocalAiflowColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkflowsScreen(
    workflows: List<WorkflowDoc>,
    templates: List<TemplateDef>,
    nlBusy: Boolean,
    nlPreview: GeneratedWorkflowResult?,
    nlError: String?,
    openNlSheetInitially: Boolean,
    onNlSheetConsumed: () -> Unit,
    onOpenWorkflow: (String) -> Unit,
    onCreateBlank: (name: String, triggerType: String) -> Unit,
    onInstallTemplate: (TemplateDef) -> Unit,
    onToggleStatus: (WorkflowDoc) -> Unit,
    onDeleteWorkflow: (String) -> Unit,
    onGenerateWithAi: (String) -> Unit,
    onAcceptGenerated: (GeneratedWorkflowResult) -> Unit,
    onClearNlPreview: () -> Unit
) {
    val ext = LocalAiflowColors.current
    var filter by remember { mutableStateOf("ALL") }
    var searchQuery by remember { mutableStateOf("") }
    var pendingDeleteWorkflow by remember { mutableStateOf<WorkflowDoc?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var showTemplatesSheet by remember { mutableStateOf(false) }
    var showNlSheet by remember(openNlSheetInitially) { mutableStateOf(openNlSheetInitially) }

    androidx.compose.runtime.LaunchedEffect(openNlSheetInitially) {
        if (openNlSheetInitially) {
            onNlSheetConsumed()
        }
    }

    val filtered = remember(workflows, filter, searchQuery) {
        workflows.filter { wf ->
            (filter == "ALL" || wf.status == filter) &&
                (searchQuery.isBlank() ||
                    wf.name.contains(searchQuery, ignoreCase = true) ||
                    wf.description.contains(searchQuery, ignoreCase = true) ||
                    wf.triggerType.contains(searchQuery, ignoreCase = true))
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Workflows", style = MaterialTheme.typography.headlineLarge)
                    Text(
                        "Build visually, install templates, or describe in plain language",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { showNlSheet = true },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("open_nl_builder_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("AI Builder")
                }
                OutlinedButton(
                    onClick = { showTemplatesSheet = true },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("open_templates_button"),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Rounded.Layers, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Templates")
                }
                Surface(
                    onClick = { showCreateDialog = true },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    modifier = Modifier
                        .size(48.dp)
                        .testTag("create_blank_workflow_button")
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Rounded.Add, contentDescription = "Blank workflow", tint = MaterialTheme.colorScheme.primary)
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = { searchQuery = it },
                placeholder = { Text("Search workflows by name, trigger, or description…") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("workflow_search_input")
            )
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("ALL", "ACTIVE", "DRAFT", "PAUSED").forEach { tab ->
                    item {
                        FilterChip(
                            selected = filter == tab,
                            onClick = { filter = tab },
                            label = { Text(tab) }
                        )
                    }
                }
            }
        }

        if (filtered.isEmpty()) {
            item {
                EmptyStatePanel(
                    icon = Icons.Rounded.AccountTree,
                    title = if (filter == "ALL") "Build your first automation" else "No $filter workflows",
                    message = "Use the Gemini AI Builder to generate a multi-step graph from a sentence, or pick a proven starter template.",
                    action = {
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = { showNlSheet = true }) { Text("Describe with AI") }
                            OutlinedButton(onClick = { showTemplatesSheet = true }) { Text("Browse Templates") }
                        }
                    }
                )
            }
        } else {
            items(filtered, key = { it.id }) { wf ->
                AiflowCard(onClick = { onOpenWorkflow(wf.id) }, modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                Box(
                                    modifier = Modifier
                                        .size(38.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .background(MaterialTheme.colorScheme.primaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.AccountTree, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(wf.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        "${wf.triggerType} • ${wf.parsedNodes().size} nodes • v${wf.version}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            StatusPill(wf.status, statusColorFor(wf.status))
                        }

                        if (wf.description.isNotBlank()) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                wf.description,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (wf.requiresApproval) {
                                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = ext.warning, modifier = Modifier.size(15.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Approval gate", style = MaterialTheme.typography.labelSmall, color = ext.warning)
                                }
                                Spacer(modifier = Modifier.width(10.dp))
                                Text(
                                    "${wf.runCount} runs • Last: ${wf.lastRunStatus}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row {
                                IconButton(onClick = { onToggleStatus(wf) }) {
                                    Icon(
                                        imageVector = if (wf.status == "ACTIVE") Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                        contentDescription = if (wf.status == "ACTIVE") "Pause" else "Activate",
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = { pendingDeleteWorkflow = wf },
                                    modifier = Modifier.testTag("delete_workflow_${wf.id}")
                                ) {
                                    Icon(
                                        Icons.Rounded.DeleteOutline,
                                        contentDescription = "Delete workflow",
                                        tint = ext.danger
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }

    pendingDeleteWorkflow?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDeleteWorkflow = null },
            title = { Text("Delete Workflow?") },
            text = { Text("Permanently remove '${target.name}'? This cannot be undone.") },
            confirmButton = {
                Button(
                    onClick = {
                        onDeleteWorkflow(target.id)
                        pendingDeleteWorkflow = null
                    },
                    modifier = Modifier.testTag("confirm_delete_workflow_button")
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(
                    onClick = { pendingDeleteWorkflow = null },
                    modifier = Modifier.testTag("cancel_delete_workflow_button")
                ) { Text("Cancel") }
            }
        )
    }

    if (showCreateDialog) {
        var name by remember { mutableStateOf("") }
        var trigger by remember { mutableStateOf("MANUAL") }
        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text("New Workflow") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = it },
                        label = { Text("Workflow Name") },
                        placeholder = { Text("e.g. Daily API Digest") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Trigger", style = MaterialTheme.typography.labelMedium)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("MANUAL", "WEBHOOK", "SCHEDULE", "GMAIL").forEach { t ->
                            item {
                                FilterChip(selected = trigger == t, onClick = { trigger = t }, label = { Text(t) })
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = {
                    onCreateBlank(name.ifBlank { "Untitled Workflow" }, trigger)
                    showCreateDialog = false
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showTemplatesSheet) {
        ModalBottomSheet(
            onDismissRequest = { showTemplatesSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text("Starter Templates", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Install and customize immediately. Consequential nodes include approval gates by default.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                templates.forEach { tpl ->
                    AiflowCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(tpl.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                StatusPill(tpl.category, ext.info, showDot = false)
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(tpl.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("${tpl.nodes.size} nodes • ${tpl.triggerType}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Button(
                                    onClick = {
                                        onInstallTemplate(tpl)
                                        showTemplatesSheet = false
                                    }
                                ) { Text("Install") }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showNlSheet) {
        var promptText by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = {
                showNlSheet = false
                onClearNlPreview()
            },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Natural Language → Workflow", style = MaterialTheme.typography.headlineSmall)
                }
                Text(
                    "Describe an automation in ordinary English. Gemini will design a safe graph with approval checkpoints before external actions.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedTextField(
                    value = promptText,
                    onValueChange = { promptText = it },
                    label = { Text("Describe your automation") },
                    placeholder = { Text("Every morning check invoices in Gmail, extract vendor & amount, add to Sheets, and notify Telegram after approval.") },
                    minLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("nl_prompt_input")
                )

                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(
                        "Fetch JSON from a public API, summarize with AI, and pause for approval before notifying Telegram",
                        "When a client webhook arrives, qualify the lead with AI and draft a reply for my approval"
                    ).forEach { example ->
                        item {
                            Surface(
                                onClick = { promptText = example },
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                border = BorderStroke(1.dp, ext.cardBorder)
                            ) {
                                Text(
                                    text = example.take(44) + "…",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 10.dp)
                                )
                            }
                        }
                    }
                }

                Button(
                    onClick = { onGenerateWithAi(promptText) },
                    enabled = !nlBusy && promptText.isNotBlank(),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                        .testTag("nl_generate_button")
                ) {
                    if (nlBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Designing workflow with Gemini…")
                    } else {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Generate Workflow Graph")
                    }
                }

                if (!nlError.isNullOrBlank()) {
                    Surface(
                        color = ext.danger.copy(alpha = 0.14f),
                        shape = RoundedCornerShape(10.dp),
                        border = BorderStroke(1.dp, ext.danger.copy(alpha = 0.4f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(nlError, color = ext.danger, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(12.dp))
                    }
                }

                if (nlPreview != null) {
                    AiflowCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(nlPreview.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                StatusPill(nlPreview.triggerType, ext.info, showDot = false)
                            }
                            Text(nlPreview.summary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            nlPreview.nodes.forEachIndexed { idx, node ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text("${idx + 1}.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(node.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                                    StatusPill(node.sideEffect.label, statusColorFor(node.sideEffect.label), showDot = false)
                                }
                            }
                            if (nlPreview.missingCredentials.isNotEmpty()) {
                                Text(
                                    "Recommended setup: ${nlPreview.missingCredentials.joinToString(", ")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = ext.warning
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Button(
                                onClick = {
                                    onAcceptGenerated(nlPreview)
                                    showNlSheet = false
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("nl_accept_button")
                            ) {
                                Text("Save & Open in Visual Editor")
                            }
                        }
                    }
                }
            }
        }
    }
}
