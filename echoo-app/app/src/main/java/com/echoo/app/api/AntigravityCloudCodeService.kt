package com.echoo.app.api

import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNames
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
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.min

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
    val generationConfig: JsonObject? = null,
    val tools: List<ToolDeclarationWrapperDto>? = null,
    val toolConfig: JsonObject? = null
)

@Serializable
data class ToolDeclarationWrapperDto(
    val functionDeclarations: JsonArray
)

@Serializable
data class SystemInstructionDto(
    val role: String = "user",
    val parts: List<PartDto>
)

@Serializable
data class ContentPartDto(
    val role: String,
    val parts: List<PartDto>
)

@Serializable
data class PartDto(
    val text: String? = null,
    val thought: Boolean? = null,
    val thoughtSignature: String? = null,
    val functionCall: FunctionCallDto? = null,
    val functionResponse: FunctionResponseDto? = null
)

@Serializable
data class FunctionCallDto(
    val id: String? = null,
    val name: String,
    val args: JsonObject? = null
)

@Serializable
data class FunctionResponseDto(
    val id: String? = null,
    val name: String,
    val response: JsonObject
)

@Serializable
data class LoadCodeAssistResponse(
    val currentTier: TierDto? = null,
    val paidTier: TierDto? = null,
    val cloudaicompanionProject: JsonElement? = null
)

