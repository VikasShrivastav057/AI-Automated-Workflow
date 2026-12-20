package com.example.data

import android.content.Context
import com.example.core.SecretRedactor
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class LocalBackupMeta(
    val fileName: String,
    val filePath: String,
    val sizeBytes: Long,
    val createdAtMs: Long,
    val workflowCount: Int,
    val agentCount: Int,
    val connectorCount: Int,
    val sha256Prefix: String,
    val integrityOk: Boolean
)

data class ParsedBackupPayload(
    val workflows: List<WorkflowDoc>,
    val agents: List<AiAgentDoc>,
    val connectors: List<ConnectorDoc>
)

/**
 * Local-first SHA-256 verified backup and restore manager.
 * Stores redacted JSON snapshots strictly under app-private filesDir/aiflow_backups/.
 * Raw API keys and OAuth tokens are NEVER included in backups.
 */
class LocalBackupManager(private val context: Context) {
    private val dir: File get() = File(context.filesDir, "aiflow_backups").apply { mkdirs() }

    fun createBackup(
        workspaceName: String,
        workflows: List<WorkflowDoc>,
        agents: List<AiAgentDoc>,
        connectors: List<ConnectorDoc>,
        credentialsMeta: List<CredentialMetaDoc>
    ): Result<LocalBackupMeta> = runCatching {
        val dataObj = JSONObject().apply {
            put("workspaceName", workspaceName)
            put("workflows", JSONArray().apply {
                workflows.forEach { wf ->
                    put(JSONObject().apply {
                        put("name", SecretRedactor.redact(wf.name))
                        put("description", SecretRedactor.redact(wf.description))
                        put("triggerType", wf.triggerType)
                        put("scheduleExpr", wf.scheduleExpr.orEmpty())
                        put("missedRunPolicy", wf.missedRunPolicy)
                        put("requiresApproval", wf.requiresApproval)
                        put("nodesJson", SecretRedactor.redact(wf.nodesJson))
                        put("edgesJson", wf.edgesJson)
                    })
                }
            })
            put("agents", JSONArray().apply {
                agents.forEach { ag ->
                    put(JSONObject().apply {
                        put("name", SecretRedactor.redact(ag.name))
                        put("description", SecretRedactor.redact(ag.description))
                        put("objective", SecretRedactor.redact(ag.objective))
                        put("systemInstructions", SecretRedactor.redact(ag.systemInstructions))
                        put("provider", ag.provider)
                        put("modelName", ag.modelName)
                        put("temperature", ag.temperature)
                        put("maxTokens", ag.maxTokens)
                        put("allowedTools", JSONArray(ag.allowedTools))
                        put("requiresApproval", ag.requiresApproval)
                        put("executionBudgetUsd", ag.executionBudgetUsd)
                    })
                }
            })
            put("connectors", JSONArray().apply {
                connectors.forEach { c ->
                    put(JSONObject().apply {
                        put("key", c.key)
                        put("name", SecretRedactor.redact(c.name))
                        put("category", c.category)
                        put("description", SecretRedactor.redact(c.description))
                        put("baseUrl", SecretRedactor.redact(c.baseUrl))
                        put("authType", c.authType)
                        put("actionsJson", SecretRedactor.redact(c.actionsJson))
                        put("source", c.source)
                    })
                }
            })
            // Metadata hints ONLY — zero raw secrets!
            put("credentialMetadataOnly", JSONArray().apply {
                credentialsMeta.forEach { cm ->
                    put(JSONObject().apply {
                        put("provider", cm.provider)
                        put("label", cm.label)
                        put("authType", cm.authType)
                        put("keyHint", cm.keyHint)
                        put("scopes", cm.scopes)
                    })
                }
            })
        }

        val dataString = dataObj.toString()
        val checksum = sha256Hex(dataString)
        val createdAt = System.currentTimeMillis()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date(createdAt))
        val file = File(dir, "aiflow_backup_$stamp.json")

        val envelope = JSONObject().apply {
            put("format", "aiflow-backup-v3")
            put("createdAtMs", createdAt)
            put("sha256", checksum)
            put("secretsIncluded", false)
            put("data", dataObj)
        }
        file.writeText(envelope.toString(2), Charsets.UTF_8)

