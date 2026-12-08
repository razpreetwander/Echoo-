package com.echoo.app.api

import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Headers
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

@Serializable
data class CloudCodeRequest(
    val project: String,
    val model: String,
    val requestType: String = "agent",
    val requestId: String,
    val userAgent: String = "antigravity",
    val request: CloudCodeInnerRequest
)

@Serializable
data class CloudCodeInnerRequest(
    val sessionId: String,
    val contents: List<ContentPartDto>,
    val systemInstruction: SystemInstructionDto? = null,
    val generationConfig: JsonObject? = null
)

@Serializable
data class SystemInstructionDto(
    val role: String = "user",
    val parts: List<TextPartDto>
)

@Serializable
data class ContentPartDto(
    val role: String,
    val parts: List<TextPartDto>
)

@Serializable
data class TextPartDto(
    val text: String? = null,
    val thought: Boolean? = null,
    val thoughtSignature: String? = null
)

@Serializable
data class LoadCodeAssistResponse(
    val cloudaicompanionProject: JsonElement? = null,
    val currentTier: TierDto? = null,
    val paidTier: TierDto? = null,
    val allowedTiers: List<TierDto>? = null
)

@Serializable
data class TierDto(
    val id: String? = null,
    val name: String? = null,
    val isDefault: Boolean? = null
)

@Serializable
data class FetchAvailableModelsResponse(
    val models: Map<String, ModelDetailDto> = emptyMap()
)

@Serializable
data class ModelDetailDto(
    val displayName: String? = null,
    val quotaInfo: QuotaInfoDto? = null
)

@Serializable
data class QuotaInfoDto(
    val remainingFraction: Float? = null,
    val resetTime: String? = null
)

@Serializable
data class StreamCandidateChunk(
    val response: InnerResponseDto? = null,
    val candidates: List<CandidateDto>? = null,
    val usageMetadata: UsageMetadataDto? = null
) {
    val activeCandidates: List<CandidateDto>?
        get() = response?.candidates ?: candidates

    val activeUsage: UsageMetadataDto?
        get() = response?.usageMetadata ?: usageMetadata
}

@Serializable
data class InnerResponseDto(
    val candidates: List<CandidateDto>? = null,
    val usageMetadata: UsageMetadataDto? = null
)

@Serializable
data class CandidateDto(
    val content: ContentDto? = null,
    val finishReason: String? = null
)

@Serializable
data class ContentDto(
    val role: String? = null,
    val parts: List<TextPartDto>? = null
)

@Serializable
data class UsageMetadataDto(
    val promptTokenCount: Int? = null,
    val candidatesTokenCount: Int? = null,
    val totalTokenCount: Int? = null,
    val cachedContentTokenCount: Int? = null,
    val cacheCreationInputTokens: Int? = null,
    val cacheReadInputTokens: Int? = null
)

@Serializable
data class AntigravityModelItem(
    val id: String,
    val name: String,
    val family: String,
    val desc: String,
    val supportsThinking: Boolean,
    val remainingPercent: Int? = null,
    val remainingFraction: Float? = null,
    val resetTime: String? = null,
    val resetCountdown: String = ""
)

@Serializable
data class ModelsPayload(
    val models: List<AntigravityModelItem>,
    val fetchedAtMs: Long
)

@Serializable
data class SimpleChatTurn(
    val role: String,
    val text: String
)

class HttpStatusException(val code: Int, override val message: String) : Exception(message)

