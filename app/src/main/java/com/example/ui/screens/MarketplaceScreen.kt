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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import com.example.data.ConnectorDoc
import com.example.data.CredentialMetaDoc
import com.example.data.GeneratedConnectorResult
import com.example.data.HttpRequestDraft
import com.example.data.HttpTestResult
import com.example.data.NativeConnectorSeed
import com.example.ui.components.AiflowCard
import com.example.ui.components.CodeBlock
import com.example.ui.components.StatusPill
import com.example.ui.components.statusColorFor
import com.example.ui.theme.LocalAiflowColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarketplaceScreen(
    nativeCatalog: List<NativeConnectorSeed>,
    userConnectors: List<ConnectorDoc>,
    credentials: List<CredentialMetaDoc>,
    apiBusy: Boolean,
    apiResult: HttpTestResult?,
    connBuildBusy: Boolean,
    connBuildPreview: GeneratedConnectorResult?,
    connBuildError: String?,
    openApiBuilderInitially: Boolean,
    onApiBuilderConsumed: () -> Unit,
    onConnectNative: (NativeConnectorSeed) -> Unit,
    onSendApiTest: (HttpRequestDraft) -> Unit,
    onSaveApiAsConnector: (String, HttpRequestDraft) -> Unit,
    onImportOpenApi: (String) -> Unit,
    onBuildConnectorWithAi: (String) -> Unit,
    onSaveBuiltConnector: (GeneratedConnectorResult, String) -> Unit,
    onClearConnectorPreview: () -> Unit,
    webBusy: Boolean = false,
    webOutput: String? = null,
    webError: String? = null,
    onInspectWebsite: (String, String) -> Unit = { _, _ -> },
    onCreateMonitorWorkflow: (String, String) -> Unit = { _, _ -> },
    onClearWebsite: () -> Unit = {}
) {
    val ext = LocalAiflowColors.current
    var selectedTab by remember(openApiBuilderInitially) { mutableIntStateOf(if (openApiBuilderInitially) 1 else 0) }
    androidx.compose.runtime.LaunchedEffect(openApiBuilderInitially) {
        if (openApiBuilderInitially) onApiBuilderConsumed()
    }

    var searchQuery by remember { mutableStateOf("") }
    var categoryFilter by remember { mutableStateOf("ALL") }
    var showAiBuilderSheet by remember { mutableStateOf(false) }
    var showOpenApiSheet by remember { mutableStateOf(false) }
    var showWebsiteSheet by remember { mutableStateOf(false) }

    val connectedKeys = remember(userConnectors) { userConnectors.filter { it.status == "CONNECTED" }.map { it.key }.toSet() }
    val filteredNative = remember(nativeCatalog, searchQuery, categoryFilter) {
        nativeCatalog.filter { seed ->
            (categoryFilter == "ALL" || seed.category == categoryFilter) &&
                (searchQuery.isBlank() || seed.name.contains(searchQuery, true) || seed.description.contains(searchQuery, true))
        }
    }
    val customConnectors = remember(userConnectors, nativeCatalog) {
        val nativeKeys = nativeCatalog.map { it.key }.toSet()
        userConnectors.filter { it.key !in nativeKeys }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .padding(horizontal = 16.dp)
            .padding(top = 16.dp)
    ) {
        Text("Integrations", style = MaterialTheme.typography.headlineLarge)
        Text(
            "Framework-first catalog, Universal API builder, OpenAPI import & AI Connector Builder",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(12.dp))

        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
            listOf("Marketplace", "API Builder").forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = selectedTab == idx,
                    onClick = { selectedTab = idx },
                    shape = SegmentedButtonDefaults.itemShape(idx, 2),
                    modifier = Modifier.testTag("marketplace_tab_$idx")
                ) { Text(label) }
            }
        }
        Spacer(modifier = Modifier.height(12.dp))

        if (selectedTab == 0) {
            LazyColumn(
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Button(
                            onClick = { showAiBuilderSheet = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_ai_connector_builder_button")
                        ) {
                            Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("AI Builder")
                        }
                        OutlinedButton(
                            onClick = { showOpenApiSheet = true },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("open_openapi_import_button")
                        ) {
                            Icon(Icons.Rounded.Code, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("OpenAPI")
                        }
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    OutlinedButton(
                        onClick = {
                            onClearWebsite()
                            showWebsiteSheet = true
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("open_website_studio_button")
                    ) {
                        Icon(Icons.Rounded.Language, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Website Automation Studio (API-First)")
                    }
                }

                item {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                        placeholder = { Text("Search connectors (Gmail, HTTP, OpenAI, MCP…)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                item {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("ALL", "API", "AI", "COMMUNICATION", "PRODUCTIVITY", "CRM", "CAREER").forEach { cat ->
                            item {
                                FilterChip(
                                    selected = categoryFilter == cat,
                                    onClick = { categoryFilter = cat },
                                    label = { Text(cat) }
                                )
                            }
                        }
                    }
                }

                if (customConnectors.isNotEmpty()) {
                    item {
                        Text(
                            "Your Custom & Imported Connectors",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 6.dp)
                        )
                    }
                    items(customConnectors, key = { it.id }) { conn ->
                        AiflowCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(conn.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                                    StatusPill(conn.source, ext.info, showDot = false)
                                }
                                Text(conn.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(
                                    "${conn.baseUrl} • ${conn.parsedActions().size} actions • Auth: ${conn.authType}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                item {
                    Text(
                        "Native Framework Catalog (${filteredNative.size})",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }

                items(filteredNative, key = { it.key }) { seed ->
                    val isConnected = seed.key in connectedKeys || seed.key == "google_gemini"
                    AiflowCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                                    Icon(Icons.Rounded.Hub, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Column {
                                        Text(seed.name, style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            "${seed.category} • ${seed.actions.size} actions • ${seed.authType}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                                if (seed.isBeta) {
                                    StatusPill("BETA", ext.info, showDot = false)
                                }
                            }
                            Text(seed.description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    seed.docsNote,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                if (isConnected) {
                                    StatusPill("CONNECTED", ext.success)
                                } else {
                                    Button(onClick = { onConnectNative(seed) }) {
                                        Text("Connect")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } else {
            UniversalApiBuilderPane(
                credentials = credentials,
                busy = apiBusy,
                result = apiResult,
                onSend = onSendApiTest,
                onSaveConnector = onSaveApiAsConnector
            )
        }
    }

    // AI Connector Builder Sheet
    if (showAiBuilderSheet) {
        var docs by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = {
                showAiBuilderSheet = false
                onClearConnectorPreview()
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
                    Text("AI Connector Builder", style = MaterialTheme.typography.headlineSmall)
                }
                Text(
                    "Paste API documentation text or endpoint notes. Gemini generates a validated declarative connector definition (never arbitrary code).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = docs,
                    onValueChange = { docs = it },
                    label = { Text("API Documentation / Endpoints") },
                    placeholder = { Text("Example: Linear GraphQL API https://api.linear.app/graphql, Bearer auth, createIssue & listIssues...") },
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(
                    onClick = { onBuildConnectorWithAi(docs) },
                    enabled = !connBuildBusy && docs.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (connBuildBusy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Analyzing docs with Gemini…")
                    } else {
                        Text("Generate Connector Definition")
                    }
                }
                if (!connBuildError.isNullOrBlank()) {
                    Text(connBuildError, style = MaterialTheme.typography.bodySmall, color = ext.danger)
                }
                if (connBuildPreview != null) {
                    ConnectorPreviewCard(connBuildPreview) {
                        onSaveBuiltConnector(connBuildPreview, "AI_BUILT")
                        showAiBuilderSheet = false
                    }
                }
            }
        }
    }

    // OpenAPI Import Sheet
    if (showOpenApiSheet) {
        var spec by remember {
            mutableStateOf(
                """
                {
                  "openapi": "3.0.3",
                  "info": { "title": "JSONPlaceholder Demo", "description": "Public test REST API" },
                  "servers": [{ "url": "https://jsonplaceholder.typicode.com" }],
                  "paths": {
                    "/posts": {
                      "get": { "operationId": "listPosts", "summary": "List posts" },
                      "post": { "operationId": "createPost", "summary": "Create post" }
                    },
                    "/posts/{id}": {
                      "delete": { "operationId": "deletePost", "summary": "Delete post" }
                    }
                  }
                }
                """.trimIndent()
            )
        }
        ModalBottomSheet(
            onDismissRequest = {
                showOpenApiSheet = false
                onClearConnectorPreview()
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
                Text("Import OpenAPI 3.x JSON", style = MaterialTheme.typography.headlineSmall)
                OutlinedTextField(
                    value = spec,
                    onValueChange = { spec = it },
                    label = { Text("OpenAPI Specification JSON") },
                    minLines = 7,
                    modifier = Modifier.fillMaxWidth()
                )
                Button(onClick = { onImportOpenApi(spec) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Parse Endpoints")
                }
                if (!connBuildError.isNullOrBlank()) {
                    Text(connBuildError, style = MaterialTheme.typography.bodySmall, color = ext.danger)
                }
                if (connBuildPreview != null) {
                    ConnectorPreviewCard(connBuildPreview) {
                        onSaveBuiltConnector(connBuildPreview, "OPENAPI")
                        showOpenApiSheet = false
                    }
                }
            }
        }
    }

    if (showWebsiteSheet) {
        WebsiteAutomationSheet(
            busy = webBusy,
            output = webOutput,
            error = webError,
            onAnalyze = onInspectWebsite,
            onCreateWorkflowFromGoal = onCreateMonitorWorkflow,
            onDismiss = { showWebsiteSheet = false }
        )
    }
}

@Composable
private fun ConnectorPreviewCard(preview: GeneratedConnectorResult, onSave: () -> Unit) {
    val ext = LocalAiflowColors.current
    AiflowCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(preview.name, style = MaterialTheme.typography.titleMedium)
            Text("${preview.baseUrl} • Auth: ${preview.authType}", style = MaterialTheme.typography.labelSmall, color = ext.info)
            preview.actions.take(8).forEach { act ->
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("${act.method} ${act.path}", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
                    StatusPill(act.sideEffect.label, statusColorFor(act.sideEffect.label), showDot = false)
                }
            }
            Button(onClick = onSave, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Save, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Save to Marketplace")
            }
        }
    }
}

@Composable
private fun UniversalApiBuilderPane(
    credentials: List<CredentialMetaDoc>,
    busy: Boolean,
    result: HttpTestResult?,
    onSend: (HttpRequestDraft) -> Unit,
    onSaveConnector: (String, HttpRequestDraft) -> Unit
) {
    val ext = LocalAiflowColors.current
    var draft by remember { mutableStateOf(HttpRequestDraft()) }
    var connectorName by remember { mutableStateOf("My REST API") }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = 28.dp)
    ) {
        item {
            Surface(
                color = ext.success.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, ext.success.copy(alpha = 0.35f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = ext.success, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "SSRF Guard active: blocks localhost, private RFC1918 IPs, and metadata endpoints across redirects.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.success
                    )
                }
            }
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("GET", "POST", "PUT", "PATCH", "DELETE").forEach { m ->
                    item {
                        FilterChip(selected = draft.method == m, onClick = { draft = draft.copy(method = m) }, label = { Text(m) })
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = draft.url,
                onValueChange = { draft = draft.copy(url = it) },
                label = { Text("Request URL") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("api_url_input")
            )
        }

        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("NONE", "BEARER", "API_KEY", "BASIC", "CUSTOM_HEADER").forEach { auth ->
                    item {
                        FilterChip(selected = draft.authType == auth, onClick = { draft = draft.copy(authType = auth) }, label = { Text(auth) })
                    }
                }
            }
        }

        if (draft.authType != "NONE" && credentials.isNotEmpty()) {
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(credentials, key = { it.id }) { cred ->
                        FilterChip(
                            selected = draft.credentialId == cred.id,
                            onClick = { draft = draft.copy(credentialId = cred.id) },
                            label = { Text("${cred.label} (${cred.keyHint})") }
                        )
                    }
                }
            }
        }

        item {
            OutlinedTextField(
                value = draft.headersText,
                onValueChange = { draft = draft.copy(headersText = it) },
                label = { Text("Headers (Key: Value per line)") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )
        }

        if (draft.method in setOf("POST", "PUT", "PATCH")) {
            item {
                OutlinedTextField(
                    value = draft.bodyJson,
                    onValueChange = { draft = draft.copy(bodyJson = it) },
                    label = { Text("JSON Body") },
                    minLines = 3,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }

        item {
            OutlinedTextField(
                value = draft.jsonPathExpr,
                onValueChange = { draft = draft.copy(jsonPathExpr = it) },
                label = { Text("Response JSONPath Extractor") },
                placeholder = { Text("$.title or $.data.items[0].name") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { onSend(draft) },
                    enabled = !busy,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("api_send_button")
                ) {
                    if (busy) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    } else {
                        Icon(Icons.Rounded.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Test Send")
                    }
                }
            }
        }

        if (result != null) {
            item {
                AiflowCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            StatusPill(
                                label = if (result.isSuccess) "HTTP ${result.statusCode}" else "BLOCKED / ERROR",
                                color = if (result.isSuccess) ext.success else ext.danger
                            )
                            Text("${result.durationMs}ms", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (result.errorMessage.isNotBlank()) {
                            Text(result.errorMessage, style = MaterialTheme.typography.bodySmall, color = ext.danger)
                        }
                        if (result.extractedValue.isNotBlank()) {
                            CodeBlock(result.extractedValue, label = "Extracted (${draft.jsonPathExpr})")
                        }
                        if (result.bodyRedacted.isNotBlank()) {
                            CodeBlock(result.bodyRedacted.take(1800), label = "Response Body (redacted)")
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = connectorName,
                                onValueChange = { connectorName = it },
                                label = { Text("Save as connector") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(onClick = { onSaveConnector(connectorName, draft) }) {
                                Text("Save")
                            }
                        }
                    }
                }
            }
        }
    }
}