        LocalBackupMeta(
            fileName = file.name,
            filePath = file.absolutePath,
            sizeBytes = file.length(),
            createdAtMs = createdAt,
            workflowCount = workflows.size,
            agentCount = agents.size,
            connectorCount = connectors.size,
            sha256Prefix = checksum.take(12),
            integrityOk = true
        )
    }

    fun listBackups(): List<LocalBackupMeta> {
        return dir.listFiles()
            ?.filter { it.isFile && it.extension == "json" }
            ?.sortedByDescending { it.lastModified() }
            ?.mapNotNull { file ->
                try {
                    val env = JSONObject(file.readText(Charsets.UTF_8))
                    val dataObj = env.optJSONObject("data") ?: return@mapNotNull null
                    val expected = env.optString("sha256", "")
                    val actual = sha256Hex(dataObj.toString())
                    LocalBackupMeta(
                        fileName = file.name,
                        filePath = file.absolutePath,
                        sizeBytes = file.length(),
                        createdAtMs = env.optLong("createdAtMs", file.lastModified()),
                        workflowCount = dataObj.optJSONArray("workflows")?.length() ?: 0,
                        agentCount = dataObj.optJSONArray("agents")?.length() ?: 0,
                        connectorCount = dataObj.optJSONArray("connectors")?.length() ?: 0,
                        sha256Prefix = expected.take(12),
                        integrityOk = expected.isNotBlank() && expected.equals(actual, ignoreCase = true)
                    )
                } catch (_: Exception) {
                    null
                }
            }.orEmpty()
    }

    fun loadVerifiedBackup(fileName: String): Result<ParsedBackupPayload> = runCatching {
        val safeName = File(fileName).name
        val file = File(dir, safeName)
        require(file.exists() && file.canonicalPath.startsWith(dir.canonicalPath)) {
            "Backup file not found."
        }
        val env = JSONObject(file.readText(Charsets.UTF_8))
        val dataObj = env.optJSONObject("data") ?: error("Backup missing data section.")
        val expected = env.optString("sha256", "")
        val actual = sha256Hex(dataObj.toString())
        require(expected.isNotBlank() && expected.equals(actual, ignoreCase = true)) {
            "Integrity check failed (SHA-256 mismatch). Refusing to restore."
        }

        val workflows = buildList {
            val arr = dataObj.optJSONArray("workflows") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    WorkflowDoc(
                        name = o.optString("name", "Restored Workflow"),
                        description = o.optString("description", ""),
                        triggerType = o.optString("triggerType", "MANUAL"),
                        scheduleExpr = o.optString("scheduleExpr").ifBlank { null },
                        missedRunPolicy = o.optString("missedRunPolicy", "SKIP"),
                        requiresApproval = o.optBoolean("requiresApproval", true),
                        nodesJson = o.optString("nodesJson", "[]"),
                        edgesJson = o.optString("edgesJson", "[]")
                    )
                )
            }
        }
        val agents = buildList {
            val arr = dataObj.optJSONArray("agents") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val toolsArr = o.optJSONArray("allowedTools") ?: JSONArray()
                val tools = (0 until toolsArr.length()).mapNotNull { toolsArr.optString(it).takeIf(String::isNotBlank) }
                add(
                    AiAgentDoc(
                        name = o.optString("name", "Restored Agent"),
                        description = o.optString("description", ""),
                        objective = o.optString("objective", ""),
                        systemInstructions = o.optString("systemInstructions", ""),
                        provider = o.optString("provider", "GEMINI"),
                        modelName = o.optString("modelName", "gemini-4-hydrogen"),
                        temperature = o.optDouble("temperature", 0.3),
                        maxTokens = o.optLong("maxTokens", 2048L),
                        allowedTools = tools,
                        requiresApproval = o.optBoolean("requiresApproval", true),
                        executionBudgetUsd = o.optDouble("executionBudgetUsd", 1.0)
                    )
                )
            }
        }
        val connectors = buildList {
            val arr = dataObj.optJSONArray("connectors") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                add(
                    ConnectorDoc(
                        key = o.optString("key", "custom_$i"),
                        name = o.optString("name", "Restored Connector"),
                        category = o.optString("category", "API"),
                        description = o.optString("description", ""),
                        baseUrl = o.optString("baseUrl", ""),
                        authType = o.optString("authType", "NONE"),
                        actionsJson = o.optString("actionsJson", "[]"),
                        source = o.optString("source", "CUSTOM"),
                        status = "AVAILABLE"
                    )
                )
            }
        }
        ParsedBackupPayload(workflows, agents, connectors)
    }

    fun deleteBackup(fileName: String): Boolean {
        val safeName = File(fileName).name
        val file = File(dir, safeName)
        return file.exists() && file.canonicalPath.startsWith(dir.canonicalPath) && file.delete()
    }

    fun getFile(fileName: String): File? {
        val safeName = File(fileName).name
        val file = File(dir, safeName)
        return file.takeIf { it.exists() && it.canonicalPath.startsWith(dir.canonicalPath) }
    }

    fun sha256Hex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }
}
