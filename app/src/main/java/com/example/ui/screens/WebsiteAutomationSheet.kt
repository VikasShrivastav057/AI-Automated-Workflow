package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.components.CodeBlock
import com.example.ui.theme.LocalAiflowColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WebsiteAutomationSheet(
    busy: Boolean,
    output: String?,
    error: String?,
    onAnalyze: (url: String, goal: String) -> Unit,
    onCreateWorkflowFromGoal: (url: String, goal: String) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalAiflowColors.current
    var url by remember { mutableStateOf("https://jsonplaceholder.typicode.com/posts/1") }
    var goal by remember { mutableStateOf("Extract the title, key facts, and summarize changes to monitor.") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                Icon(Icons.Rounded.Language, contentDescription = null, tint = ext.info)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Website Automation Studio", style = MaterialTheme.typography.headlineSmall)
            }

            Surface(
                color = ext.warning.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, ext.warning.copy(alpha = 0.35f)),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Shield, contentDescription = null, tint = ext.warning, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        "API-first & permitted public pages only. Never bypasses CAPTCHA, MFA, or anti-bot protections; internal IPs are blocked.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.warning
                    )
                }
            }

            OutlinedTextField(
                value = url,
                onValueChange = { url = it },
                label = { Text("Public Page or API URL") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("website_url_input")
            )

            OutlinedTextField(
                value = goal,
                onValueChange = { goal = it },
                label = { Text("What should AIFlow monitor or extract?") },
                minLines = 2,
                modifier = Modifier.fillMaxWidth()
            )

            Button(
                onClick = { onAnalyze(url, goal) },
                enabled = !busy && url.isNotBlank() && goal.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("website_analyze_button")
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Fetching & analyzing safely…")
                } else {
                    Text("Inspect Page & Build Extraction Rules")
                }
            }

            if (!error.isNullOrBlank()) {
                Text(error, style = MaterialTheme.typography.bodySmall, color = ext.danger)
            }

            if (!output.isNullOrBlank()) {
                CodeBlock(output, label = "Extraction Plan & Preview")
                OutlinedButton(
                    onClick = {
                        onCreateWorkflowFromGoal(url, goal)
                        onDismiss()
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Convert to Monitoring Workflow")
                }
            }
        }
    }
}
