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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PictureAsPdf
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.TableChart
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.SystemHealthSnapshot
import com.example.data.ApprovalDoc
import com.example.data.DailyBucket
import com.example.data.DailyReportGenerator
import com.example.data.ExecutionDoc
import com.example.data.LocalBackupMeta
import com.example.data.ReportRange
import com.example.data.ReportTimezone
import com.example.ui.components.AiflowCard
import com.example.ui.components.EmptyStatePanel
import com.example.ui.components.SectionHeader
import com.example.ui.components.StatusPill
import com.example.ui.components.statusColorFor
import com.example.ui.theme.LocalAiflowColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ReportsAndHealthScreen(
    initialTab: Int = 0,
    userEmail: String,
    workspaceName: String,
    executions: List<ExecutionDoc>,
    approvals: List<ApprovalDoc>,
    health: SystemHealthSnapshot?,
    backups: List<LocalBackupMeta>,
    onRefreshHealthAndBackups: () -> Unit,
    onExportCsv: (ReportRange, ReportTimezone) -> Unit,
    onExportPdf: (ReportRange, ReportTimezone) -> Unit,
    onCreateBackup: () -> Unit,
    onRestoreBackup: (String) -> Unit,
    onShareBackup: (String) -> Unit,
    onDeleteBackup: (String) -> Unit,
    geminiValidation: com.example.ui.GeminiValidationState = com.example.ui.GeminiValidationState(),
    onRunGeminiValidation: () -> Unit = {},
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val ext = LocalAiflowColors.current
    var selectedTab by remember(initialTab) { mutableIntStateOf(initialTab.coerceIn(0, 3)) }
    val tabs = listOf("Reports", "Health", "Privacy", "Policy")

    var range by remember { mutableStateOf(ReportRange.LAST_7_DAYS) }
    var timezone by remember { mutableStateOf(ReportTimezone.IST) }

    val report = remember(executions, approvals, range, timezone) {
        DailyReportGenerator.generate(executions, approvals, range, timezone)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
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
                    IconButton(onClick = onBack, modifier = Modifier.testTag("reports_back_button")) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text("Reports & Governance", style = MaterialTheme.typography.titleLarge)
                        Text(
                            "Real execution telemetry • local backups • privacy boundary",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(
                        onClick = onRefreshHealthAndBackups,
                        modifier = Modifier.testTag("reports_refresh_button")
                    ) {
                        Icon(Icons.Rounded.Refresh, contentDescription = "Refresh metrics")
                    }
                }
                Spacer(modifier = Modifier.height(6.dp))
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                ) {
                    tabs.forEachIndexed { idx, title ->
                        SegmentedButton(
                            selected = selectedTab == idx,
                            onClick = { selectedTab = idx },
                            shape = SegmentedButtonDefaults.itemShape(idx, tabs.size),
                            modifier = Modifier.testTag("reports_tab_$idx")
                        ) {
                            Text(title, maxLines = 1)
                        }
                    }
                }
                Spacer(modifier = Modifier.height(4.dp))
            }
        }

        when (selectedTab) {
            0 -> DailyReportsTab(
                report = report,
                range = range,
                timezone = timezone,
                onRangeChange = { range = it },
                onTimezoneChange = { timezone = it },
                onExportCsv = { onExportCsv(range, timezone) },
                onExportPdf = { onExportPdf(range, timezone) }
            )
            1 -> SystemHealthTab(
                health = health,
                geminiValidation = geminiValidation,
                onRunGeminiValidation = onRunGeminiValidation,
                onRefresh = onRefreshHealthAndBackups
            )
            2 -> PrivacyAndBackupsTab(
                workspaceName = workspaceName,
                userEmail = userEmail,
                backups = backups,
                onCreateBackup = onCreateBackup,
                onRestoreBackup = onRestoreBackup,
                onShareBackup = onShareBackup,
                onDeleteBackup = onDeleteBackup
            )
            else -> GovernancePolicyTab(userEmail = userEmail)
        }
    }
}

