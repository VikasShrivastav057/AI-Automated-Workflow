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
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.WorkOutline
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
fun CareerAgentSheet(
    busy: Boolean,
    output: String?,
    error: String?,
    onAnalyze: (profileSummary: String, jobDescription: String) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = LocalAiflowColors.current
    var profile by remember { mutableStateOf("") }
    var jd by remember { mutableStateOf("") }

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
                Icon(Icons.Rounded.WorkOutline, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Spacer(modifier = Modifier.width(8.dp))
                Text("Career Agent (Optional Module)", style = MaterialTheme.typography.headlineSmall)
            }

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
                        "Factual accuracy enforced: never fabricates experience, certifications, or skills. User-assisted workflows only.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.success
                    )
                }
            }

            OutlinedTextField(
                value = profile,
                onValueChange = { profile = it },
                label = { Text("Your Real Skills & Experience Summary") },
                placeholder = { Text("e.g. 5 yrs Product Manager, API platforms, SQL, LLM evaluations...") },
                minLines = 3,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("career_profile_input")
            )

            OutlinedTextField(
                value = jd,
                onValueChange = { jd = it },
                label = { Text("Target Job Description") },
                placeholder = { Text("Paste public job description text here...") },
                minLines = 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("career_jd_input")
            )

            Button(
                onClick = { onAnalyze(profile, jd) },
                enabled = !busy && profile.isNotBlank() && jd.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("career_analyze_button")
            ) {
                if (busy) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Scoring role factually…")
                } else {
                    Text("Analyze Fit, Gaps & Interview Prep")
                }
            }

            if (!error.isNullOrBlank()) {
                Text(error, style = MaterialTheme.typography.bodySmall, color = ext.danger)
            }

            if (!output.isNullOrBlank()) {
                CodeBlock(output, label = "Factual Match & Prep Brief")
            }
        }
    }
}