@Serializable
data class TierDto(
    val id: String? = null,
    val name: String? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class FetchAvailableModelsResponse(
    val models: Map<String, ModelDetailDto> = emptyMap(),
    @JsonNames("deprecatedModelIds", "deprecated_model_ids")
    val deprecatedModelIds: Map<String, JsonElement>? = null,
    @JsonNames("defaultAgentModelId", "default_agent_model_id")
    val defaultAgentModelId: String? = null,
    @JsonNames("agentModelSorts", "agent_model_sorts")
    val agentModelSorts: List<ModelSortDto>? = null,
    @JsonNames("battleModeModelSorts", "battle_mode_model_sorts")
    val battleModeModelSorts: List<ModelSortDto>? = null,
    @JsonNames("groupedModels", "grouped_models")
    val groupedModels: Map<String, ModelVariantListDto>? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ModelVariantListDto(
    @JsonNames("displayName", "display_name")
    val displayName: String? = null,
    @JsonNames("supportedThinkingLevels", "supported_thinking_levels")
    val supportedThinkingLevels: List<ThinkingLevelVariantDto> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ThinkingLevelVariantDto(
    @JsonNames("thinkingSuffix", "thinking_suffix")
    val thinkingSuffix: String? = null,
    @JsonNames("thinkingDisplayName", "thinking_display_name")
    val thinkingDisplayName: String? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ModelSortDto(
    @JsonNames("displayName", "display_name")
    val displayName: String? = null,
    val groups: List<ModelGroupDto> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ModelGroupDto(
    @JsonNames("modelIds", "model_ids")
    val modelIds: List<String> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class ModelDetailDto(
    @JsonNames("displayName", "display_name")
    val displayName: String? = null,
    val model: String? = null,
    val recommended: Boolean? = null,
    @JsonNames("isInternal", "is_internal")
    val isInternal: Boolean? = null,
    val disabled: Boolean? = null,
    @JsonNames("supportsThinking", "supports_thinking")
    val supportsThinking: Boolean? = null,
    @JsonNames("modelProvider", "model_provider")
    val modelProvider: String? = null,
    @JsonNames("tagTitle", "tag_title")
    val tagTitle: String? = null,
    @JsonNames("quotaInfo", "quota_info")
    val quotaInfo: QuotaInfoDto? = null,
    @JsonNames("modelExperiments", "model_experiments")
    val modelExperiments: JsonObject? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class QuotaInfoDto(
    @JsonNames("remainingFraction", "remaining_fraction")
    val remainingFraction: Float? = null,
    @JsonNames("resetTime", "reset_time")
    val resetTime: String? = null
)

@Serializable
data class QuotaSummaryResponse(
    val groups: List<QuotaGroupSummaryDto> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class QuotaGroupSummaryDto(
    @JsonNames("groupId", "group_id")
    val groupId: String = "",
    val buckets: List<QuotaBucketDto> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class QuotaBucketDto(
    @JsonNames("bucketId", "bucket_id")
    val bucketId: String? = null,
    val window: String? = null,
    @JsonNames("remainingFraction", "remaining_fraction")
    val remainingFraction: Float? = null,
    @JsonNames("resetTime", "reset_time")
    val resetTime: String? = null
)

@Serializable
data class QuotaBucketItem(
    val window: String,
    val remainingPercent: Int,
    val remainingFraction: Float,
    val resetTime: String? = null,
    val resetCountdown: String = ""
)

@Serializable
data class QuotaGroupItem(
    val groupId: String,
    val label: String,
    val fiveHour: QuotaBucketItem? = null,
    val weekly: QuotaBucketItem? = null,
    val remainingPercent: Int? = null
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
    val parts: List<PartDto>? = null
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
    val remainingText: String? = null,
    val resetTime: String? = null,
    val resetCountdown: String = "",
    val quotaGroupId: String? = null,
    val tagTitle: String? = null,
    val contextLimit: Int = 0
)

@Serializable
data class ModelsPayload(
    val schemaVersion: Int = 3,
    val models: List<AntigravityModelItem>,
    val defaultModelId: String = "",
    val quotaGroups: List<QuotaGroupItem> = emptyList(),
    val fetchedAtMs: Long
)

@Serializable
data class SimpleChatTurn(
    val role: String,
    val text: String
)

data class StreamTurnResult(
    val assistantText: String,
    val functionCallParts: List<PartDto>,
    val usage: UsageMetadataDto?,
    val durationMs: Long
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
        const val ANTIGRAVITY_VERSION = "2.39.0"

        private val CLIENT_ARCH: String =
            if (Build.SUPPORTED_ABIS.any { it.contains("x86_64", ignoreCase = true) }) "amd64" else "arm64"

        val USER_AGENT = "antigravity/$ANTIGRAVITY_VERSION linux/$CLIENT_ARCH"

        const val AGENT_SYSTEM_INSTRUCTION =
            "You are Echoo powered by Antigravity, an autonomous engineering AI agent inside a standalone Android app.\n" +
            "You have full access to Echoo's workspace tools and environment:\n" +
            "- Files & Shell: list_files, read_file, write_file, edit_file, search_files, run_shell (default public folder `/sdcard/Echoo` when All-Files Storage permission is granted; GitHub projects run inside their project folder).\n" +
            "- Web & UI: fetch_url, open_preview (opens HTML files or `http://127.0.0.1:<port>` inside Echoo's in-app WebView Preview browser), present_file (shows a clickable Install/Preview/Editor/Share card in chat).\n" +
            "- System & Settings: get_environment_status, request_permission(kind, reason) (`storage`, `install_apk`, `mic`, `notifications`, `accessibility`), update_echoo_setting.\n" +
            "RULES:\n" +
            "1. Proactively call tools to inspect, write, edit, test, or verify workspace tasks. Only state files, tool outputs, and command results you actually observed.\n" +
            "2. If a task requires a missing permission (like Storage for `/sdcard/Echoo` or `/sdcard/Download`, or APK install permission), call `request_permission` first so the user gets an interactive 1-tap button directly in chat.\n" +
            "3. Whenever you create or produce an important output file (.apk, .html, script, report), call `present_file(path)` or include a clickable markdown link `[filename](file:///abs/path)` so the user can open/install/preview it on tap.\n" +
            "4. Format replies in clean Markdown using backticks for filenames, paths, commands, and metrics."

        const val CHAT_SYSTEM_INSTRUCTION =
            "You are Echoo powered by Antigravity, an intelligent AI assistant. Respond clearly and helpfully."
    }

    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    private fun getBaseHeaders(token: String, modelId: String = ""): Headers {
        val builder = Headers.Builder()
            .add("Authorization", "Bearer $token")
            .add("Content-Type", "application/json")
            .add("User-Agent", USER_AGENT)
            .add("X-Goog-Api-Client", "google-cloud-sdk vscode_cloudshelleditor/0.1")
            .add("Client-Metadata", """{"ideType":"ANTIGRAVITY","platform":"PLATFORM_UNSPECIFIED","pluginType":"GEMINI"}""")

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
                val body = """{"metadata":{"ideType":"ANTIGRAVITY","platform":"PLATFORM_UNSPECIFIED","pluginType":"GEMINI","duetProject":"$DEFAULT_PROJECT_ID"}}"""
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
                    lastErr = HttpStatusException(response.code, parseApiErrorMessage(response.code, text))
                }
            } catch (e: Exception) {
                lastErr = e
                Log.w(TAG, "loadCodeAssist error on $endpoint: ${e.message}")
            }
        }
        lastErr?.let { Result.failure(it) } ?: Result.success(DEFAULT_PROJECT_ID to "pro")
    }

    private fun retrieveQuotaSummarySync(token: String, projectId: String?): List<QuotaGroupItem> {
        val proj = projectId?.takeIf { it.isNotBlank() } ?: DEFAULT_PROJECT_ID
        val endpoints = listOf(ENDPOINT_DAILY, ENDPOINT_PROD)
        for (endpoint in endpoints) {
            try {
                val body = """{"project":"$proj"}""".toRequestBody("application/json".toMediaType())
                val request = Request.Builder()
                    .url("$endpoint/v1internal:retrieveUserQuotaSummary")
                    .headers(getBaseHeaders(token))
                    .post(body)
                    .build()

                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@use
                    val text = response.body?.string().orEmpty()
                    if (text.isBlank()) return@use
                    val parsed = json.decodeFromString<QuotaSummaryResponse>(text)
                    val mapped = parsed.groups.mapNotNull { group ->
                        if (group.groupId.isBlank() || group.buckets.isEmpty()) return@mapNotNull null
                        var fiveHour: QuotaBucketItem? = null
                        var weekly: QuotaBucketItem? = null
                        for (bucket in group.buckets) {
                            val reset = bucket.resetTime
                            // Proto3 omits float fields equal to 0.0; when resetTime is present, null fraction means 0%.
                            val frac = bucket.remainingFraction ?: if (!reset.isNullOrBlank()) 0f else continue
                            val clamped = frac.coerceIn(0f, 1f)
                            val pct = (clamped * 100f).toInt().coerceIn(0, 100)
                            val win = bucket.window?.trim()?.lowercase().orEmpty()
                            val bid = bucket.bucketId?.trim()?.lowercase().orEmpty()
                            val labelWin = when {
                                win == "5h" || bid.endsWith("_5h") -> "5h"
                                win == "weekly" || bid.endsWith("_weekly") -> "weekly"
                                else -> win.ifBlank { bid }
                            }
                            val item = QuotaBucketItem(
                                window = labelWin,
                                remainingPercent = pct,
                                remainingFraction = clamped,
                                resetTime = reset,
                                resetCountdown = formatResetCountdown(reset)
                            )
                            if (labelWin == "5h") fiveHour = item
                            else if (labelWin == "weekly") weekly = item
                        }
                        if (fiveHour == null && weekly == null) return@mapNotNull null
                        val effectivePct = listOfNotNull(fiveHour?.remainingPercent, weekly?.remainingPercent).minOrNull()
                        QuotaGroupItem(
                            groupId = group.groupId.lowercase(),
                            label = formatQuotaGroupLabel(group.groupId),
                            fiveHour = fiveHour,
                            weekly = weekly,
                            remainingPercent = effectivePct
                        )
                    }
                    if (mapped.isNotEmpty()) return mapped
                }
            } catch (e: Exception) {
                Log.w(TAG, "retrieveUserQuotaSummary failed on $endpoint: ${e.message}")
            }
        }
        return emptyList()
    }

    suspend fun fetchAvailableModels(token: String, projectId: String?): Result<ModelsPayload> = withContext(Dispatchers.IO) {
        val proj = projectId?.takeIf { it.isNotBlank() } ?: DEFAULT_PROJECT_ID
        val endpoints = listOf(ENDPOINT_DAILY, ENDPOINT_PROD)
        var lastError: Exception? = null
        val realQuotaGroups = retrieveQuotaSummarySync(token, proj)
        val quotaByGroup = realQuotaGroups.associateBy { it.groupId }

        for (endpoint in endpoints) {
            try {
                val request = Request.Builder()
                    .url("$endpoint/v1internal:fetchAvailableModels")
                    .headers(getBaseHeaders(token))
                    .post("""{"project":"$proj"}""".toRequestBody("application/json".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (response.code == 401) {
                        return@withContext Result.failure(HttpStatusException(401, "Session expired (401)"))
                    }
                    if (!response.isSuccessful) {
                        lastError = HttpStatusException(response.code, parseApiErrorMessage(response.code, text))
                        return@use
                    }

                    val parsed = json.decodeFromString<FetchAvailableModelsResponse>(text)
                    val deprecatedIds = parsed.deprecatedModelIds?.keys.orEmpty()
                    val groupedVariants = parsed.groupedModels.orEmpty()

                    val sortedIds = buildList {
                        val sorts = parsed.agentModelSorts?.takeIf { it.isNotEmpty() }
                            ?: parsed.battleModeModelSorts.orEmpty()
                        for (sort in sorts) {
                            for (group in sort.groups) {
                                for (id in group.modelIds) {
                                    if (id.isNotBlank() && !contains(id)) add(id)
                                }
                            }
                        }
                    }

                    fun isModelEligible(id: String, detail: ModelDetailDto, allowUnlisted: Boolean): Boolean {
                        if (id.isBlank()) return false
                        if (id in deprecatedIds) return false
                        if (detail.disabled == true || detail.isInternal == true) return false
                        if (id.startsWith("MODEL_INTERNAL", ignoreCase = true)) return false
                        if (detail.displayName.isNullOrBlank()) return false
                        if (allowUnlisted && detail.recommended == false) return false
                        return true
                    }

                    val candidateEntries: List<Map.Entry<String, ModelDetailDto>> = if (sortedIds.isNotEmpty()) {
                        val activeOrdered = sortedIds.mapNotNull { id ->
                            val detail = parsed.models[id] ?: return@mapNotNull null
                            if (!isModelEligible(id, detail, allowUnlisted = false)) null
                            else java.util.AbstractMap.SimpleEntry(id, detail)
                        }
                        if (activeOrdered.isNotEmpty()) {
                            activeOrdered
                        } else {
                            parsed.models.entries.filter { (id, d) -> isModelEligible(id, d, allowUnlisted = true) }
                        }
                    } else {
                        parsed.models.entries.filter { (id, d) -> isModelEligible(id, d, allowUnlisted = true) }
                    }

                    val items = candidateEntries.map { (modelId, detail) ->
                        var displayName = detail.displayName?.trim()?.takeIf { it.isNotBlank() } ?: formatModelName(modelId)
                        for ((gKey, vList) in groupedVariants) {
                            val matchLvl = vList.supportedThinkingLevels.firstOrNull { lvl ->
                                val suf = lvl.thinkingSuffix?.trim().orEmpty()
                                suf.isNotEmpty() && modelId == "$gKey-$suf"
                            }
                            if (matchLvl != null && !vList.displayName.isNullOrBlank()) {
                                val lvlName = matchLvl.thinkingDisplayName?.takeIf { it.isNotBlank() }
                                    ?: matchLvl.thinkingSuffix.orEmpty()
                                val full = "${vList.displayName} ($lvlName)"
                                if (displayName == vList.displayName || displayName == modelId) {
                                    displayName = full
                                }
                                break
                            }
                        }

                        val lowerId = modelId.lowercase()
                        val lowerName = displayName.lowercase()
                        val family = when {
                            lowerId.contains("argon") || lowerName.contains("argon") -> "ARGON"
                            lowerId.contains("claude") || lowerName.contains("claude") ||
                                lowerId.contains("gpt") || lowerName.contains("gpt") ||
                                lowerId.contains("opus") || lowerId.contains("sonnet") -> "CLAUDE"
                            else -> "GEMINI"
                        }
                        val groupId = when (family) {
                            "ARGON" -> "argon"
                            "CLAUDE" -> "claude_gpt"
                            else -> "gemini"
                        }
                        val groupQuota = quotaByGroup[groupId]

                        val supportsThinking = detail.supportsThinking ?: (
                            lowerId.contains("thinking") ||
                                lowerId.contains("argon") ||
                                lowerId.contains("hydrogen") ||
                                lowerId.contains("gemini-4") ||
                                lowerId.contains("gemini-3") ||
                                lowerId.contains("gemini-2.5") ||
                                lowerId.contains("flash") ||
                                lowerId.contains("pro") ||
                                lowerId.contains("claude") ||
                                lowerName.contains("thinking") ||
                                lowerName.contains("high") ||
                                lowerName.contains("medium") ||
                                lowerName.contains("low")
                            )

                        val detailReset = detail.quotaInfo?.resetTime
                        val detailFrac = detail.quotaInfo?.remainingFraction
                            ?: if (!detailReset.isNullOrBlank()) 0f else null
                        val detailPct = detailFrac?.let { (it.coerceIn(0f, 1f) * 100f).toInt().coerceIn(0, 100) }

                        val effectiveFrac = groupQuota?.fiveHour?.remainingFraction
                            ?: groupQuota?.weekly?.remainingFraction
                            ?: detailFrac
                        val effectivePct = groupQuota?.remainingPercent ?: detailPct
                        val remText = effectiveFrac?.let { f ->
                            val clamped = f.coerceIn(0f, 1f)
                            if (clamped >= 0.9995f) "100%"
                            else if (clamped <= 0.0005f) "0%"
                            else String.format(Locale.US, "%.1f%%", clamped * 100f)
                        } ?: effectivePct?.let { "$it%" }

                        val effectiveReset = groupQuota?.fiveHour?.resetTime ?: groupQuota?.weekly?.resetTime ?: detailReset
                        val countdown = groupQuota?.fiveHour?.resetCountdown?.ifBlank { groupQuota.weekly?.resetCountdown.orEmpty() }
                            ?: formatResetCountdown(effectiveReset)

                        val contextLimit = runCatching {
                            val expStr = detail.modelExperiments?.get("CASCADE_USE_EXPERIMENT_CHECKPOINTER")?.jsonPrimitive?.content.orEmpty()
                            if (expStr.isNotBlank()) JSONObject(expStr).optInt("max_token_limit", 0) else 0
                        }.getOrDefault(0).coerceAtLeast(0)

                        val familyDesc = when (family) {
                            "ARGON" -> "Gemini 4 Argon"
                            "CLAUDE" -> if (lowerId.contains("gpt")) "GPT via Antigravity" else "Claude via Antigravity"
                            else -> if (lowerId.contains("gemini-4")) "Gemini 4 via Antigravity" else "Gemini via Antigravity"
                        }
                        val desc = buildString {
                            append(familyDesc)
                            if (!remText.isNullOrBlank()) append(" · $remText left")
                            if (countdown.isNotBlank()) append(" · $countdown")
                        }
                        AntigravityModelItem(
                            id = modelId,
                            name = displayName,
                            family = family,
                            desc = desc,
                            supportsThinking = supportsThinking,
                            remainingPercent = effectivePct,
                            remainingFraction = effectiveFrac,
                            remainingText = remText,
                            resetTime = effectiveReset,
                            resetCountdown = countdown,
                            quotaGroupId = groupId,
                            tagTitle = detail.tagTitle,
                            contextLimit = contextLimit
                        )
                    }.let { list ->
                        if (sortedIds.isNotEmpty()) list
                        else list.sortedWith(
                            compareByDescending<AntigravityModelItem> { it.family == "ARGON" }
                                .thenByDescending { it.family == "GEMINI" }
                                .thenBy { it.name }
                        )
                    }

                    val defaultId = parsed.defaultAgentModelId?.takeIf { defId ->
                        items.any { it.id == defId }
                    } ?: items.firstOrNull()?.id.orEmpty()

                    val finalQuotaGroups = if (realQuotaGroups.isNotEmpty()) {
                        realQuotaGroups
                    } else {
                        deriveGroupQuotasFromModels(items)
                    }

                    if (items.isNotEmpty()) {
                        return@withContext Result.success(
                            ModelsPayload(
                                schemaVersion = 3,
                                models = items,
                                defaultModelId = defaultId,
                                quotaGroups = finalQuotaGroups,
                                fetchedAtMs = System.currentTimeMillis()
                            )
                        )
                    }
                    lastError = Exception("No active models returned from Antigravity")
                }
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "fetchAvailableModels error on $endpoint: ${e.message}")
            }
        }
        Result.failure(lastError ?: Exception("Failed to fetch Antigravity models"))
    }

    private fun deriveGroupQuotasFromModels(items: List<AntigravityModelItem>): List<QuotaGroupItem> {
        return items.groupBy { it.quotaGroupId ?: "gemini" }
            .mapNotNull { (groupId, groupModels) ->
                val withQuota = groupModels.filter { it.remainingPercent != null }
                if (withQuota.isEmpty()) return@mapNotNull null
                val lowest = withQuota.minBy { it.remainingPercent ?: 100 }
                val pct = lowest.remainingPercent ?: return@mapNotNull null
                val frac = lowest.remainingFraction ?: (pct / 100f)
                val bucket = QuotaBucketItem(
                    window = "5h",
                    remainingPercent = pct,
                    remainingFraction = frac,
                    resetTime = lowest.resetTime,
                    resetCountdown = lowest.resetCountdown
                )
                QuotaGroupItem(
                    groupId = groupId,
                    label = formatQuotaGroupLabel(groupId),
                    fiveHour = bucket,
                    weekly = null,
                    remainingPercent = pct
                )
            }
    }

    private fun formatQuotaGroupLabel(groupId: String): String = when (groupId.lowercase()) {
        "argon" -> "Gemini 4 Argon"
        "gemini" -> "Gemini Models"
        "claude_gpt" -> "Claude & GPT"
        else -> groupId.split("_", "-").joinToString(" ") { p ->
            p.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        }
    }

    /**
     * Streams a single Antigravity generation turn, returning accumulated text and any requested tool calls.
     */
    fun streamGenerateTurn(
        token: String,
        projectId: String,
        modelId: String,
        sessionId: String,
        contents: List<ContentPartDto>,
        deepThinking: Boolean,
        customSystemPrompt: String? = null,
        toolDeclarations: JsonArray? = null,
        onCallCreated: (Call) -> Unit = {},
        onThoughtChunk: (String) -> Unit,
        onTextChunk: (String) -> Unit,
        onCompleted: (StreamTurnResult) -> Unit,
        refreshTokenOn401: () -> String?,
        onError: (Int?, String) -> Unit
    ) {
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

        val baseSys = if (toolDeclarations != null && toolDeclarations.isNotEmpty()) {
            AGENT_SYSTEM_INSTRUCTION
        } else {
            CHAT_SYSTEM_INSTRUCTION
        }
        val sysText = if (customSystemPrompt.isNullOrBlank()) baseSys else "$baseSys\n\n$customSystemPrompt"

        val toolsList = if (toolDeclarations != null && toolDeclarations.isNotEmpty()) {
            listOf(ToolDeclarationWrapperDto(functionDeclarations = toolDeclarations))
        } else null

        val toolCfg = if (toolsList != null) {
            buildJsonObject {
                put("functionCallingConfig", buildJsonObject {
                    put("mode", JsonPrimitive("AUTO"))
                })
            }
        } else null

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
                    parts = listOf(PartDto(text = sysText))
                ),
                generationConfig = generationConfig,
                tools = toolsList,
                toolConfig = toolCfg
            )
        )

        val jsonBody = json.encodeToString(payload)
        val endpoints = listOf(ENDPOINT_DAILY, ENDPOINT_PROD)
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
                        val parsedMsg = parseApiErrorMessage(response.code, errBody)
                        val lower = parsedMsg.lowercase()
                        val shouldTryNext = idx < endpoints.lastIndex && (
                            response.code == 404 ||
                                response.code == 429 ||
                                response.code >= 500 ||
                                (response.code == 400 && (
                                    lower.contains("not supported") ||
                                        lower.contains("not found") ||
                                        lower.contains("unknown model") ||
                                        lower.contains("latest version")
                                    ))
                            )
                        if (!shouldTryNext) {
                            onError(response.code, parsedMsg)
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
                    val textAcc = StringBuilder()
                    val functionCallParts = mutableListOf<PartDto>()
                    var lastThoughtSignature: String? = null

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
                                        if (!part.thoughtSignature.isNullOrBlank()) {
                                            lastThoughtSignature = part.thoughtSignature
                                        }
                                        val isThought = part.thought == true
                                        val text = part.text
                                        if (!text.isNullOrEmpty()) {
                                            if (isThought) {
                                                onThoughtChunk(text)
                                            } else {
                                                textAcc.append(text)
                                                onTextChunk(text)
                                            }
                                        }
                                        if (part.functionCall != null) {
                                            val preserved = if (part.thoughtSignature.isNullOrBlank() && !lastThoughtSignature.isNullOrBlank()) {
                                                part.copy(thoughtSignature = lastThoughtSignature)
                                            } else {
                                                part
                                            }
                                            functionCallParts += preserved
                                        }
                                    }
                                }
                                chunk.activeUsage?.let { lastUsage = it }
                            } catch (e: Exception) {
                                Log.w(TAG, "SSE chunk parse skip: ${e.message}")
                            }
                        }
                    }

                    onCompleted(
                        StreamTurnResult(
                            assistantText = textAcc.toString(),
                            functionCallParts = functionCallParts,
                            usage = lastUsage,
                            durationMs = System.currentTimeMillis() - startTime
                        )
                    )
                    return
                }
            } catch (e: Exception) {
                if (callWasCancelled(e)) {
                    onCompleted(StreamTurnResult("", emptyList(), null, System.currentTimeMillis() - startTime))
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

    private fun parseApiErrorMessage(code: Int, rawBody: String): String {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return "HTTP $code"
        return try {
            val obj = JSONObject(trimmed)
            val errObj = obj.optJSONObject("error")
            val msg = errObj?.optString("message").orEmpty().ifBlank { obj.optString("message") }
            msg.ifBlank { trimmed.take(300) }
        } catch (_: Exception) {
            trimmed.take(300)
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

            val totalMins = (diffMs / (1000L * 60L)).toInt()
            val days = totalMins / (60 * 24)
            val hours = (totalMins % (60 * 24)) / 60
            val mins = totalMins % 60
            return when {
                days > 0 -> "Resets in ${days}d ${hours}h"
                hours > 0 -> "Resets in ${hours}h ${min(mins, 59)}m"
                else -> "Resets in ${mins}m"
            }
        } catch (_: Exception) {
            ""
        }
    }
}