@Composable
private fun DailyReportsTab(
    report: com.example.data.DailyReportSummary,
    range: ReportRange,
    timezone: ReportTimezone,
    onRangeChange: (ReportRange) -> Unit,
    onTimezoneChange: (ReportTimezone) -> Unit,
    onExportCsv: () -> Unit,
    onExportPdf: () -> Unit
) {
    val ext = LocalAiflowColors.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ReportRange.entries) { r ->
                    FilterChip(
                        selected = range == r,
                        onClick = { onRangeChange(r) },
                        label = { Text(r.label) },
                        modifier = Modifier.testTag("report_range_${r.name.lowercase()}")
                    )
                }
            }
        }
        item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(ReportTimezone.entries) { tz ->
                    FilterChip(
                        selected = timezone == tz,
                        onClick = { onTimezoneChange(tz) },
                        label = { Text(tz.label) }
                    )
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = onExportCsv,
                    modifier = Modifier.weight(1f).testTag("export_csv_button")
                ) {
                    Icon(Icons.Rounded.TableChart, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export CSV")
                }
                OutlinedButton(
                    onClick = onExportPdf,
                    modifier = Modifier.weight(1f).testTag("export_pdf_button")
                ) {
                    Icon(Icons.Rounded.PictureAsPdf, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Export PDF")
                }
            }
        }

        // Strict KPI Summary Grid
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SmallKpi("Total Runs", "${report.totalRuns}", "${report.uniqueWorkflowsExecuted} workflows", MaterialTheme.colorScheme.primary, Modifier.weight(1f))
                    SmallKpi("Completed", "${report.completedRuns}", "SUCCESS only", ext.success, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SmallKpi("Failed", "${report.failedRuns}", "${report.cancelledRuns} cancelled", ext.danger, Modifier.weight(1f))
                    SmallKpi("Time Saved*", "${"%.1f".format(Locale.US, report.estimatedMinutesSaved)}m", "ESTIMATE", ext.info, Modifier.weight(1f))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SmallKpi("AI / API Steps", "${report.aiStepsCount} / ${report.apiStepsCount}", "${report.totalStepsExecuted} total steps", ext.warning, Modifier.weight(1f))
                    SmallKpi("Avg Duration", "${report.avgDurationMs}ms", "${report.pendingApprovalsNow} pending now", MaterialTheme.colorScheme.onSurfaceVariant, Modifier.weight(1f))
                }
            }
        }

        // Daily stacked bar chart from real execution records
        item {
            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Daily Executions (${timezone.tzId})", style = MaterialTheme.typography.titleSmall)
                        Text(
                            "Green: OK • Red: Failed",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (report.dailyBuckets.isEmpty() || report.totalRuns == 0) {
                        Text(
                            "No executions in this range yet. Real run data appears automatically after workflow executions.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        ExecutionBarChart(
                            buckets = report.dailyBuckets,
                            successColor = ext.success,
                            failedColor = ext.danger,
                            otherColor = ext.warning
                        )
                    }
                }
            }
        }

        if (report.mostUsedWorkflows.isNotEmpty()) {
            item {
                SectionHeader("Most-Used Workflows", "Ranked by real run count")
            }
            items(report.mostUsedWorkflows) { wf ->
                AiflowCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(wf.workflowName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${wf.successRuns} succeeded • ${wf.failedRuns} failed",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill("${wf.totalRuns} runs", MaterialTheme.colorScheme.primary, showDot = false)
                    }
                }
            }
        }

        item {
            SectionHeader(
                "Activity Table (${report.activityRows.size})",
                "Runs count as completed only when status is SUCCESS"
            )
        }
        if (report.activityRows.isEmpty()) {
            item {
                EmptyStatePanel(
                    icon = Icons.Rounded.Description,
                    title = "No execution records",
                    message = "Run any workflow to populate your Daily Automation Report, CSV exports, and PDF summaries."
                )
            }
        } else {
            items(report.activityRows) { row ->
                AiflowCard(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(row.workflowName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                "${row.timestampLabel} • ${row.mode} • ${row.durationMs}ms",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                "Steps: ${row.succeededSteps} ok / ${row.failedSteps} failed",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        StatusPill(row.status.replace("_", " "), statusColorFor(row.status), showDot = false)
                    }
                }
            }
        }

        item {
            Text(
                "* Time saved is clearly labeled as an estimate (3 min per completed run + 0.5 min per AI/API step). All run counts and durations come directly from real execution records.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun ExecutionBarChart(
    buckets: List<DailyBucket>,
    successColor: Color,
    failedColor: Color,
    otherColor: Color
) {
    val maxTotal = (buckets.maxOfOrNull { it.successCount + it.failedCount + it.otherCount } ?: 1).coerceAtLeast(1)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
        ) {
            val count = buckets.size.coerceAtLeast(1)
            val gap = 10.dp.toPx()
            val barWidth = ((size.width - gap * (count - 1)) / count).coerceAtLeast(8.dp.toPx())
            val maxH = size.height - 8.dp.toPx()

            buckets.forEachIndexed { idx, bucket ->
                val x = idx * (barWidth + gap)
                var currentBottom = size.height

                fun drawSegment(value: Int, color: Color) {
                    if (value <= 0) return
                    val h = (value.toFloat() / maxTotal.toFloat()) * maxH
                    currentBottom -= h
                    drawRoundRect(
                        color = color,
                        topLeft = Offset(x, currentBottom),
                        size = Size(barWidth, (h - 1.dp.toPx()).coerceAtLeast(2.dp.toPx())),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                }

                drawSegment(bucket.successCount, successColor)
                drawSegment(bucket.failedCount, failedColor)
                drawSegment(bucket.otherCount, otherColor)
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            buckets.forEach { b ->
                Text(
                    text = b.shortLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun SystemHealthTab(
    health: SystemHealthSnapshot?,
    geminiValidation: com.example.ui.GeminiValidationState,
    onRunGeminiValidation: () -> Unit,
    onRefresh: () -> Unit
) {
    val ext = LocalAiflowColors.current
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            val statusTint = when (geminiValidation.status) {
                "SUCCESS" -> ext.success
                "FAILED" -> ext.danger
                "RUNNING" -> ext.info
                else -> ext.warning
            }
            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("AI Providers & Gemini Validation", style = MaterialTheme.typography.titleMedium)
                        StatusPill(geminiValidation.status, statusTint, showDot = true)
                    }
                    Text(
                        "Gemini (Android): ${geminiValidation.primaryModel} (fallback: ${geminiValidation.fallbackModel}) via Firebase AI Logic",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        "Groq (Desktop Host): Server-side Node.js API • Default openai/gpt-oss-20b • No key stored in Android APK",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "App Check: ${geminiValidation.appCheckStatus}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (geminiValidation.status == "SUCCESS") {
                        Text(
                            "Live check OK in ${geminiValidation.durationMs}ms • Response: \"${geminiValidation.responsePreview}\"",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.success
                        )
                    } else if (geminiValidation.status == "FAILED" && geminiValidation.errorMessage.isNotBlank()) {
                        Text(
                            "Error (${geminiValidation.durationMs}ms): ${geminiValidation.errorMessage}",
                            style = MaterialTheme.typography.bodySmall,
                            color = ext.danger
                        )
                    }
                    Button(
                        onClick = onRunGeminiValidation,
                        enabled = geminiValidation.status != "RUNNING",
                        modifier = Modifier.fillMaxWidth().testTag("run_gemini_validation_button")
                    ) {
                        Text(if (geminiValidation.status == "RUNNING") "Running Gemini Check…" else "Run Live Gemini Check")
                    }
                }
            }
        }
        if (health == null) {
            item {
                EmptyStatePanel(
                    icon = Icons.Rounded.HealthAndSafety,
                    title = "Capturing metrics…",
                    message = "Tap refresh to inspect real device memory, storage, network, and vault health."
                )
            }
            return@LazyColumn
        }
        item {
            val memFraction = (health.jvmUsedMb.toFloat() / health.jvmMaxMb.toFloat()).coerceIn(0f, 1f)
            val diskUsedFraction = (1.0 - (health.diskFreeGb / health.diskTotalGb)).toFloat().coerceIn(0f, 1f)
            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Live Runtime Telemetry", style = MaterialTheme.typography.titleMedium)
                        StatusPill(
                            if (health.isOnline) health.networkStatus else "OFFLINE",
                            if (health.isOnline) ext.success else ext.danger
                        )
                    }
                    Text("JVM Heap: ${health.jvmUsedMb} MB / ${health.jvmMaxMb} MB • ${health.cpuCores} CPU cores", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { memFraction }, modifier = Modifier.fillMaxWidth())
                    Text("Device Storage: ${"%.1f".format(health.diskFreeGb)} GB free of ${"%.1f".format(health.diskTotalGb)} GB", style = MaterialTheme.typography.bodySmall)
                    LinearProgressIndicator(progress = { diskUsedFraction }, modifier = Modifier.fillMaxWidth())
                    Text(
                        "Local Exports & Backups: ${health.localStorageKb} KB (${health.backupCount} backups, ${health.reportCount} reports) • Vault secrets: ${health.vaultSecretCount}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            SectionHeader("Component Health Matrix", "Measured strictly from live runtime signals")
        }
        items(health.checks) { check ->
            val tint = when (check.status) {
                "HEALTHY" -> ext.success
                "WARN" -> ext.warning
                else -> ext.danger
            }
            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(check.name, style = MaterialTheme.typography.titleSmall)
                        Text(check.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    StatusPill(check.status, tint, showDot = true)
                }
            }
        }
        item {
            OutlinedButton(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text("Re-measure System Health")
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun PrivacyAndBackupsTab(
    workspaceName: String,
    userEmail: String,
    backups: List<LocalBackupMeta>,
    onCreateBackup: () -> Unit,
    onRestoreBackup: (String) -> Unit,
    onShareBackup: (String) -> Unit,
    onDeleteBackup: (String) -> Unit
) {
    val ext = LocalAiflowColors.current
    val dateFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.Lock, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Where Your Data Lives", style = MaterialTheme.typography.titleMedium)
                    }
                    DataMapRow("On-Device Only", "Raw API keys & tokens encrypted via Android Keystore (AES-256-GCM). Excluded from Android cloud backup.")
                    DataMapRow("On-Device Files", "Exported CSV/PDF reports and SHA-256 verified JSON backups stored in app-private filesDir.")
                    DataMapRow("Owner-Scoped Sync", "Workflows, redacted execution logs, approvals, and key hints sync under /users/{uid}/ for $userEmail.")
                    DataMapRow("External Services", "Data leaves the app only to authorized APIs you configure (or built-in Gemini AI Logic when you run AI steps).")
                }
            }
        }
        item {
            Button(
                onClick = onCreateBackup,
                modifier = Modifier.fillMaxWidth().testTag("create_backup_button")
            ) {
                Icon(Icons.Rounded.Backup, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text("Create Verified Local Backup")
            }
        }
        item {
            SectionHeader(
                "Local Backups (${backups.size})",
                "Workspace '$workspaceName' • secrets excluded • SHA-256 checked"
            )
        }
        if (backups.isEmpty()) {
            item {
                EmptyStatePanel(
                    icon = Icons.Rounded.Backup,
                    title = "No local backups yet",
                    message = "Create a redacted JSON snapshot of your workflows, agents, and connectors with SHA-256 integrity checking."
                )
            }
        } else {
            items(backups, key = { it.fileName }) { bk ->
                AiflowCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(bk.fileName, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${dateFmt.format(Date(bk.createdAtMs))} • ${bk.sizeBytes / 1024 + 1} KB • sha256:${bk.sha256Prefix}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Text(
                                    "${bk.workflowCount} workflows • ${bk.agentCount} agents • ${bk.connectorCount} connectors",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            StatusPill(
                                if (bk.integrityOk) "VERIFIED" else "CORRUPT",
                                if (bk.integrityOk) ext.success else ext.danger,
                                showDot = false
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onRestoreBackup(bk.fileName) },
                                enabled = bk.integrityOk,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Rounded.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text("Restore")
                            }
                            IconButton(onClick = { onShareBackup(bk.fileName) }) {
                                Icon(Icons.Rounded.Share, contentDescription = "Share backup")
                            }
                            IconButton(onClick = { onDeleteBackup(bk.fileName) }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = "Delete backup", tint = ext.danger)
                            }
                        }
                    }
                }
            }
        }
        item {
            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Desktop & Future Cloud Migration Notes", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "• Never expose SQLite, Redis, or internal ports to the public internet; use Tailscale/WireGuard VPN for remote access.\n" +
                            "• Enable device encryption (Android File-Based Encryption / BitLocker / FileVault).\n" +
                            "• Cloud migration (SQLite → PostgreSQL) is manual only and never runs silently.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

@Composable
private fun GovernancePolicyTab(userEmail: String) {
    val ext = LocalAiflowColors.current
    val items = listOf(
        Triple("Phase 0–2 • Core & API Builder", "LIVE", "Universal API builder, OpenAPI importer, DNS-validated SSRF guard, and secret redaction active."),
        Triple("Phase 3 • Visual Engine & Gates", "LIVE", "Topological DAG editor, node reordering, missed-run policies, approval pauses, and step logs."),
        Triple("Phase 4 • Reports, Health & Backups", "LIVE", "Real IST daily reports, Compose bar chart, CSV/PDF export, live telemetry, SHA-256 backups."),
        Triple("Phase 5 • AI Studio & NL Builder", "LIVE", "Built-in Gemini AI Logic + BYOK OpenAI/Anthropic/Groq, NL→Workflow, AI Connector Builder."),
        Triple("Phase 4b • Gmail / Sheets / Telegram Live", "CONFIG", "Connect your own Google OAuth consent screen & @BotFather token to dispatch live actions."),
        Triple("Phase 6–10 • Desktop Server / Admin", "EXTERNAL", "Cross-user Super Admin, SQLite daemon, Playwright workers, and Expo iOS require a separate backend host.")
    )
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.VerifiedUser, contentDescription = null, tint = ext.success)
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Zero-Trust Privacy & Role Boundary", style = MaterialTheme.typography.titleMedium)
                    }
                    Text("Signed in as: $userEmail", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Effective Role: Workspace Owner (strict per-user isolation enforced server-side in Firestore rules).",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        "Admin access is never granted from typing an email or a hardcoded password in app code. Operational views never expose raw passwords, API keys, OAuth tokens, email bodies, or resumes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        item {
            SectionHeader("v3 Architecture Readiness", "Verified status — no simulated backend claims")
        }
        items(items) { (title, badge, desc) ->
            val tint = when (badge) {
                "LIVE" -> ext.success
                "CONFIG" -> ext.warning
                else -> ext.info
            }
            AiflowCard(modifier = Modifier.fillMaxWidth()) {
                Row(modifier = Modifier.padding(12.dp), verticalAlignment = Alignment.Top) {
                    Icon(
                        if (badge == "LIVE") Icons.Rounded.CheckCircle else Icons.Rounded.Shield,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp).padding(top = 2.dp)
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                            StatusPill(badge, tint, showDot = false)
                        }
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        item { Spacer(modifier = Modifier.height(16.dp)) }
    }
}

@Composable
private fun SmallKpi(label: String, value: String, hint: String, tint: Color, modifier: Modifier) {
    AiflowCard(modifier = modifier) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(modifier = Modifier.height(4.dp))
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onSurface)
            Text(hint, style = MaterialTheme.typography.labelSmall, color = tint)
        }
    }
}

@Composable
private fun DataMapRow(label: String, detail: String) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
            .padding(10.dp)
    ) {
        Column {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