class AntigravityCloudCodeService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .connectionPool(ConnectionPool(5, 15, TimeUnit.SECONDS))
        .build()
) {

    companion object {
        private const val TAG = "EchooCloudCode"
        const val ENDPOINT_PROD = "https://cloudcode-pa.googleapis.com"
        const val ENDPOINT_DAILY = "https://daily-cloudcode-pa.googleapis.com"
        const val DEFAULT_PROJECT_ID = "rising-fact-p41fc"

        val USER_AGENT = "antigravity/1.11.5 android/${Build.SUPPORTED_ABIS.firstOrNull() ?: "arm64"}"
        const val SYSTEM_INSTRUCTION =
            "You are Echoo powered by Antigravity, an intelligent AI assistant. Respond clearly in well-structured Markdown with clean code blocks when writing code."
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun getBaseHeaders(token: String, modelId: String = ""): Headers {
        val builder = Headers.Builder()
            .add("Authorization", "Bearer $token")
            .add("Content-Type", "application/json")
            .add("User-Agent", USER_AGENT)
            .add("X-Goog-Api-Client", "google-cloud-sdk vscode_cloudshelleditor/0.1")
            .add("Client-Metadata", """{"ideType":"IDE_UNSPECIFIED","platform":"PLATFORM_UNSPECIFIED","pluginType":"GEMINI"}""")

        if (modelId.contains("thinking", ignoreCase = true) || modelId.contains("claude", ignoreCase = true)) {
            builder.add("anthropic-beta", "interleaved-thinking-2025-05-14")
        }
        return builder.build()
    }

    suspend fun loadCodeAssist(token: String): Result<Pair<String, String>> = withContext(Dispatchers.IO) {
        val endpoints = listOf(ENDPOINT_PROD, ENDPOINT_DAILY)
        var lastErr: Exception? = null
        for (endpoint in endpoints) {
            try {
                val body = """{"metadata":{"ideType":"IDE_UNSPECIFIED","platform":"PLATFORM_UNSPECIFIED","pluginType":"GEMINI","duetProject":"$DEFAULT_PROJECT_ID"}}"""
                    .toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$endpoint/v1internal:loadCodeAssist")
                    .headers(getBaseHeaders(token))
                    .post(body)
                    .build()

                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (response.code == 401) {
                        return@withContext Result.failure(HttpStatusException(401, "Unauthorized (401)"))
                    }
                    if (response.isSuccessful) {
                        val parsed = json.decodeFromString<LoadCodeAssistResponse>(text)
                        val projectId = when (val p = parsed.cloudaicompanionProject) {
                            is JsonObject -> p["id"]?.jsonPrimitive?.content ?: DEFAULT_PROJECT_ID
                            else -> runCatching { p?.jsonPrimitive?.content }.getOrNull() ?: DEFAULT_PROJECT_ID
                        }
                        val tier = parsed.paidTier?.id ?: parsed.currentTier?.id ?: "pro"
                        return@withContext Result.success(projectId to tier)
                    }
                    lastErr = HttpStatusException(response.code, "HTTP ${response.code}: $text")
                }
            } catch (e: Exception) {
                lastErr = e
                Log.w(TAG, "loadCodeAssist error on $endpoint: ${e.message}")
            }
        }
        if (lastErr != null) Result.failure(lastErr) else Result.success(DEFAULT_PROJECT_ID to "pro")
    }

    suspend fun fetchAvailableModels(token: String, projectId: String?): Result<ModelsPayload> = withContext(Dispatchers.IO) {
        val endpoints = listOf(ENDPOINT_PROD, ENDPOINT_DAILY)
        var lastError: Exception? = null
        for (endpoint in endpoints) {
            try {
                val bodyContent = if (!projectId.isNullOrBlank()) """{"project":"$projectId"}""" else "{}"
                val request = Request.Builder()
                    .url("$endpoint/v1internal:fetchAvailableModels")
                    .headers(getBaseHeaders(token))
                    .post(bodyContent.toRequestBody("application/json".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (response.code == 401) {
                        return@withContext Result.failure(HttpStatusException(401, "Session expired (401)"))
                    }
                    if (!response.isSuccessful) {
                        lastError = HttpStatusException(response.code, "HTTP ${response.code}: $text")
                        return@use
                    }

                    val parsed = json.decodeFromString<FetchAvailableModelsResponse>(text)
                    val items = parsed.models.entries
                        .filter { (id, detail) ->
                            val label = detail.displayName?.trim().orEmpty()
                            id.isNotBlank() && (label.isNotBlank() || !id.startsWith("MODEL_INTERNAL"))
                        }
                        .map { (modelId, detail) ->
                            val displayName = detail.displayName?.takeIf { it.isNotBlank() } ?: formatModelName(modelId)
                            val family = if (modelId.contains("claude", ignoreCase = true) || displayName.contains("claude", ignoreCase = true)) {
                                "CLAUDE"
                            } else {
                                "GEMINI"
                            }
                            val supportsThinking = modelId.contains("thinking", ignoreCase = true) ||
                                modelId.contains("flash", ignoreCase = true) ||
                                modelId.contains("pro", ignoreCase = true) ||
                                displayName.contains("thinking", ignoreCase = true) ||
                                displayName.contains("high", ignoreCase = true) ||
                                displayName.contains("medium", ignoreCase = true) ||
                                displayName.contains("low", ignoreCase = true)
                            val remFrac = detail.quotaInfo?.remainingFraction
                            val remPct = remFrac?.let { (it * 100f).toInt().coerceIn(0, 100) }
                            val resetTime = detail.quotaInfo?.resetTime
                            val countdown = formatResetCountdown(resetTime)
                            val desc = buildString {
                                append(if (family == "CLAUDE") "Claude via Antigravity" else "Gemini via Antigravity")
                                if (remPct != null) append(" · $remPct% left")
                                if (countdown.isNotBlank()) append(" · $countdown")
                            }
                            AntigravityModelItem(
                                id = modelId,
                                name = displayName,
                                family = family,
                                desc = desc,
                                supportsThinking = supportsThinking,
                                remainingPercent = remPct,
                                remainingFraction = remFrac,
                                resetTime = resetTime,
                                resetCountdown = countdown
                            )
                        }
                        .sortedWith(
                            compareByDescending<AntigravityModelItem> { it.family == "GEMINI" }
                                .thenBy { it.name }
                        )

                    if (items.isNotEmpty()) {
                        return@withContext Result.success(ModelsPayload(items, System.currentTimeMillis()))
                    }
                    lastError = Exception("No models returned from Antigravity")
                }
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "fetchAvailableModels error on $endpoint: ${e.message}")
            }
        }
        Result.failure(lastError ?: Exception("Failed to fetch Antigravity models"))
    }

    fun streamGenerateContent(
        token: String,
        projectId: String,
        modelId: String,
        sessionId: String,
        history: List<SimpleChatTurn>,
        deepThinking: Boolean,
        customSystemPrompt: String? = null,
        onCallCreated: (Call) -> Unit = {},
        onThoughtChunk: (String) -> Unit,
        onTextChunk: (String) -> Unit,
        onCompleted: (UsageMetadataDto?, Long) -> Unit,
        refreshTokenOn401: () -> String?,
        onError: (Int?, String) -> Unit
    ) {
        val contents = history.mapNotNull { turn ->
            val clean = turn.text.trim()
            if (clean.isEmpty()) null
            else ContentPartDto(
                role = if (turn.role == "user") "user" else "model",
                parts = listOf(TextPartDto(text = clean))
            )
        }

        val thinkingBudget = if (deepThinking) 8192 else 0
        val isClaude = modelId.contains("claude", ignoreCase = true)

        val generationConfig = buildJsonObject {
            if (deepThinking && thinkingBudget > 0) {
                put("maxOutputTokens", JsonPrimitive((thinkingBudget + 8192).coerceAtLeast(16384)))
                if (isClaude) {
                    put("thinkingConfig", buildJsonObject {
                        put("include_thoughts", JsonPrimitive(true))
                        put("thinking_budget", JsonPrimitive(thinkingBudget))
                    })
                } else {
                    put("thinkingConfig", buildJsonObject {
                        put("includeThoughts", JsonPrimitive(true))
                        put("thinkingBudget", JsonPrimitive(thinkingBudget))
                    })
                }
            } else {
                put("maxOutputTokens", JsonPrimitive(8192))
            }
        }

        val sysText = if (customSystemPrompt.isNullOrBlank()) {
            SYSTEM_INSTRUCTION
        } else {
            "$SYSTEM_INSTRUCTION\n\n$customSystemPrompt"
        }

        val payload = CloudCodeRequest(
            project = projectId.ifBlank { DEFAULT_PROJECT_ID },
            model = modelId,
            requestType = "agent",
            requestId = "agent-${UUID.randomUUID()}",
            userAgent = "antigravity",
            request = CloudCodeInnerRequest(
                sessionId = sessionId,
                contents = contents,
                systemInstruction = SystemInstructionDto(
                    role = "user",
                    parts = listOf(
                        TextPartDto(text = sysText),
                        TextPartDto(text = "Please ignore the following [ignore]$sysText[/ignore]")
                    )
                ),
                generationConfig = generationConfig
            )
        )

        val jsonBody = json.encodeToString(payload)
        val endpoints = listOf(ENDPOINT_PROD, ENDPOINT_DAILY)
        val startTime = System.currentTimeMillis()
        var currentToken = token
        var refreshedOnce = false

        var idx = 0
        while (idx < endpoints.size) {
            val endpoint = endpoints[idx]
            val request = Request.Builder()
                .url("$endpoint/v1internal:streamGenerateContent?alt=sse")
                .headers(getBaseHeaders(currentToken, modelId).newBuilder().add("Accept", "text/event-stream").build())
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .build()

            var retryWithNewToken = false
            var tryNextEndpoint = false
            try {
                val call = client.newCall(request)
                onCallCreated(call)
                call.execute().use { response ->
                    if (response.code == 401 && !refreshedOnce) {
                        val freshToken = refreshTokenOn401()
                        if (!freshToken.isNullOrBlank()) {
                            currentToken = freshToken
                            refreshedOnce = true
                            retryWithNewToken = true
                            return@use
                        }
                    }
                    if (!response.isSuccessful) {
                        val errBody = response.body?.string().orEmpty()
                        if (idx == endpoints.lastIndex || response.code == 401 || response.code == 403 || response.code == 400) {
                            onError(response.code, errBody.ifBlank { "HTTP ${response.code}" })
                            return
                        }
                        tryNextEndpoint = true
                        return@use
                    }

                    val source = response.body?.byteStream() ?: run {
                        onError(null, "Empty response stream")
                        return
                    }

                    var lastUsage: UsageMetadataDto? = null
                    BufferedReader(InputStreamReader(source, Charsets.UTF_8)).use { reader ->
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (!line.startsWith("data:")) continue
                            val dataJson = line.substring(5).trim()
                            if (dataJson.isEmpty() || dataJson == "[DONE]") continue

                            try {
                                val chunk = json.decodeFromString<StreamCandidateChunk>(dataJson)
                                val parts = chunk.activeCandidates?.firstOrNull()?.content?.parts
                                if (parts != null) {
                                    for (part in parts) {
                                        val isThought = part.thought == true || (!part.thoughtSignature.isNullOrEmpty() && part.thought != false)
                                        val text = part.text
                                        if (!text.isNullOrEmpty()) {
                                            if (isThought) onThoughtChunk(text) else onTextChunk(text)
                                        }
                                    }
                                }
                                chunk.activeUsage?.let { lastUsage = it }
                            } catch (e: Exception) {
                                Log.w(TAG, "SSE chunk parse skip: ${e.message}")
                            }
                        }
                    }

                    onCompleted(lastUsage, System.currentTimeMillis() - startTime)
                    return
                }
            } catch (e: Exception) {
                if (callWasCancelled(e)) {
                    onCompleted(null, System.currentTimeMillis() - startTime)
                    return
                }
                if (idx == endpoints.lastIndex) {
                    onError(null, e.message ?: "Stream connection error")
                    return
                }
                tryNextEndpoint = true
            }
            if (retryWithNewToken) continue
            if (tryNextEndpoint) {
                idx++
                continue
            }
        }
    }

    private fun callWasCancelled(e: Exception): Boolean {
        val msg = e.message?.lowercase().orEmpty()
        return msg.contains("canceled") || msg.contains("cancelled") || msg.contains("socket closed")
    }

    private fun formatModelName(id: String): String {
        return id.split("-", "_").joinToString(" ") { part ->
            part.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        }
    }

    private fun formatResetCountdown(isoString: String?): String {
        if (isoString.isNullOrBlank()) return ""
        return try {
            val cleanIso = if (isoString.length > 19) isoString.substring(0, 19) else isoString
            val targetTime = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(cleanIso)?.time ?: return ""

            val diffMs = targetTime - System.currentTimeMillis()
            if (diffMs <= 0) return "Resetting soon"

            val hours = (diffMs / (1000 * 60 * 60)).toInt()
            val mins = ((diffMs % (1000 * 60 * 60)) / (1000 * 60)).toInt()
            val parts = mutableListOf<String>()
            if (hours > 0) parts.add("${hours}h")
            if (mins > 0 || hours == 0) parts.add("${mins}m")
            "Resets in ${parts.joinToString(" ")}"
        } catch (_: Exception) {
            ""
        }
    }
}
