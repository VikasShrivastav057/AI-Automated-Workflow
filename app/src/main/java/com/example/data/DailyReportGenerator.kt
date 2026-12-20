package com.example.data

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import androidx.core.content.FileProvider
import com.example.core.SecretRedactor
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

enum class ReportRange(val label: String) {
    TODAY("Today"),
    YESTERDAY("Yesterday"),
    LAST_7_DAYS("7 Days"),
    LAST_30_DAYS("30 Days"),
    ALL_TIME("All Time")
}

enum class ReportTimezone(val label: String, val tzId: String) {
    IST("Asia/Kolkata (IST)", "Asia/Kolkata"),
    UTC("UTC", "UTC"),
    LOCAL("Device Local", TimeZone.getDefault().id)
}

data class DailyBucket(
    val dateKey: String,
    val shortLabel: String,
    val successCount: Int,
    val failedCount: Int,
    val otherCount: Int
)

data class WorkflowStatRow(
    val workflowName: String,
    val totalRuns: Int,
    val successRuns: Int,
    val failedRuns: Int
)

data class ReportActivityRow(
    val timestampLabel: String,
    val workflowName: String,
    val mode: String,
    val status: String,
    val durationMs: Long,
    val succeededSteps: Int,
    val failedSteps: Int,
    val triggerSummary: String
)

data class DailyReportSummary(
    val range: ReportRange,
    val timezone: ReportTimezone,
    val totalRuns: Int,
    val completedRuns: Int, // strictly status == "SUCCESS"
    val failedRuns: Int,
    val cancelledRuns: Int,
    val awaitingApprovalRuns: Int,
    val runningRuns: Int,
    val uniqueWorkflowsExecuted: Int,
    val totalStepsExecuted: Int,
    val aiStepsCount: Int,
    val apiStepsCount: Int,
    val actionStepsCount: Int,
    val avgDurationMs: Long,
    val estimatedMinutesSaved: Double, // clearly labeled as an estimate
    val pendingApprovalsNow: Int,
    val dailyBuckets: List<DailyBucket>,
    val mostUsedWorkflows: List<WorkflowStatRow>,
    val highestFailureWorkflows: List<WorkflowStatRow>,
    val activityRows: List<ReportActivityRow>
)

/**
 * Generates Daily Automation Reports strictly from real ExecutionDoc records.
 * A run counts as completed ONLY when status == "SUCCESS".
 * Neutralizes CSV formula injection and writes real PDF documents via PdfDocument.
 */
object DailyReportGenerator {

    fun generate(
        executions: List<ExecutionDoc>,
        approvals: List<ApprovalDoc>,
        range: ReportRange,
        timezone: ReportTimezone,
        nowMs: Long = System.currentTimeMillis()
    ): DailyReportSummary {
        val tz = TimeZone.getTimeZone(timezone.tzId)
        val (startMs, endMs) = computeWindow(range, tz, nowMs)

        val filtered = executions.filter { exec ->
            val ts = exec.createdAt?.toDate()?.time ?: return@filter (range == ReportRange.ALL_TIME)
            ts in startMs..endMs
        }.sortedByDescending { it.createdAt?.toDate()?.time ?: 0L }

        val completed = filtered.count { it.status == "SUCCESS" }
        val failed = filtered.count { it.status == "FAILED" }
        val cancelled = filtered.count { it.status == "CANCELLED" }
        val awaiting = filtered.count { it.status == "AWAITING_APPROVAL" }
        val running = filtered.count { it.status == "RUNNING" }

        val allStepLogs = filtered.flatMap { it.parsedLogs() }
        val aiSteps = allStepLogs.count {
            it.typeName == NodeType.AI_PROMPT.name || it.typeName == NodeType.AI_AGENT.name
        }
        val apiSteps = allStepLogs.count {
            it.typeName == NodeType.HTTP_REQUEST.name || it.typeName == NodeType.CUSTOM_CONNECTOR.name
        }
        val actionSteps = allStepLogs.count {
            it.typeName == NodeType.GMAIL_SEND.name ||
                it.typeName == NodeType.SHEETS_APPEND.name ||
                it.typeName == NodeType.TELEGRAM_NOTIFY.name
        }

        val avgDuration = if (filtered.isEmpty()) 0L else filtered.map { it.totalDurationMs }.average().toLong()
        // Transparent heuristic estimate: 3 min saved per completed run + 0.5 min per AI/API step
        val estimatedSaved = (completed * 3.0) + ((aiSteps + apiSteps) * 0.5)

        val keyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = tz }
        val labelFmt = SimpleDateFormat("d MMM", Locale.US).apply { timeZone = tz }
        val rowFmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply { timeZone = tz }

