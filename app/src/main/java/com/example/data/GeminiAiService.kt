package com.example.data

import android.util.Log
import com.example.core.SecretRedactor
import com.google.firebase.Firebase
import com.google.firebase.ai.GenerativeModel
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.QuotaExceededException
import com.google.firebase.ai.type.RequestTimeoutException
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ServerException
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

private const val TAG = "GeminiAiService"
private const val PRIMARY_TIMEOUT_MS = 25_000L
private const val FALLBACK_TIMEOUT_MS = 35_000L

private val TRANSIENT_HTTP_REGEX = Regex("\\b(?:429|503|504)\\b")
private val NON_TRANSIENT_HTTP_REGEX = Regex("\\b(?:400|401|403)\\b")
private val TRANSIENT_PHRASES = listOf(
    "unavailable", "overloaded", "high demand", "resource exhausted",
    "resource_exhausted", "quota", "rate limit", "too many requests", "deadline exceeded"
)

class GeminiAiService {
    companion object {
        const val PRIMARY_MODEL = "gemini-4-hydrogen"
        const val FALLBACK_MODEL = "gemini-3.5-flash-lite"
    }

    private val primaryTextModel by lazy { createTextModel(PRIMARY_MODEL, ThinkingLevel.LOW) }
    private val fallbackTextModel by lazy { createTextModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL) }

    private val workflowSchema = Schema.obj(
        properties = mapOf(
            "name" to Schema.string(description = "Short descriptive workflow title"),
            "description" to Schema.string(description = "One-sentence purpose of the workflow"),
            "triggerType" to Schema.enumeration(
                values = listOf("MANUAL", "WEBHOOK", "SCHEDULE", "GMAIL", "SHEETS", "TELEGRAM"),
                description = "Primary workflow trigger type"
            ),
            "summary" to Schema.string(description = "Plain-language explanation of what will happen and approval checkpoints"),
            "missingCredentials" to Schema.array(
                items = Schema.string(),
                description = "List of credentials or OAuth connections the user should configure"
            ),
            "nodes" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "id" to Schema.string(description = "Short node ID like n1, n2, n3"),
                        "type" to Schema.enumeration(
                            values = NodeType.entries.map { it.name },
                            description = "NodeType enum name"
                        ),
                        "label" to Schema.string(description = "Concise human label"),
                        "promptOrNote" to Schema.string(description = "Instruction, URL, query, or message template"),
                        "sideEffect" to Schema.enumeration(
                            values = SideEffectLevel.entries.map { it.name }
                        )
                    )
                )
            )
        )
    )

    private val connectorSchema = Schema.obj(
        properties = mapOf(
            "key" to Schema.string(description = "snake_case connector identifier"),
            "name" to Schema.string(description = "Display name of the service"),
            "category" to Schema.enumeration(
                values = listOf("API", "AI", "COMMUNICATION", "PRODUCTIVITY", "CRM", "DATABASE", "WEB", "CAREER")
            ),
            "description" to Schema.string(description = "Short connector summary"),
            "baseUrl" to Schema.string(description = "Official HTTPS API base URL"),
            "authType" to Schema.enumeration(
                values = listOf("NONE", "API_KEY", "BEARER", "BASIC", "CUSTOM_HEADER", "OAUTH2")
            ),
            "actions" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "id" to Schema.string(),
                        "name" to Schema.string(),
                        "method" to Schema.enumeration(values = listOf("GET", "POST", "PUT", "PATCH", "DELETE")),
                        "path" to Schema.string(),
                        "description" to Schema.string(),
                        "sideEffect" to Schema.enumeration(values = SideEffectLevel.entries.map { it.name })
                    )
                )
            ),
            "missingInfo" to Schema.array(items = Schema.string())
        )
    )

    private val primaryWorkflowModel by lazy { createJsonModel(PRIMARY_MODEL, ThinkingLevel.LOW, workflowSchema) }
    private val fallbackWorkflowModel by lazy { createJsonModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, workflowSchema) }

    private val primaryConnectorModel by lazy { createJsonModel(PRIMARY_MODEL, ThinkingLevel.LOW, connectorSchema) }
    private val fallbackConnectorModel by lazy { createJsonModel(FALLBACK_MODEL, ThinkingLevel.MINIMAL, connectorSchema) }

    private fun createTextModel(name: String, level: ThinkingLevel): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = name,
            generationConfig = generationConfig {
                maxOutputTokens = 2048
                thinkingConfig = thinkingConfig { thinkingLevel = level }
            }
        )

    private fun createJsonModel(name: String, level: ThinkingLevel, schema: Schema): GenerativeModel =
        Firebase.ai.generativeModel(
            modelName = name,
            generationConfig = generationConfig {
                responseMimeType = "application/json"
                responseSchema = schema
                maxOutputTokens = 4096
                thinkingConfig = thinkingConfig { thinkingLevel = level }
            }
        )

    private fun isTransientFailure(e: Exception): Boolean {
        if (e is RequestTimeoutException || e is QuotaExceededException) return true
        if (e is ServerException) {
            val msg = e.message.orEmpty().lowercase()
            if ("app check" in msg || NON_TRANSIENT_HTTP_REGEX.containsMatchIn(msg)) return false
            return TRANSIENT_HTTP_REGEX.containsMatchIn(msg) || TRANSIENT_PHRASES.any { it in msg }
        }
        return false
    }

    private suspend fun streamWithFallback(
        primary: GenerativeModel,
        fallback: GenerativeModel,
        prompt: String,
        onChunk: (String) -> Unit = {}
    ): String {
        val run: suspend (GenerativeModel) -> String = { model ->
            val buf = StringBuilder()
            model.generateContentStream(prompt).collect { chunk ->
                val delta = chunk.text
                if (!delta.isNullOrEmpty()) {
                    buf.append(delta)
                    onChunk(buf.toString())
                }
            }
            buf.toString()
        }
        try {
            return withTimeout(PRIMARY_TIMEOUT_MS) { run(primary) }
        } catch (e: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            Log.w(TAG, "Primary model timed out; failing over to $FALLBACK_MODEL", e)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!isTransientFailure(e)) throw e
            Log.w(TAG, "Primary model transient error; failing over to $FALLBACK_MODEL", e)
        }
        return withTimeout(FALLBACK_TIMEOUT_MS) { run(fallback) }
    }

    suspend fun runTextPrompt(prompt: String, onStream: (String) -> Unit = {}): Result<String> = try {
        val safePrompt = SecretRedactor.redact(prompt).take(14_000)
        val output = streamWithFallback(primaryTextModel, fallbackTextModel, safePrompt, onStream)
        if (output.isBlank()) Result.failure(IllegalStateException("Gemini returned an empty response."))
        else Result.success(output)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "Gemini text inference failed", e)
        Result.failure(e)
    }

    suspend fun generateWorkflowFromPrompt(userRequest: String): Result<GeneratedWorkflowResult> = try {
        val wrapped = SecretRedactor.wrapUntrusted("user_workflow_request", userRequest)
        val instruction = """
            You are AIFlow's workflow architect. Design a safe, clean, executable automation graph (3 to 6 nodes)
            for the user's request below. Include an APPROVAL_GATE node before any external message, email send,
            or destructive action. Use {{n1.body}}, {{n2.output}} style variable references.
            $wrapped
        """.trimIndent()
        val rawJson = streamWithFallback(primaryWorkflowModel, fallbackWorkflowModel, instruction)
        val json = JSONObject(rawJson)
        val nodesArr = json.getJSONArray("nodes")
        val nodes = buildList {
            for (i in 0 until nodesArr.length()) {
                val obj = nodesArr.getJSONObject(i)
                val type = NodeType.safeParse(obj.optString("type", "AI_PROMPT"))
                val se = SideEffectLevel.entries.firstOrNull {
                    it.name.equals(obj.optString("sideEffect"), ignoreCase = true)
                } ?: type.sideEffect
                val note = obj.optString("promptOrNote", "")
                val cfg = when (type) {
                    NodeType.HTTP_REQUEST -> mapOf("method" to "GET", "url" to note.ifBlank { "https://jsonplaceholder.typicode.com/posts/1" })
                    NodeType.AI_PROMPT -> mapOf("prompt" to note.ifBlank { "Analyze and summarize: {{n1.body}}" })
                    NodeType.APPROVAL_GATE -> mapOf("message" to note.ifBlank { "Review output before continuing." })
                    NodeType.TELEGRAM_NOTIFY -> mapOf("text" to note.ifBlank { "{{n2.output}}" })
                    NodeType.GMAIL_SEND -> mapOf("subject" to "AIFlow Draft", "body" to note.ifBlank { "{{n2.output}}" })
                    NodeType.SHEETS_APPEND -> mapOf("range" to "Sheet1!A:E", "row" to note.ifBlank { "{{n2.output}}" })
                    else -> mapOf("samplePayload" to note)
                }
                add(
                    WorkflowNode(
                        id = obj.optString("id", "n${i + 1}").ifBlank { "n${i + 1}" },
                        type = type,
                        label = obj.optString("label", type.title).take(60),
                        config = cfg,
                        sideEffect = se
                    )
                )
            }
        }
        val edges = nodes.zipWithNext().mapIndexed { idx, (a, b) ->
            WorkflowEdge(id = "e${idx + 1}", fromNodeId = a.id, toNodeId = b.id)
        }
        val missingArr = json.optJSONArray("missingCredentials")
        val missing = if (missingArr != null) {
            (0 until missingArr.length()).map { missingArr.optString(it) }.filter { it.isNotBlank() }
        } else emptyList()

        Result.success(
            GeneratedWorkflowResult(
                name = json.optString("name", "AI Workflow").take(95),
                description = json.optString("description", "").take(480),
                triggerType = json.optString("triggerType", "MANUAL"),
                summary = json.optString("summary", ""),
                missingCredentials = missing,
                nodes = nodes,
                edges = edges
            )
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "NL workflow generation failed", e)
        Result.failure(e)
    }

    suspend fun buildConnectorFromDocs(docsText: String): Result<GeneratedConnectorResult> = try {
        val wrapped = SecretRedactor.wrapUntrusted("api_documentation", docsText)
        val instruction = """
            You are AIFlow's AI Connector Builder. Read the API docs / description below and produce a declarative
            connector definition with accurate HTTPS baseUrl, authType, actions (with sideEffect levels), and any missingInfo.
            Never invent private/local URLs.
            $wrapped
        """.trimIndent()
        val rawJson = streamWithFallback(primaryConnectorModel, fallbackConnectorModel, instruction)
        val json = JSONObject(rawJson)
        val actionsArr = json.optJSONArray("actions")
        val actions = if (actionsArr != null) {
            (0 until actionsArr.length()).map { i ->
                val obj = actionsArr.getJSONObject(i)
                val se = SideEffectLevel.entries.firstOrNull {
                    it.name.equals(obj.optString("sideEffect"), ignoreCase = true)
                } ?: SideEffectLevel.READ
                ConnectorActionDef(
                    id = obj.optString("id", "act_${i + 1}"),
                    name = obj.optString("name", "Action ${i + 1}"),
                    method = obj.optString("method", "GET"),
                    path = obj.optString("path", "/"),
                    description = obj.optString("description", ""),
                    sideEffect = se
                )
            }
        } else emptyList()
        val missingArr = json.optJSONArray("missingInfo")
        val missing = if (missingArr != null) {
            (0 until missingArr.length()).map { missingArr.optString(it) }.filter { it.isNotBlank() }
        } else emptyList()

        Result.success(
            GeneratedConnectorResult(
                key = json.optString("key", "ai_custom_api").lowercase().replace(Regex("[^a-z0-9_]+"), "_"),
                name = json.optString("name", "Custom Connector").take(95),
                category = json.optString("category", "API"),
                description = json.optString("description", "").take(480),
                baseUrl = json.optString("baseUrl", "https://api.example.com"),
                authType = json.optString("authType", "BEARER"),
                actions = actions,
                missingInfo = missing
            )
        )
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "AI connector build failed", e)
        Result.failure(e)
    }
}
