package com.example.data

import android.util.Base64
import com.example.core.CredentialVault
import com.example.core.SecretRedactor
import com.example.core.SsrfCheckResult
import com.example.core.SsrfGuard
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class UniversalApiClient(private val vault: CredentialVault) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    /** Re-validates every redirect target against SsrfGuard and strips sensitive headers on cross-origin redirects. */
    private val ssrfRedirectInterceptor = Interceptor { chain ->
        var request = chain.request()
        var response = chain.proceed(request)
        var redirects = 0
        while (response.isRedirect && redirects < 4) {
            val location = response.header("Location") ?: break
            val resolved = request.url.resolve(location) ?: break
            val check = SsrfGuard.validateWithDns(resolved.toString())
            if (check is SsrfCheckResult.Blocked) {
                response.close()
                throw IOException("Redirect blocked by SSRF guard: ${check.reason}")
            }
            val crossOrigin = !resolved.host.equals(request.url.host, ignoreCase = true) ||
                !resolved.scheme.equals(request.url.scheme, ignoreCase = true) ||
                resolved.port != request.url.port
            response.close()
            val nextBuilder = request.newBuilder().url(resolved)
            if (crossOrigin) {
                nextBuilder.removeHeader("Authorization")
                nextBuilder.removeHeader("Proxy-Authorization")
                nextBuilder.removeHeader("x-api-key")
                nextBuilder.removeHeader("Cookie")
            }
            request = nextBuilder.build()
            response = chain.proceed(request)
            redirects++
        }
        response
    }

    private fun buildClient(timeoutSec: Int): OkHttpClient {
        val clamped = timeoutSec.coerceIn(5, 60).toLong()
        return OkHttpClient.Builder()
            .connectTimeout(clamped, TimeUnit.SECONDS)
            .readTimeout(clamped, TimeUnit.SECONDS)
            .writeTimeout(clamped, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .addInterceptor(ssrfRedirectInterceptor)
            .build()
    }

    suspend fun execute(draft: HttpRequestDraft): HttpTestResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        val ssrfCheck = SsrfGuard.validateWithDns(draft.url)
        if (ssrfCheck is SsrfCheckResult.Blocked) {
            return@withContext HttpTestResult(
                statusCode = 0,
                durationMs = System.currentTimeMillis() - start,
                headersSummary = "",
                bodyRedacted = "",
                extractedValue = "",
                isSuccess = false,
                errorMessage = ssrfCheck.reason
            )
        }

        val parsedUrl = (ssrfCheck as SsrfCheckResult.Allowed).normalizedUrl.toHttpUrlOrNull()
            ?: return@withContext HttpTestResult(
                0, System.currentTimeMillis() - start, "", "", "", false, "Malformed URL."
            )

        val urlBuilder = parsedUrl.newBuilder()
        parseKeyValueLines(draft.queryParamsText).forEach { (k, v) ->
            urlBuilder.addQueryParameter(k, v)
        }

        val requestBuilder = Request.Builder().url(urlBuilder.build())
        val safeHeaderNameRegex = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")
        parseKeyValueLines(draft.headersText, ":").forEach { (k, v) ->
            val cleanName = k.trim()
            val cleanVal = v.replace("\r", "").replace("\n", "")
            if (!cleanName.equals("host", ignoreCase = true) && safeHeaderNameRegex.matches(cleanName)) {
                requestBuilder.header(cleanName, cleanVal)
            }
        }

        val knownSecrets = vault.allStoredSecrets()
        if (draft.authType != "NONE" && draft.credentialId.isNotBlank()) {
            val secret = vault.readSecret(draft.credentialId)
            if (secret.isNullOrBlank()) {
                return@withContext HttpTestResult(
                    0, System.currentTimeMillis() - start, "", "", "", false,
                    "Selected credential secret not found in on-device vault."
                )
            }
            val cleanSecret = secret.replace("\r", "").replace("\n", "")
            when (draft.authType) {
                "BEARER" -> requestBuilder.header("Authorization", "Bearer $cleanSecret")
                "API_KEY" -> requestBuilder.header("x-api-key", cleanSecret)
                "BASIC" -> {
                    val encoded = Base64.encodeToString(cleanSecret.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                    requestBuilder.header("Authorization", "Basic $encoded")
                }
                "CUSTOM_HEADER" -> {
                    val headerName = draft.customHeaderName.trim().ifEmpty { "X-API-Key" }
                    if (safeHeaderNameRegex.matches(headerName) && !headerName.equals("host", ignoreCase = true)) {
                        requestBuilder.header(headerName, cleanSecret)
                    } else {
                        return@withContext HttpTestResult(
                            0, System.currentTimeMillis() - start, "", "", "", false,
                            "Invalid custom header name."
                        )
                    }
                }
            }
        }

        val method = draft.method.uppercase()
        val body = if (method in setOf("POST", "PUT", "PATCH")) {
            draft.bodyJson.ifBlank { "{}" }.toRequestBody(jsonMedia)
        } else null
        requestBuilder.method(method, body)

        val client = buildClient(draft.timeoutSec)
        val retries = draft.retryCount.coerceIn(0, 3)
        var lastError = ""
        for (attempt in 0..retries) {
            try {
                client.newCall(requestBuilder.build()).execute().use { resp ->
                    val rawBody = resp.body?.string().orEmpty()
                    val safeBody = SecretRedactor.redact(rawBody.take(16_000), knownSecrets)
                    val extracted = if (draft.jsonPathExpr.isNotBlank()) {
                        extractJsonPath(safeBody, draft.jsonPathExpr)
                    } else ""
                    val headersSummary = resp.headers.names().take(8).joinToString("\n") { h ->
                        val v = if (h.equals("set-cookie", true) || h.equals("authorization", true)) "[REDACTED]" else resp.header(h).orEmpty()
                        "$h: $v"
                    }
                    if (!resp.isSuccessful && resp.code in setOf(429, 502, 503, 504) && attempt < retries) {
                        delay(400L * (attempt + 1))
                    } else {
                        return@withContext HttpTestResult(
                            statusCode = resp.code,
                            durationMs = System.currentTimeMillis() - start,
                            headersSummary = headersSummary,
                            bodyRedacted = safeBody,
                            extractedValue = extracted,
                            isSuccess = resp.isSuccessful,
                            errorMessage = if (resp.isSuccessful) "" else "HTTP ${resp.code} ${resp.message}"
                        )
                    }
                }
            } catch (e: IOException) {
                lastError = SecretRedactor.redact(e.message ?: "Network error", knownSecrets)
                if (attempt < retries) {
                    delay(400L * (attempt + 1))
                }
            } catch (e: Exception) {
                lastError = SecretRedactor.redact(e.message ?: "Request failed", knownSecrets)
                break
            }
        }

        HttpTestResult(
            statusCode = 0,
            durationMs = System.currentTimeMillis() - start,
            headersSummary = "",
            bodyRedacted = "",
            extractedValue = "",
            isSuccess = false,
            errorMessage = lastError.ifEmpty { "Request failed after retries." }
        )
    }

    /** Calls an OpenAI-compatible BYOK endpoint (OpenAI or Groq) with the user's encrypted key. */
    suspend fun callOpenAiCompatible(
        baseUrl: String,
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        temperature: Double,
        maxTokens: Int
    ): Result<String> = withContext(Dispatchers.IO) {
        val target = "${baseUrl.trimEnd('/')}/chat/completions"
        val check = SsrfGuard.validateWithDns(target)
        if (check is SsrfCheckResult.Blocked) {
            return@withContext Result.failure(IllegalArgumentException(check.reason))
        }
        val payload = JSONObject().apply {
            put("model", model)
            put("temperature", temperature.coerceIn(0.0, 2.0))
            put("max_tokens", maxTokens.coerceIn(64, 4096))
            put("messages", JSONArray().apply {
                if (systemPrompt.isNotBlank()) {
                    put(JSONObject().put("role", "system").put("content", systemPrompt))
                }
                put(JSONObject().put("role", "user").put("content", userPrompt))
            })
        }
        val cleanKey = apiKey.replace("\r", "").replace("\n", "")
        val request = Request.Builder()
            .url(target)
            .header("Authorization", "Bearer $cleanKey")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        try {
            buildClient(30).newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Provider HTTP ${resp.code}: ${SecretRedactor.redact(raw.take(240), listOf(apiKey))}")
                    )
                }
                val json = JSONObject(raw)
                val text = json.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
                if (text.isBlank()) Result.failure(IOException("Provider returned empty message."))
                else Result.success(text)
            }
        } catch (e: Exception) {
            Result.failure(IOException(SecretRedactor.redact(e.message ?: "Provider call failed", listOf(apiKey))))
        }
    }

    /** Calls Anthropic Messages API directly with user's encrypted BYOK key. */
    suspend fun callAnthropic(
        apiKey: String,
        model: String,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int
    ): Result<String> = withContext(Dispatchers.IO) {
        val target = "https://api.anthropic.com/v1/messages"
        val payload = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens.coerceIn(64, 4096))
            if (systemPrompt.isNotBlank()) put("system", systemPrompt)
            put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", userPrompt)))
        }
        val cleanKey = apiKey.replace("\r", "").replace("\n", "")
        val request = Request.Builder()
            .url(target)
            .header("x-api-key", cleanKey)
            .header("anthropic-version", "2023-06-01")
            .post(payload.toString().toRequestBody(jsonMedia))
            .build()
        try {
            buildClient(30).newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext Result.failure(
                        IOException("Anthropic HTTP ${resp.code}: ${SecretRedactor.redact(raw.take(240), listOf(apiKey))}")
                    )
                }
                val json = JSONObject(raw)
                val text = json.optJSONArray("content")
                    ?.optJSONObject(0)
                    ?.optString("text")
                    .orEmpty()
                if (text.isBlank()) Result.failure(IOException("Anthropic returned empty content."))
                else Result.success(text)
            }
        } catch (e: Exception) {
            Result.failure(IOException(SecretRedactor.redact(e.message ?: "Anthropic call failed", listOf(apiKey))))
        }
    }

    /** Parses an OpenAPI 3.x JSON document into a declarative connector definition. */
    fun importOpenApiSpec(specJson: String): Result<GeneratedConnectorResult> =
        parseOpenApiSpec(specJson)

    private fun parseKeyValueLines(raw: String, sep: String = "="): List<Pair<String, String>> {
        if (raw.isBlank()) return emptyList()
        return raw.lineSequence()
            .map { it.trim() }
            .filter { it.contains(sep) }
            .map { line ->
                val idx = line.indexOf(sep)
                line.substring(0, idx).trim() to line.substring(idx + 1).trim()
            }
            .filter { it.first.isNotEmpty() }
            .toList()
    }

    /** Lightweight JSONPath extractor supporting $.a.b[0].c syntax. */
    fun extractJsonPath(jsonText: String, path: String): String =
        evaluateJsonPath(jsonText, path)

    companion object {
        /** Pure OpenAPI 3.x JSON parser with SSRF validation on servers[0].url. */
        fun parseOpenApiSpec(specJson: String): Result<GeneratedConnectorResult> = runCatching {
            val root = JSONObject(specJson)
            val info = root.optJSONObject("info") ?: JSONObject()
            val title = info.optString("title", "Imported OpenAPI").take(90)
            val desc = info.optString("description", "Imported from OpenAPI specification.").take(480)
            val baseUrl = root.optJSONArray("servers")?.optJSONObject(0)?.optString("url")
                ?.ifBlank { "https://api.example.com" } ?: "https://api.example.com"
            val baseCheck = SsrfGuard.validateUrlSyntax(baseUrl)
            if (baseCheck is SsrfCheckResult.Blocked) {
                throw IllegalArgumentException("Blocked OpenAPI server URL: ${baseCheck.reason}")
            }

            val actions = mutableListOf<ConnectorActionDef>()
            val paths = root.optJSONObject("paths") ?: throw IllegalArgumentException("Missing 'paths' object in OpenAPI spec.")
            val pathKeys = paths.keys()
            var idx = 0
            while (pathKeys.hasNext() && actions.size < 25) {
                val path = pathKeys.next()
                val methodsObj = paths.optJSONObject(path) ?: continue
                for (method in listOf("get", "post", "put", "patch", "delete")) {
                    val op = methodsObj.optJSONObject(method) ?: continue
                    idx++
                    val summary = op.optString("summary", "${method.uppercase()} $path").take(80)
                    val opId = op.optString("operationId", "${method}_$idx").take(40)
                    val sideEffect = when (method) {
                        "delete" -> SideEffectLevel.DESTRUCTIVE
                        "post", "put", "patch" -> SideEffectLevel.WRITE
                        else -> SideEffectLevel.READ
                    }
                    actions.add(
                        ConnectorActionDef(
                            id = opId,
                            name = summary,
                            method = method.uppercase(),
                            path = path,
                            description = op.optString("description", summary).take(180),
                            sideEffect = sideEffect
                        )
                    )
                }
            }
            if (actions.isEmpty()) throw IllegalArgumentException("No HTTP operations found in 'paths'.")
            val key = title.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_').take(40).ifEmpty { "openapi_custom" }
            GeneratedConnectorResult(
                key = key,
                name = title,
                category = "API",
                description = desc,
                baseUrl = baseUrl,
                authType = "BEARER",
                actions = actions,
                missingInfo = listOf("Verify base URL & add credentials in Vault if required.")
            )
        }

        /** Pure JSONPath evaluator supporting $.a.b[0].c syntax. */
        fun evaluateJsonPath(jsonText: String, path: String): String {
            val cleaned = path.trim().removePrefix("$").removePrefix(".")
            if (cleaned.isEmpty()) return ""
            return try {
                var current: Any? = if (jsonText.trimStart().startsWith("[")) JSONArray(jsonText) else JSONObject(jsonText)
                val segments = cleaned.split(".")
                for (seg in segments) {
                    val arrayMatch = Regex("^([A-Za-z0-9_\\-]*)\\[(\\d+)]$").matchEntire(seg)
                    if (arrayMatch != null) {
                        val key = arrayMatch.groupValues[1]
                        val index = arrayMatch.groupValues[2].toInt()
                        if (key.isNotEmpty() && current is JSONObject) {
                            current = current.opt(key)
                        }
                        current = if (current is JSONArray && index in 0 until current.length()) current.opt(index) else return "(not found)"
                    } else {
                        current = if (current is JSONObject) current.opt(seg) else return "(not found)"
                    }
                    if (current == null) return "(not found)"
                    if (current == JSONObject.NULL) return "(null)"
                }
                current.toString().take(2000)
            } catch (_: Exception) {
                "(non-JSON response)"
            }
        }
    }
}