        val bucketsMap = linkedMapOf<String, MutableList<ExecutionDoc>>()
        if (range == ReportRange.LAST_7_DAYS || range == ReportRange.TODAY || range == ReportRange.YESTERDAY) {
            val days = if (range == ReportRange.LAST_7_DAYS) 7 else 1
            val cal = Calendar.getInstance(tz).apply {
                timeInMillis = if (range == ReportRange.YESTERDAY) startMs else nowMs
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val seedDays = mutableListOf<Date>()
            for (i in (days - 1) downTo 0) {
                val c = cal.clone() as Calendar
                c.add(Calendar.DAY_OF_YEAR, -i)
                seedDays.add(c.time)
            }
            seedDays.forEach { d -> bucketsMap[keyFmt.format(d)] = mutableListOf() }
        }

        filtered.forEach { ex ->
            val d = ex.createdAt?.toDate() ?: Date(nowMs)
            val k = keyFmt.format(d)
            bucketsMap.getOrPut(k) { mutableListOf() }.add(ex)
        }

        val buckets = bucketsMap.entries.sortedBy { it.key }.takeLast(14).map { (key, list) ->
            val parsedDate = try {
                keyFmt.parse(key) ?: Date(nowMs)
            } catch (_: Exception) {
                Date(nowMs)
            }
            DailyBucket(
                dateKey = key,
                shortLabel = labelFmt.format(parsedDate),
                successCount = list.count { it.status == "SUCCESS" },
                failedCount = list.count { it.status == "FAILED" },
                otherCount = list.count { it.status != "SUCCESS" && it.status != "FAILED" }
            )
        }

        val byWorkflow = filtered.groupBy { it.workflowName.ifBlank { "Unnamed Workflow" } }.map { (name, list) ->
            WorkflowStatRow(
                workflowName = name,
                totalRuns = list.size,
                successRuns = list.count { it.status == "SUCCESS" },
                failedRuns = list.count { it.status == "FAILED" }
            )
        }

        val activity = filtered.map { ex ->
            val logs = ex.parsedLogs()
            ReportActivityRow(
                timestampLabel = ex.createdAt?.toDate()?.let { rowFmt.format(it) } ?: "Pending sync",
                workflowName = ex.workflowName,
                mode = ex.mode,
                status = ex.status,
                durationMs = ex.totalDurationMs,
                succeededSteps = logs.count { it.status == "SUCCESS" },
                failedSteps = logs.count { it.status == "FAILED" },
                triggerSummary = SecretRedactor.redact(ex.triggerSummary)
            )
        }

        return DailyReportSummary(
            range = range,
            timezone = timezone,
            totalRuns = filtered.size,
            completedRuns = completed,
            failedRuns = failed,
            cancelledRuns = cancelled,
            awaitingApprovalRuns = awaiting,
            runningRuns = running,
            uniqueWorkflowsExecuted = filtered.map { it.workflowId }.distinct().size,
            totalStepsExecuted = allStepLogs.size,
            aiStepsCount = aiSteps,
            apiStepsCount = apiSteps,
            actionStepsCount = actionSteps,
            avgDurationMs = avgDuration,
            estimatedMinutesSaved = estimatedSaved,
            pendingApprovalsNow = approvals.count { it.status == "PENDING" },
            dailyBuckets = buckets,
            mostUsedWorkflows = byWorkflow.sortedByDescending { it.totalRuns }.take(5),
            highestFailureWorkflows = byWorkflow.filter { it.failedRuns > 0 }.sortedByDescending { it.failedRuns }.take(5),
            activityRows = activity
        )
    }

    private fun computeWindow(range: ReportRange, tz: TimeZone, nowMs: Long): Pair<Long, Long> {
        if (range == ReportRange.ALL_TIME) return 0L to Long.MAX_VALUE
        val cal = Calendar.getInstance(tz).apply { timeInMillis = nowMs }
        val startOfToday = (cal.clone() as Calendar).apply {
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return when (range) {
            ReportRange.TODAY -> startOfToday.timeInMillis to nowMs
            ReportRange.YESTERDAY -> {
                val yStart = (startOfToday.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -1) }
                yStart.timeInMillis to (startOfToday.timeInMillis - 1L)
            }
            ReportRange.LAST_7_DAYS -> {
                val start = (startOfToday.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -6) }
                start.timeInMillis to nowMs
            }
            ReportRange.LAST_30_DAYS -> {
                val start = (startOfToday.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, -29) }
                start.timeInMillis to nowMs
            }
            ReportRange.ALL_TIME -> 0L to Long.MAX_VALUE
        }
    }

    /** Neutralize spreadsheet formula injection and escape RFC 4180 CSV cells. */
    fun csvCell(raw: String): String {
        val redacted = SecretRedactor.redact(raw).replace("\r", " ").replace("\n", " ")
        val neutralized = if (redacted.isNotEmpty() && redacted[0] in charArrayOf('=', '+', '-', '@', '\t')) {
            "'$redacted"
        } else {
            redacted
        }
        return "\"${neutralized.replace("\"", "\"\"")}\""
    }

    fun buildCsvContent(report: DailyReportSummary): String = buildString {
        appendLine("AIFlow Daily Automation Report")
        appendLine("Range,${csvCell(report.range.label)},Timezone,${csvCell(report.timezone.tzId)}")
        appendLine("Total Runs,${report.totalRuns},Completed (SUCCESS only),${report.completedRuns},Failed,${report.failedRuns},Cancelled,${report.cancelledRuns},Awaiting Approval,${report.awaitingApprovalRuns}")
        appendLine("Unique Workflows,${report.uniqueWorkflowsExecuted},Total Steps,${report.totalStepsExecuted},AI Steps,${report.aiStepsCount},API Steps,${report.apiStepsCount},Estimated Minutes Saved (ESTIMATE),${"%.1f".format(Locale.US, report.estimatedMinutesSaved)}")
        appendLine()
        appendLine("Timestamp (${report.timezone.tzId}),Workflow,Mode,Status,Duration (ms),Steps Succeeded,Steps Failed,Trigger")
        report.activityRows.forEach { row ->
            appendLine(
                listOf(
                    csvCell(row.timestampLabel),
                    csvCell(row.workflowName),
                    csvCell(row.mode),
                    csvCell(row.status),
                    row.durationMs.toString(),
                    row.succeededSteps.toString(),
                    row.failedSteps.toString(),
                    csvCell(row.triggerSummary)
                ).joinToString(",")
            )
        }
    }

    fun exportCsvFile(context: Context, report: DailyReportSummary): Result<File> = runCatching {
        val dir = File(context.filesDir, "reports").apply { mkdirs() }
        val file = File(dir, "aiflow_report_${report.range.name.lowercase()}_${System.currentTimeMillis()}.csv")
        file.writeText(buildCsvContent(report), Charsets.UTF_8)
        file
    }

    fun exportPdfFile(context: Context, report: DailyReportSummary): Result<File> = runCatching {
        val dir = File(context.filesDir, "reports").apply { mkdirs() }
        val file = File(dir, "aiflow_report_${report.range.name.lowercase()}_${System.currentTimeMillis()}.pdf")

        val pageW = 595 // A4 width in points
        val pageH = 842 // A4 height in points
        val pdf = PdfDocument()
        var pageNum = 1
        var page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
        var canvas = page.canvas

        val titlePaint = Paint().apply {
            color = Color.parseColor("#0B101B")
            textSize = 20f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isAntiAlias = true
        }
        val subtitlePaint = Paint().apply {
            color = Color.parseColor("#475569")
            textSize = 10f
            isAntiAlias = true
        }
        val sectionPaint = Paint().apply {
            color = Color.parseColor("#3730A3")
            textSize = 12f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            isAntiAlias = true
        }
        val bodyPaint = Paint().apply {
            color = Color.parseColor("#1E293B")
            textSize = 9.5f
            isAntiAlias = true
        }
        val boxBg = Paint().apply {
            color = Color.parseColor("#F1F5F9")
            style = Paint.Style.FILL
        }
        val dividerPaint = Paint().apply {
            color = Color.parseColor("#CBD5E1")
            strokeWidth = 0.8f
        }

        var y = 48f
        canvas.drawText("AIFlow — Daily Automation Report", 36f, y, titlePaint)
        y += 18f
        val generatedStr = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).apply {
            timeZone = TimeZone.getTimeZone(report.timezone.tzId)
        }.format(Date())
        canvas.drawText(
            "Range: ${report.range.label}   |   Timezone: ${report.timezone.tzId}   |   Generated: $generatedStr",
            36f, y, subtitlePaint
        )
        y += 14f
        canvas.drawLine(36f, y, pageW - 36f, y, dividerPaint)
        y += 18f

        // Summary KPI Box
        canvas.drawRoundRect(36f, y, pageW - 36f, y + 66f, 8f, 8f, boxBg)
        canvas.drawText("Total Runs: ${report.totalRuns}", 50f, y + 22f, sectionPaint)
        canvas.drawText("Completed (SUCCESS): ${report.completedRuns}", 200f, y + 22f, sectionPaint)
        canvas.drawText("Failed: ${report.failedRuns}", 410f, y + 22f, sectionPaint)
        canvas.drawText("Cancelled: ${report.cancelledRuns}   |   Awaiting Approval: ${report.awaitingApprovalRuns}   |   Pending Now: ${report.pendingApprovalsNow}", 50f, y + 42f, bodyPaint)
        canvas.drawText(
            "Steps: ${report.totalStepsExecuted} (AI: ${report.aiStepsCount}, API: ${report.apiStepsCount})   |   Avg Duration: ${report.avgDurationMs}ms   |   Est. Time Saved: ${"%.1f".format(Locale.US, report.estimatedMinutesSaved)} min (ESTIMATE)",
            50f, y + 57f, bodyPaint
        )
        y += 88f

        canvas.drawText("Execution Activity Log (${report.activityRows.size} real records)", 36f, y, sectionPaint)
        y += 14f
        canvas.drawText("TIME (${report.timezone.tzId})", 36f, y, subtitlePaint)
        canvas.drawText("WORKFLOW", 140f, y, subtitlePaint)
        canvas.drawText("STATUS", 360f, y, subtitlePaint)
        canvas.drawText("STEPS", 455f, y, subtitlePaint)
        canvas.drawText("DURATION", 505f, y, subtitlePaint)
        y += 6f
        canvas.drawLine(36f, y, pageW - 36f, y, dividerPaint)
        y += 14f

        if (report.activityRows.isEmpty()) {
            canvas.drawText("No executions recorded in the selected window.", 36f, y, bodyPaint)
        } else {
            for (row in report.activityRows) {
                if (y > pageH - 54f) {
                    pdf.finishPage(page)
                    pageNum++
                    page = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNum).create())
                    canvas = page.canvas
                    y = 44f
                }
                canvas.drawText(row.timestampLabel.take(16), 36f, y, bodyPaint)
                canvas.drawText(SecretRedactor.redact(row.workflowName).take(34), 140f, y, bodyPaint)
                canvas.drawText(row.status.take(16), 360f, y, bodyPaint)
                canvas.drawText("${row.succeededSteps}ok/${row.failedSteps}err", 455f, y, bodyPaint)
                canvas.drawText("${row.durationMs}ms", 505f, y, bodyPaint)
                y += 15f
            }
        }

        canvas.drawText(
            "Privacy notice: Secrets, raw API keys, and credentials are strictly redacted from exported reports.",
            36f, pageH - 24f, subtitlePaint
        )
        pdf.finishPage(page)
        FileOutputStream(file).use { pdf.writeTo(it) }
        pdf.close()
        file
    }

    fun shareFile(context: Context, file: File, mimeType: String, title: String) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
