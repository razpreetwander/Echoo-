package com.echoo.app.api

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
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.URI
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.min

@Serializable
data class CloudCodeRequest(
    val project: String? = null,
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

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LoadCodeAssistResponse(
    @JsonNames("currentTier", "current_tier")
    val currentTier: TierDto? = null,
    @JsonNames("paidTier", "paid_tier")
    val paidTier: TierDto? = null,
    @JsonNames("cloudaicompanionProject", "cloudaicompanion_project", "projectId", "project")
    val cloudaicompanionProject: JsonElement? = null,
    @JsonNames("endpointUrl", "endpoint_url")
    val endpointUrl: String? = null,
    @JsonNames("allowedTiers", "allowed_tiers")
    val allowedTiers: List<TierDto>? = null,
    @JsonNames("ineligibleTiers", "ineligible_tiers")
    val ineligibleTiers: List<IneligibleTierDto>? = null,
    @JsonNames("projectValidationError", "project_validation_error")
    val projectValidationError: JsonElement? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class TierDto(
    val id: String? = null,
    val name: String? = null,
    @JsonNames("isDefault", "is_default")
    val isDefault: Boolean? = null
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class IneligibleTierDto(
    @JsonNames("tierId", "tier_id")
    val tierId: String? = null,
    @JsonNames("reasonCode", "reason_code")
    val reasonCode: String? = null,
    @JsonNames("reasonMessage", "reason_message")
    val reasonMessage: String? = null,
    @JsonNames("validationUrl", "validation_url")
    val validationUrl: String? = null,
    @JsonNames("validationUrlLinkText", "validation_url_link_text")
    val validationUrlLinkText: String? = null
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
    val description: String? = null,
    val model: String? = null,
    val recommended: Boolean? = null,
    @JsonNames("isInternal", "is_internal")
    val isInternal: Boolean? = null,
    @JsonNames("internalOnly", "internal_only")
    val internalOnly: Boolean? = null,
    val disabled: Boolean? = null,
    val authorized: Boolean? = null,
    val available: Boolean? = null,
    val enabled: Boolean? = null,
    val public: Boolean? = null,
    val visibility: String? = null,
    @JsonNames("supportsThinking", "supports_thinking")
    val supportsThinking: Boolean? = null,
    @JsonNames("thinkingLevel", "thinking_level")
    val thinkingLevel: JsonElement? = null,
    @JsonNames("modelProvider", "model_provider")
    val modelProvider: String? = null,
    @JsonNames("tagTitle", "tag_title")
    val tagTitle: String? = null,
    @JsonNames("maxTokens", "max_tokens")
    val maxTokens: Int? = null,
    @JsonNames("maxOutputTokens", "max_output_tokens")
    val maxOutputTokens: Int? = null,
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
    @JsonNames("groupId", "group_id", "displayName", "display_name")
    val groupId: String = "",
    val buckets: List<QuotaBucketDto> = emptyList()
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class QuotaBucketDto(
    @JsonNames("bucketId", "bucket_id")
    val bucketId: String? = null,
    @JsonNames("displayName", "display_name")
    val displayName: String? = null,
    val window: String? = null,
    @JsonNames("refreshWindowLabel", "refresh_window_label")
    val refreshWindowLabel: String? = null,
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
    val resetCountdown: String = "",
    val remainingPercentExact: Float = remainingFraction * 100f,
    val percentText: String = "",
    val windowLabel: String = ""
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
    val contextLimit: Int = 0,
    val groupId: String = "",
    val baseName: String = "",
    val tierLabel: String = "",
    val levelKey: String = "",
    val providerGroup: String = "",
    val requestModelId: String = ""
)

@Serializable
data class ModelsPayload(
    val schemaVersion: Int = 4,
    val models: List<AntigravityModelItem>,
    val defaultModelId: String = "",
    val quotaGroups: List<QuotaGroupItem> = emptyList(),
    val fetchedAtMs: Long,
    val aicodeScopeMissing: Boolean = false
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

data class OnboardingResult(
    val projectId: String,
    val tier: String,
    val endpointUrl: String,
    val validationUrl: String = "",
    val validationReason: String = ""
)

data class AccountVerificationResult(
    val verified: Boolean,
    val needsValidation: Boolean = false,
    val validationUrl: String = "",
    val reason: String = "",
    val message: String = ""
)

class HttpStatusException(
    val code: Int,
    override val message: String,
    val reason: String = "",
    val validationUrl: String = ""
) : Exception(message)

class AntigravityCloudCodeService(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .protocols(listOf(Protocol.HTTP_1_1))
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
        const val ENDPOINT_AICODE = "https://aicode.googleapis.com"
        const val DEFAULT_PROJECT_ID = ""
        const val ANTIGRAVITY_VERSION = "2.37.0"
        const val ANTIGRAVITY_CL = "1033035865"
        const val AICODE_GOOG_API_CLIENT = "gl-go/1.24.0"

        val USER_AGENT =
            "antigravity/hub/$ANTIGRAVITY_VERSION (aidev_client; os_type=darwin; arch=arm64; cl=$ANTIGRAVITY_CL)"

        private val BLOCKED_PROJECT_IDS = setOf(
            "rising-fact-p41fc",
            "default-cli-project",
            "outside-of-project",
            "agy-sobi-project"
        )

        private val VALIDATION_URL_REGEX = Regex(
            """https://(?:accounts\.google\.com|myaccount\.google\.com|support\.google\.com|g\.co)[^\s"'<>\\]+"""
        )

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

        if (modelId.contains("claude", ignoreCase = true)) {
            builder.add("anthropic-beta", "interleaved-thinking-2025-05-14")
        }
        return builder.build()
    }

    private fun getAICodeHeaders(token: String): Headers {
        return Headers.Builder()
            .add("Authorization", "Bearer $token")
            .add("User-Agent", USER_AGENT)
            .add("X-Goog-Api-Client", AICODE_GOOG_API_CLIENT)
            .build()
    }

    private fun isValidRealProjectId(id: String?): Boolean {
        val t = id?.trim().orEmpty()
        if (t.isBlank()) return false
        if (t.lowercase() in BLOCKED_PROJECT_IDS) return false
        return t.length in 6..30 && t.matches(Regex("^[a-z][a-z0-9-]{4,28}[a-z0-9]$"))
    }

    private fun validateDynamicEndpointUrl(raw: String?): String {
        val candidate = raw?.trim()?.trimEnd('/').orEmpty()
        if (candidate.isEmpty()) return ""
        return try {
            val uri = URI(candidate)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase().orEmpty()
            if (scheme == "https" && (host == "googleapis.com" || host.endsWith(".googleapis.com"))) {
                candidate
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    private fun orderedCloudEndpoints(preferredEndpoint: String?): List<String> {
        val validPreferred = validateDynamicEndpointUrl(preferredEndpoint)
        return buildList {
            if (validPreferred.isNotEmpty()) add(validPreferred)
            add(ENDPOINT_DAILY)
            add(ENDPOINT_PROD)
        }.distinct()
    }

    suspend fun loadCodeAssist(token: String): Result<Pair<String, String>> {
        return loadAndOnboard(token).map { it.projectId to it.tier }
    }

    suspend fun loadAndOnboard(token: String, hintProjectId: String = ""): Result<OnboardingResult> =
        withContext(Dispatchers.IO) {
            val endpoints = listOf(ENDPOINT_DAILY, ENDPOINT_PROD)
            var lastErr: Exception? = null
            var resolvedProjectId = ""
            var resolvedTier = ""
            var resolvedEndpoint = ENDPOINT_DAILY
            var paidTier = ""
            var currentTier = ""
            var validationUrl = ""
            var validationReason = ""

            // Pass 1: Discover project & eligibility on daily-cloudcode-pa (CLIProxyAPI doLoadCodeAssist)
            var loaded = false
            for (endpoint in endpoints) {
                try {
                    val reqJson = JSONObject().apply {
                        put("metadata", JSONObject().apply { put("ideType", "ANTIGRAVITY") })
                        put("mode", "FULL_ELIGIBILITY_CHECK")
                        if (isValidRealProjectId(hintProjectId)) {
                            put("cloudaicompanionProject", hintProjectId.trim())
                        }
                    }.toString()

                    val request = Request.Builder()
                        .url("$endpoint/v1internal:loadCodeAssist")
                        .headers(getBaseHeaders(token))
                        .post(reqJson.toRequestBody("application/json".toMediaType()))
                        .build()

                    client.newCall(request).execute().use { response ->
                        val text = response.body?.string().orEmpty()
                        if (response.code == 401) {
                            return@withContext Result.failure(HttpStatusException(401, "Session expired (401)"))
                        }
                        if (!response.isSuccessful) {
                            val err = parseApiError(response.code, text)
                            lastErr = err
                            if (err.reason == "VALIDATION_REQUIRED" || response.code == 403) {
                                return@withContext Result.failure(err)
                            }
                            return@use
                        }
                        checkInBandError(text)?.let { inBand ->
                            lastErr = inBand
                            if (inBand.reason == "VALIDATION_REQUIRED") {
                                return@withContext Result.failure(inBand)
                            }
                            return@use
                        }

                        val parsed = json.decodeFromString<LoadCodeAssistResponse>(text)
                        val dynEp = validateDynamicEndpointUrl(parsed.endpointUrl)
                        if (dynEp.isNotEmpty()) resolvedEndpoint = dynEp

                        resolvedProjectId = extractProjectId(parsed.cloudaicompanionProject)
                        paidTier = parsed.paidTier?.id?.trim().orEmpty()
                        currentTier = parsed.currentTier?.id?.trim().orEmpty()
                        val defaultAllowedTier = parsed.allowedTiers.orEmpty()
                            .firstOrNull { it.isDefault == true && !it.id.isNullOrBlank() }
                            ?.id?.trim().orEmpty()
                        resolvedTier = paidTier.ifBlank { currentTier }.ifBlank { defaultAllowedTier }.ifBlank { "free-tier" }

                        val ineligible = parsed.ineligibleTiers.orEmpty()
                        val valTier = ineligible.firstOrNull {
                            !it.validationUrl.isNullOrBlank() ||
                                it.reasonCode.equals("VALIDATION_REQUIRED", ignoreCase = true)
                        }
                        if (valTier != null) {
                            validationReason = valTier.reasonCode?.trim().orEmpty().ifBlank { "VALIDATION_REQUIRED" }
                            validationUrl = valTier.validationUrl?.trim().orEmpty()
                            if (validationUrl.isBlank()) {
                                validationUrl = extractValidationUrlFromText(text)
                            }
                        }

                        loaded = true
                    }
                    if (loaded) break
                } catch (e: Exception) {
                    lastErr = e
                    Log.w(TAG, "loadCodeAssist error on $endpoint: ${e.message}")
                }
            }

            if (!loaded) {
                return@withContext Result.failure(lastErr ?: Exception("CloudCode loadCodeAssist failed"))
            }

            // Step 2: If no project assigned yet, invoke POST /v1internal:onboardUser and poll LRO
            if (resolvedProjectId.isBlank()) {
                val onboardRes = onboardUserSync(token, resolvedTier.ifBlank { "free-tier" }, resolvedEndpoint)
                onboardRes.onSuccess { pid ->
                    if (pid.isNotBlank()) resolvedProjectId = pid
                }.onFailure { err ->
                    Log.w(TAG, "onboardUser warning: ${err.message}")
                    if (err is HttpStatusException && err.reason == "VALIDATION_REQUIRED") {
                        return@withContext Result.failure(err)
                    }
                }
            }

            // Step 3: Second-pass lookup with bound cloudaicompanionProject to fetch paidTier
            if (resolvedProjectId.isNotBlank() && paidTier.isBlank()) {
                try {
                    val reqJson = JSONObject().apply {
                        put("metadata", JSONObject().apply { put("ideType", "ANTIGRAVITY") })
                        put("mode", "FULL_ELIGIBILITY_CHECK")
                        put("cloudaicompanionProject", resolvedProjectId)
                    }.toString()
                    val request = Request.Builder()
                        .url("$ENDPOINT_DAILY/v1internal:loadCodeAssist")
                        .headers(getBaseHeaders(token))
                        .post(reqJson.toRequestBody("application/json".toMediaType()))
                        .build()
                    client.newCall(request).execute().use { response ->
                        if (response.isSuccessful) {
                            val text = response.body?.string().orEmpty()
                            if (text.isNotBlank() && checkInBandError(text) == null) {
                                val second = json.decodeFromString<LoadCodeAssistResponse>(text)
                                val dynEp = validateDynamicEndpointUrl(second.endpointUrl)
                                if (dynEp.isNotEmpty()) resolvedEndpoint = dynEp
                                val secondProj = extractProjectId(second.cloudaicompanionProject)
                                if (secondProj.isNotBlank()) resolvedProjectId = secondProj
                                val secondPaid = second.paidTier?.id?.trim().orEmpty()
                                val secondCur = second.currentTier?.id?.trim().orEmpty()
                                if (secondPaid.isNotBlank()) {
                                    resolvedTier = secondPaid
                                } else if (secondCur.isNotBlank() && resolvedTier == "free-tier") {
                                    resolvedTier = secondCur
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "loadCodeAssist second-pass skipped: ${e.message}")
                }
            }

            Result.success(
                OnboardingResult(
                    projectId = resolvedProjectId,
                    tier = resolvedTier.ifBlank { "free-tier" },
                    endpointUrl = resolvedEndpoint,
                    validationUrl = validationUrl,
                    validationReason = validationReason
                )
            )
        }

    private fun extractProjectId(el: JsonElement?): String {
        val raw = when (el) {
            is JsonObject -> el["id"]?.jsonPrimitive?.content
            else -> runCatching { el?.jsonPrimitive?.content }.getOrNull()
        }?.trim().orEmpty()
        return if (isValidRealProjectId(raw)) raw else ""
    }

    private fun onboardUserSync(token: String, tierId: String, preferredEndpoint: String): Result<String> {
        val bodyStr = JSONObject().apply {
            put("tierId", tierId)
            put("metadata", JSONObject().apply { put("ideType", "ANTIGRAVITY") })
        }.toString()

        val bases = buildList {
            val validDyn = validateDynamicEndpointUrl(preferredEndpoint)
            if (validDyn.isNotEmpty()) add(validDyn)
            add(ENDPOINT_DAILY)
            add(ENDPOINT_PROD)
        }.distinct()

        var lastErr: Exception? = null
        for (base in bases) {
            try {
                val request = Request.Builder()
                    .url("$base/v1internal:onboardUser")
                    .headers(getBaseHeaders(token))
                    .post(bodyStr.toRequestBody("application/json".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        val err = parseApiError(response.code, text)
                        lastErr = err
                        if (response.code == 404 || response.code == 405 || response.code == 501) {
                            return@use
                        }
                        return Result.failure(err)
                    }
                    checkInBandError(text)?.let { inBand ->
                        return Result.failure(inBand)
                    }
                    val obj = JSONObject(text)
                    if (obj.optBoolean("done", false)) {
                        val pid = parseCompletedOnboardProjectId(obj)
                        return if (pid.isNotBlank()) Result.success(pid) else Result.success("")
                    }
                    val opName = obj.optString("name").trim()
                        .removePrefix("/")
                        .removePrefix("v1internal/")
                    if (opName.isBlank()) {
                        return Result.success("")
                    }
                    for (attempt in 1..15) {
                        Thread.sleep(1200L)
                        val pollReq = Request.Builder()
                            .url("$base/v1internal/$opName")
                            .headers(getBaseHeaders(token))
                            .get()
                            .build()
                        client.newCall(pollReq).execute().use { pollResp ->
                            val pollText = pollResp.body?.string().orEmpty()
                            if (!pollResp.isSuccessful) {
                                lastErr = parseApiError(pollResp.code, pollText)
                                return Result.failure(lastErr!!)
                            }
                            checkInBandError(pollText)?.let { inBand ->
                                return Result.failure(inBand)
                            }
                            val pollObj = JSONObject(pollText)
                            if (pollObj.optBoolean("done", false)) {
                                val pid = parseCompletedOnboardProjectId(pollObj)
                                return Result.success(pid)
                            }
                        }
                    }
                    return Result.failure(Exception("Onboarding timed out waiting for project activation"))
                }
            } catch (e: Exception) {
                lastErr = e
                Log.w(TAG, "onboardUser error on $base: ${e.message}")
            }
        }
        return Result.failure(lastErr ?: Exception("Onboarding failed"))
    }

    private fun parseCompletedOnboardProjectId(opObj: JSONObject): String {
        val respObj = opObj.optJSONObject("response") ?: return ""
        val keys = listOf("cloudaicompanionProject", "cloudaicompanion_project", "projectId", "project")
        for (k in keys) {
            val v = respObj.opt(k) ?: continue
            val candidate = when (v) {
                is String -> v.trim()
                is JSONObject -> v.optString("id").trim()
                else -> ""
            }
            if (isValidRealProjectId(candidate)) return candidate
        }
        return ""
    }

    private data class AICodeConfigEntry(
        val modelId: String,
        val baseModelId: String,
        val displayName: String,
        val description: String,
        val clientEnum: String,
        val thinkingLevels: List<String>,
        val maxTokens: Int,
        val isAgentSurface: Boolean
    )

    private data class AICodeConfigResult(
        val modelsById: Map<String, AICodeConfigEntry> = emptyMap(),
        val orderedIds: List<String> = emptyList(),
        val scopeMissing: Boolean = false
    )

    private data class QuotaSyncResult(
        val groups: List<QuotaGroupItem> = emptyList(),
        val modelQuotasById: Map<String, QuotaBucketItem> = emptyMap(),
        val scopeMissing: Boolean = false
    )

    private fun retrieveQuotaSummarySync(
        token: String,
        projectId: String?,
        endpointUrl: String?
    ): QuotaSyncResult {
        var scopeMissing = false
        var bestResult = QuotaSyncResult()

        fun isBetterQuota(cand: QuotaSyncResult, cur: QuotaSyncResult): Boolean {
            if (cand.groups.isEmpty() && cand.modelQuotasById.isEmpty()) return false
            if (cur.groups.isEmpty()) return true
            val candMin = cand.groups.minOfOrNull { it.remainingPercent ?: 100 } ?: 100
            val curMin = cur.groups.minOfOrNull { it.remainingPercent ?: 100 } ?: 100
            if (candMin < curMin) return true
            return cand.groups.size > cur.groups.size && candMin <= curMin
        }

        // 1. Primary source: GET https://aicode.googleapis.com/v1alpha:fetchQuotaStatus
        try {
            val request = Request.Builder()
                .url("$ENDPOINT_AICODE/v1alpha:fetchQuotaStatus")
                .headers(getAICodeHeaders(token))
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val err = parseApiError(response.code, text)
                    if (err.reason.contains("SCOPE", ignoreCase = true) ||
                        text.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT", ignoreCase = true)
                    ) {
                        scopeMissing = true
                    }
                    Log.w(TAG, "aicode fetchQuotaStatus HTTP ${response.code}: ${err.message}")
                } else if (text.isNotBlank()) {
                    checkInBandError(text)?.let { inBand ->
                        if (inBand.reason.contains("SCOPE", ignoreCase = true)) scopeMissing = true
                    } ?: run {
                        val parsed = parseAICodeQuotaStatusJson(text)
                        if (isBetterQuota(parsed, bestResult)) bestResult = parsed
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "aicode fetchQuotaStatus failed: ${e.message}")
        }

        // 2. Also query POST /v1internal:retrieveUserQuotaSummary when groups are empty or all 100%
        val needsV1InternalCheck = bestResult.groups.isEmpty() ||
            bestResult.groups.all { (it.remainingPercent ?: 100) >= 100 }
        if (needsV1InternalCheck) {
            val proj = projectId?.trim().orEmpty()
            val bodyJson = if (isValidRealProjectId(proj)) """{"project":"$proj"}""" else "{}"
            for (endpoint in orderedCloudEndpoints(endpointUrl)) {
                try {
                    val request = Request.Builder()
                        .url("$endpoint/v1internal:retrieveUserQuotaSummary")
                        .headers(getBaseHeaders(token))
                        .post(bodyJson.toRequestBody("application/json".toMediaType()))
                        .build()

                    client.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) return@use
                        val text = response.body?.string().orEmpty()
                        if (text.isBlank() || checkInBandError(text) != null) return@use
                        val parsed = parseAICodeQuotaStatusJson(text)
                        if (isBetterQuota(parsed, bestResult)) {
                            bestResult = parsed
                        }
                    }
                    if (bestResult.groups.isNotEmpty() && bestResult.groups.any { (it.remainingPercent ?: 100) < 100 }) {
                        break
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "retrieveUserQuotaSummary failed on $endpoint: ${e.message}")
                }
            }
        }

        return bestResult.copy(scopeMissing = scopeMissing)
    }

    private fun parseAICodeQuotaStatusJson(raw: String): QuotaSyncResult {
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return QuotaSyncResult()
        val respObj = obj.optJSONObject("response")
        val rawGroups = obj.optJSONObject("quotaSummary")?.optJSONArray("groups")
            ?: obj.optJSONObject("quota_summary")?.optJSONArray("groups")
            ?: respObj?.optJSONObject("quotaSummary")?.optJSONArray("groups")
            ?: respObj?.optJSONObject("quota_summary")?.optJSONArray("groups")
            ?: respObj?.optJSONArray("groups")
            ?: obj.optJSONArray("groups")

        val groupItems = mutableListOf<QuotaGroupItem>()
        if (rawGroups != null) {
            for (i in 0 until rawGroups.length()) {
                val gObj = rawGroups.optJSONObject(i) ?: continue
                val rawTitle = gObj.optString("displayName")
                    .ifBlank { gObj.optString("display_name") }
                    .ifBlank { gObj.optString("groupId") }
                    .ifBlank { gObj.optString("group_id") }
                    .ifBlank { "Antigravity" }
                val bucketsArr = gObj.optJSONArray("buckets") ?: continue
                var fiveHour: QuotaBucketItem? = null
                var weekly: QuotaBucketItem? = null
                for (j in 0 until bucketsArr.length()) {
                    val bObj = bucketsArr.optJSONObject(j) ?: continue
                    val reset = bObj.optString("resetTime").ifBlank { bObj.optString("reset_time") }.ifBlank { null }
                    val hasFrac = bObj.has("remainingFraction") || bObj.has("remaining_fraction")
                    val fracVal = when {
                        bObj.has("remainingFraction") && !bObj.isNull("remainingFraction") ->
                            bObj.optDouble("remainingFraction", Double.NaN).toFloat()
                        bObj.has("remaining_fraction") && !bObj.isNull("remaining_fraction") ->
                            bObj.optDouble("remaining_fraction", Double.NaN).toFloat()
                        !reset.isNullOrBlank() && hasFrac -> 0f
                        !reset.isNullOrBlank() -> 0f
                        else -> Float.NaN
                    }
                    if (fracVal.isNaN()) continue
                    val winRaw = bObj.optString("refreshWindowLabel")
                        .ifBlank { bObj.optString("refresh_window_label") }
                        .ifBlank { bObj.optString("window") }
                        .ifBlank { bObj.optString("displayName") }
                        .ifBlank { bObj.optString("display_name") }
                        .ifBlank { bObj.optString("bucketId") }
                        .ifBlank { bObj.optString("bucket_id") }
                    val item = buildQuotaBucketItem(winRaw, fracVal, reset)
                    if (item.window == "5h" && fiveHour == null) fiveHour = item
                    else if (item.window == "weekly" && weekly == null) weekly = item
                    else if (fiveHour == null) fiveHour = item
                    else if (weekly == null) weekly = item
                }
                if (fiveHour != null || weekly != null) {
                    val eff = listOfNotNull(fiveHour?.remainingPercent, weekly?.remainingPercent).minOrNull()
                    groupItems += QuotaGroupItem(
                        groupId = normalizeQuotaGroupKey(rawTitle),
                        label = formatQuotaGroupLabel(rawTitle),
                        fiveHour = fiveHour,
                        weekly = weekly,
                        remainingPercent = eff
                    )
                }
            }
        }

        val modelQuotas = LinkedHashMap<String, QuotaBucketItem>()
        val topBuckets = obj.optJSONArray("buckets") ?: respObj?.optJSONArray("buckets")
        if (topBuckets != null) {
            for (i in 0 until topBuckets.length()) {
                val b = topBuckets.optJSONObject(i) ?: continue
                val mObj = b.optJSONObject("model")
                val mid = (mObj?.optString("modelId")?.ifBlank { mObj.optString("model_id") }
                    ?: b.optString("modelId").ifBlank { b.optString("model_id") }).trim().lowercase()
                val reset = b.optString("resetTime").ifBlank { b.optString("reset_time") }.ifBlank { null }
                val frac = when {
                    b.has("remainingFraction") && !b.isNull("remainingFraction") ->
                        b.optDouble("remainingFraction", Double.NaN).toFloat()
                    b.has("remaining_fraction") && !b.isNull("remaining_fraction") ->
                        b.optDouble("remaining_fraction", Double.NaN).toFloat()
                    !reset.isNullOrBlank() -> 0f
                    else -> Float.NaN
                }
                if (frac.isNaN()) continue
                val winLbl = b.optString("refreshWindowLabel")
                    .ifBlank { b.optString("window") }
                    .ifBlank { "5h" }
                val item = buildQuotaBucketItem(winLbl, frac, reset)
                if (mid.isNotEmpty()) {
                    modelQuotas[mid] = item
                    val stem = stripThinkingSuffix(mid)
                    if (stem.isNotEmpty() && stem !in modelQuotas) {
                        modelQuotas[stem] = item
                    }
                }
            }
            if (groupItems.isEmpty() && modelQuotas.isNotEmpty()) {
                val byFam = modelQuotas.entries.groupBy { (k, _) ->
                    if (k.contains("claude") || k.contains("gpt") || k.contains("opus") || k.contains("sonnet")) "claude_gpt" else "gemini"
                }
                for ((gKey, entries) in byFam) {
                    val minItem = entries.minByOrNull { it.value.remainingFraction }?.value ?: continue
                    groupItems += QuotaGroupItem(
                        groupId = gKey,
                        label = formatQuotaGroupLabel(gKey),
                        fiveHour = if (minItem.window == "weekly") null else minItem,
                        weekly = if (minItem.window == "weekly") minItem else null,
                        remainingPercent = minItem.remainingPercent
                    )
                }
            }
        }

        return QuotaSyncResult(groups = groupItems, modelQuotasById = modelQuotas)
    }

    private fun buildQuotaBucketItem(winRaw: String?, frac: Float, reset: String?): QuotaBucketItem {
        val clamped = frac.coerceIn(0f, 1f)
        val exactPct = clamped * 100f
        val intPct = Math.round(exactPct).coerceIn(0, 100)
        val lower = winRaw?.trim()?.lowercase().orEmpty()
        val normalizedWin = when {
            lower.contains("5h") || lower.contains("five") || lower.contains("5 hour") -> "5h"
            lower.contains("7d") || lower.contains("week") || lower.contains("seven") -> "weekly"
            lower.endsWith("_5h") -> "5h"
            lower.endsWith("_weekly") || lower.endsWith("_7d") -> "weekly"
            else -> lower.ifBlank { "5h" }
        }
        val shortLbl = if (normalizedWin == "weekly") "7d" else if (normalizedWin == "5h") "5h" else normalizedWin
        return QuotaBucketItem(
            window = normalizedWin,
            remainingPercent = intPct,
            remainingFraction = clamped,
            resetTime = reset,
            resetCountdown = formatResetCountdown(reset, compact = true),
            remainingPercentExact = exactPct,
            percentText = formatPercentText(clamped),
            windowLabel = shortLbl
        )
    }

    private fun fetchAICodeConfigSync(token: String): AICodeConfigResult {
        try {
            val request = Request.Builder()
                .url("$ENDPOINT_AICODE/v1alpha:fetchConfig")
                .headers(getAICodeHeaders(token))
                .get()
                .build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val missing = response.code == 403 &&
                        text.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT", ignoreCase = true)
                    Log.w(TAG, "aicode fetchConfig HTTP ${response.code}")
                    return AICodeConfigResult(scopeMissing = missing)
                }
                if (text.isBlank()) return AICodeConfigResult()
                checkInBandError(text)?.let { inBand ->
                    return AICodeConfigResult(scopeMissing = inBand.reason.contains("SCOPE", ignoreCase = true))
                }
                val top = JSONObject(text)
                val agentExpNames = LinkedHashSet<String>()
                val surfaceObj = top.optJSONObject("agySurfaceConfig") ?: top.optJSONObject("agy_surface_config")
                val agentGrp = surfaceObj?.optJSONObject("agentExperiences") ?: surfaceObj?.optJSONObject("agent_experiences")
                if (agentGrp != null) {
                    val defExp = agentGrp.optString("defaultExperience").ifBlank { agentGrp.optString("default_experience") }.trim()
                    if (defExp.isNotEmpty()) agentExpNames.add(defExp)
                    val expNames = agentGrp.optJSONArray("experienceNames") ?: agentGrp.optJSONArray("experience_names")
                    if (expNames != null) {
                        for (i in 0 until expNames.length()) {
                            expNames.optString(i).trim().takeIf { it.isNotEmpty() }?.let { agentExpNames.add(it) }
                        }
                    }
                }

                val entries = LinkedHashMap<String, AICodeConfigEntry>()
                val order = mutableListOf<String>()

                fun addParsedModel(mObj: JSONObject?, expDisabled: Boolean, isAgentExp: Boolean) {
                    if (mObj == null) return
                    if (expDisabled || isUnavailableJsonModel(mObj)) return
                    var mid = mObj.optString("modelId")
                        .ifBlank { mObj.optString("model_id") }
                        .ifBlank { mObj.optString("modelName").removePrefix("models/") }
                        .ifBlank { mObj.optString("model_name").removePrefix("models/") }
                        .ifBlank { mObj.optString("name").removePrefix("models/") }
                        .trim().lowercase()
                    if (mid.isEmpty() || mid.startsWith("model_internal")) return
                    val disp = mObj.optString("displayName").ifBlank { mObj.optString("display_name") }.trim()
                    val baseId = mObj.optString("baseModelId").ifBlank { mObj.optString("base_model_id") }.trim().lowercase()
                    val desc = mObj.optString("description").trim()
                    val clientEnum = mObj.optString("clientModelEnumName").ifBlank { mObj.optString("client_model_enum_name") }.trim()
                    val inLim = mObj.optInt("inputTokenLimit", mObj.optInt("input_token_limit", 0))
                    val lvlsArr = mObj.optJSONArray("supportedThinkingLevels") ?: mObj.optJSONArray("supported_thinking_levels")
                    val lvls = mutableListOf<String>()
                    if (lvlsArr != null) {
                        for (k in 0 until lvlsArr.length()) {
                            val norm = normalizeThinkingLevelAny(lvlsArr.opt(k))
                            if (norm.isNotEmpty() && norm !in lvls) lvls.add(norm)
                        }
                    }
                    val entry = AICodeConfigEntry(
                        modelId = mid,
                        baseModelId = baseId,
                        displayName = disp,
                        description = desc,
                        clientEnum = clientEnum,
                        thinkingLevels = lvls,
                        maxTokens = inLim,
                        isAgentSurface = isAgentExp
                    )
                    if (mid !in entries) order.add(mid)
                    val prev = entries[mid]
                    entries[mid] = if (prev == null) entry else entry.copy(
                        displayName = entry.displayName.ifBlank { prev.displayName },
                        baseModelId = entry.baseModelId.ifBlank { prev.baseModelId },
                        description = entry.description.ifBlank { prev.description },
                        thinkingLevels = if (entry.thinkingLevels.isNotEmpty()) entry.thinkingLevels else prev.thinkingLevels,
                        maxTokens = if (entry.maxTokens > 0) entry.maxTokens else prev.maxTokens,
                        isAgentSurface = entry.isAgentSurface || prev.isAgentSurface
                    )
                }

                val expsArr = top.optJSONArray("availableExperiences") ?: top.optJSONArray("available_experiences")
                if (expsArr != null) {
                    for (i in 0 until expsArr.length()) {
                        val eObj = expsArr.optJSONObject(i) ?: continue
                        val expName = eObj.optString("name").trim()
                        val sc = eObj.optJSONObject("surfaceConfig") ?: eObj.optJSONObject("surface_config")
                        val expDisabled = eObj.optBoolean("disabled", false) ||
                            (sc?.optBoolean("disabled", false) == true)
                        val isAgent = agentExpNames.isEmpty() || expName in agentExpNames
                        addParsedModel(eObj.optJSONObject("model"), expDisabled, isAgent)
                    }
                }

                val availArr = top.optJSONArray("availableModels") ?: top.optJSONArray("available_models")
                if (availArr != null) {
                    for (i in 0 until availArr.length()) {
                        addParsedModel(availArr.optJSONObject(i), expDisabled = false, isAgentExp = true)
                    }
                }

                return AICodeConfigResult(modelsById = entries, orderedIds = order)
            }
        } catch (e: Exception) {
            Log.w(TAG, "aicode fetchConfig failed: ${e.message}")
        }
        return AICodeConfigResult()
    }

    private fun isUnavailableJsonModel(node: JSONObject): Boolean {
        for (k in listOf("disabled", "isInternal", "is_internal", "internal", "internalOnly", "internal_only")) {
            if (node.optBoolean(k, false)) return true
        }
        for (k in listOf("authorized", "available", "enabled", "isEnabled", "is_enabled", "public", "isPublic", "is_public")) {
            if (node.has(k) && !node.isNull(k) && !node.optBoolean(k, true)) return true
        }
        val vis = node.optString("visibility").trim().uppercase()
        if (vis.isNotEmpty() && vis != "PUBLIC" && vis != "AUTHORIZED") return true
        return false
    }

    suspend fun fetchAvailableModels(
        token: String,
        projectId: String?,
        endpointUrl: String? = null
    ): Result<ModelsPayload> = withContext(Dispatchers.IO) {
        val proj = projectId?.trim().orEmpty()
        val endpoints = orderedCloudEndpoints(endpointUrl)
        var lastError: Exception? = null

        val quotaResult = retrieveQuotaSummarySync(token, proj, endpointUrl)
        val realQuotaGroups = quotaResult.groups
        val aiCodeCfg = fetchAICodeConfigSync(token)
        val aicodeScopeMissing = quotaResult.scopeMissing || aiCodeCfg.scopeMissing

        val reqBodyStr = if (isValidRealProjectId(proj)) """{"project":"$proj"}""" else "{}"

        var v1InternalParsed: FetchAvailableModelsResponse? = null
        for (endpoint in endpoints) {
            try {
                val request = Request.Builder()
                    .url("$endpoint/v1internal:fetchAvailableModels")
                    .headers(getBaseHeaders(token))
                    .post(reqBodyStr.toRequestBody("application/json".toMediaType()))
                    .build()

                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (response.code == 401) {
                        return@withContext Result.failure(HttpStatusException(401, "Session expired (401)"))
                    }
                    if (!response.isSuccessful) {
                        val err = parseApiError(response.code, text)
                        lastError = err
                        if (err.reason == "VALIDATION_REQUIRED") {
                            return@withContext Result.failure(err)
                        }
                        return@use
                    }
                    checkInBandError(text)?.let { inBand ->
                        lastError = inBand
                        if (inBand.reason == "VALIDATION_REQUIRED") {
                            return@withContext Result.failure(inBand)
                        }
                        return@use
                    }
                    v1InternalParsed = json.decodeFromString<FetchAvailableModelsResponse>(text)
                }
                if (v1InternalParsed != null) break
            } catch (e: Exception) {
                lastError = e
                Log.w(TAG, "fetchAvailableModels error on $endpoint: ${e.message}")
            }
        }

        if (v1InternalParsed == null && aiCodeCfg.modelsById.isEmpty()) {
            return@withContext Result.failure(lastError ?: Exception("Failed to fetch Antigravity models"))
        }

        val parsed = v1InternalParsed ?: FetchAvailableModelsResponse()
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

        fun isDetailEligible(id: String, detail: ModelDetailDto): Boolean {
            if (id.isBlank()) return false
            if (id in deprecatedIds) return false
            if (detail.disabled == true || detail.isInternal == true || detail.internalOnly == true) return false
            if (detail.authorized == false || detail.available == false || detail.enabled == false || detail.public == false) return false
            val vis = detail.visibility?.trim()?.uppercase().orEmpty()
            if (vis.isNotEmpty() && vis != "PUBLIC" && vis != "AUTHORIZED") return false
            if (id.startsWith("MODEL_INTERNAL", ignoreCase = true)) return false
            if (detail.displayName.isNullOrBlank()) return false
            return true
        }

        val mergedMap = LinkedHashMap<String, ModelDetailDto>()
        // 1. Add sorted agent models first
        for (id in sortedIds) {
            val d = parsed.models[id] ?: continue
            if (isDetailEligible(id, d)) mergedMap[id] = d
        }
        // 2. Append any eligible models present in `models` map (e.g. grouped/thinking variants or newly unlocked models)
        for ((id, d) in parsed.models) {
            if (id !in mergedMap && isDetailEligible(id, d)) {
                mergedMap[id] = d
            }
        }
        // 3. Merge/synthesize entries from AICode v1alpha:fetchConfig (e.g. Gemini 4 Hydrogen / Carbon)
        for (cfgId in aiCodeCfg.orderedIds) {
            val cfg = aiCodeCfg.modelsById[cfgId] ?: continue
            if (!cfg.isAgentSurface && mergedMap.isNotEmpty()) continue
            val levels = cfg.thinkingLevels
            if (levels.size > 1) {
                val stem = cfg.baseModelId.ifBlank { stripThinkingSuffix(cfgId) }
                for (lvl in levels) {
                    val varId = "$stem-$lvl"
                    if (varId in mergedMap) {
                        val existing = mergedMap[varId]!!
                        mergedMap[varId] = existing.copy(
                            displayName = existing.displayName?.takeIf { it.isNotBlank() }
                                ?: "${cfg.displayName.ifBlank { formatModelName(stem) }} (${prettyTierLabel(lvl)})",
                            description = existing.description ?: cfg.description.ifBlank { null },
                            maxTokens = existing.maxTokens ?: cfg.maxTokens.takeIf { it > 0 },
                            supportsThinking = true
                        )
                    } else if (parsed.models[varId]?.let { isDetailEligible(varId, it) } == true) {
                        mergedMap[varId] = parsed.models[varId]!!
                    } else if (cfgId == stem || varId == cfgId || !parsed.models.containsKey(stem)) {
                        // Expose clean tier variant routed via base requestModelId if upstream uses base + thinkingLevel
                        val reqTarget = if (parsed.models.containsKey(cfgId)) cfgId else stem
                        mergedMap[varId] = ModelDetailDto(
                            displayName = "${cfg.displayName.ifBlank { formatModelName(stem) }} (${prettyTierLabel(lvl)})",
                            description = cfg.description.ifBlank { null },
                            model = reqTarget,
                            supportsThinking = true,
                            thinkingLevel = JsonPrimitive(lvl),
                            maxTokens = cfg.maxTokens.takeIf { it > 0 }
                        )
                    }
                }
            } else if (cfgId !in mergedMap) {
                val existingFromV1 = parsed.models[cfgId]?.takeIf { isDetailEligible(cfgId, it) }
                mergedMap[cfgId] = existingFromV1 ?: ModelDetailDto(
                    displayName = cfg.displayName.ifBlank { formatModelName(cfgId) },
                    description = cfg.description.ifBlank { null },
                    model = cfgId,
                    supportsThinking = levels.isNotEmpty(),
                    maxTokens = cfg.maxTokens.takeIf { it > 0 }
                )
            }
        }

        val items = mergedMap.entries.map { (modelId, detail) ->
            var displayName = detail.displayName?.trim()?.takeIf { it.isNotBlank() } ?: formatModelName(modelId)
            var matchedGroupId = ""
            var matchedGroupBaseName = ""
            var matchedLevelKey = ""

            for ((gKey, vList) in groupedVariants) {
                val matchLvl = vList.supportedThinkingLevels.firstOrNull { lvl ->
                    val suf = lvl.thinkingSuffix?.trim()?.lowercase().orEmpty()
                    suf.isNotEmpty() && (modelId.equals("$gKey-$suf", ignoreCase = true))
                }
                if (matchLvl != null) {
                    matchedGroupId = gKey
                    matchedGroupBaseName = vList.displayName?.trim().orEmpty()
                    matchedLevelKey = normalizeThinkingLevelAny(matchLvl.thinkingSuffix)
                    if (matchedGroupBaseName.isNotEmpty()) {
                        val lvlName = matchLvl.thinkingDisplayName?.takeIf { it.isNotBlank() }
                            ?: prettyTierLabel(matchedLevelKey)
                        val full = "$matchedGroupBaseName ($lvlName)"
                        if (displayName == matchedGroupBaseName || displayName.equals(modelId, ignoreCase = true)) {
                            displayName = full
                        }
                    }
                    break
                }
            }

            if (matchedLevelKey.isEmpty()) {
                matchedLevelKey = normalizeThinkingLevelAny(extractJsonPrimitiveString(detail.thinkingLevel))
            }
            if (matchedLevelKey.isEmpty()) {
                matchedLevelKey = inferThinkingLevelFromIdOrName(modelId, displayName)
            }

            val resolvedGroupId = matchedGroupId.ifBlank {
                aiCodeCfg.modelsById[modelId.lowercase()]?.baseModelId?.takeIf { it.isNotBlank() }
                    ?: stripThinkingSuffix(modelId)
            }
            val resolvedBaseName = matchedGroupBaseName.ifBlank {
                aiCodeCfg.modelsById[modelId.lowercase()]?.displayName?.takeIf { it.isNotBlank() }?.let { stripTierFromName(it) }
                    ?: stripTierFromName(displayName)
            }
            val resolvedTierLabel = prettyTierLabel(matchedLevelKey)

            val lowerId = modelId.lowercase()
            val lowerName = displayName.lowercase()
            val family = when {
                lowerId.contains("hydrogen") || lowerName.contains("hydrogen") -> "HYDROGEN"
                lowerId.contains("carbon") || lowerName.contains("carbon") -> "CARBON"
                lowerId.contains("argon") || lowerName.contains("argon") -> "ARGON"
                lowerId.contains("claude") || lowerName.contains("claude") ||
                    lowerId.contains("gpt") || lowerName.contains("gpt") ||
                    lowerId.contains("opus") || lowerId.contains("sonnet") -> "CLAUDE"
                else -> "GEMINI"
            }
            val providerGroup = if (family == "CLAUDE") "CLAUDE & PARTNER" else "GEMINI MODELS"
            val qGroup = findMatchingQuotaGroup(realQuotaGroups, quotaResult.modelQuotasById, modelId, family)
            val directModelBucket = quotaResult.modelQuotasById[lowerId]

            val supportsThinking = detail.supportsThinking ?: (
                matchedLevelKey.isNotEmpty() ||
                    lowerId.contains("thinking") ||
                    lowerId.contains("argon") ||
                    lowerId.contains("hydrogen") ||
                    lowerId.contains("carbon") ||
                    lowerId.contains("gemini-4") ||
                    lowerId.contains("gemini-3") ||
                    lowerId.contains("gemini-2.5") ||
                    lowerId.contains("flash") ||
                    lowerId.contains("pro") ||
                    lowerId.contains("claude")
                )

            val detailReset = detail.quotaInfo?.resetTime
            val detailFrac = detail.quotaInfo?.remainingFraction ?: if (!detailReset.isNullOrBlank()) 0f else null
            val chosenBucket = directModelBucket ?: qGroup?.fiveHour ?: qGroup?.weekly

            val effectiveFrac = chosenBucket?.remainingFraction ?: detailFrac
            val effectivePct = chosenBucket?.remainingPercent
                ?: effectiveFrac?.let { Math.round(it.coerceIn(0f, 1f) * 100f).coerceIn(0, 100) }
            val remText = chosenBucket?.percentText?.takeIf { it.isNotBlank() }
                ?: effectiveFrac?.let { formatPercentText(it) }
                ?: effectivePct?.let { "$it%" }

            val effectiveReset = chosenBucket?.resetTime ?: detailReset
            val countdown = chosenBucket?.resetCountdown?.takeIf { it.isNotBlank() }
                ?: formatResetCountdown(effectiveReset, compact = true)

            val contextLimit = (detail.maxTokens ?: 0).takeIf { it > 0 } ?: runCatching {
                val expStr = detail.modelExperiments?.get("CASCADE_USE_EXPERIMENT_CHECKPOINTER")?.jsonPrimitive?.content.orEmpty()
                if (expStr.isNotBlank()) JSONObject(expStr).optInt("max_token_limit", 0) else 0
            }.getOrDefault(0).coerceAtLeast(0)

            val cleanDesc = detail.description?.trim()?.takeIf { it.isNotBlank() } ?: buildString {
                append(
                    when {
                        family == "HYDROGEN" -> "Gemini 4 Hydrogen"
                        family == "CARBON" -> "Gemini 4 Carbon"
                        family == "ARGON" -> "Gemini 4 Argon"
                        family == "CLAUDE" -> if (lowerId.contains("gpt")) "GPT via Antigravity" else "Claude via Antigravity"
                        else -> if (lowerId.contains("gemini-4")) "Gemini 4" else "Gemini via Antigravity"
                    }
                )
                if (!remText.isNullOrBlank()) append(" · $remText")
                if (countdown.isNotBlank()) append(" · $countdown")
            }

            AntigravityModelItem(
                id = modelId,
                name = displayName,
                family = family,
                desc = cleanDesc,
                supportsThinking = supportsThinking,
                remainingPercent = effectivePct,
                remainingFraction = effectiveFrac,
                remainingText = remText,
                resetTime = effectiveReset,
                resetCountdown = countdown,
                quotaGroupId = qGroup?.groupId ?: if (family == "CLAUDE") "claude" else "gemini",
                tagTitle = detail.tagTitle,
                contextLimit = contextLimit,
                groupId = resolvedGroupId,
                baseName = resolvedBaseName,
                tierLabel = resolvedTierLabel,
                levelKey = matchedLevelKey,
                providerGroup = providerGroup,
                requestModelId = detail.model?.takeIf { it.isNotBlank() && !it.startsWith("MODEL_") } ?: modelId
            )
        }.let { list ->
            if (sortedIds.isNotEmpty()) list
            else list.sortedWith(
                compareByDescending<AntigravityModelItem> { it.family == "HYDROGEN" || it.family == "CARBON" || it.family == "ARGON" }
                    .thenByDescending { it.id.contains("gemini-4") || it.id.contains("gemini-3.5") }
                    .thenBy { it.family == "CLAUDE" }
                    .thenBy { it.baseName }
                    .thenBy { tierSortOrder(it.levelKey) }
            )
        }

        val defaultId = parsed.defaultAgentModelId?.takeIf { defId ->
            items.any { it.id == defId }
        } ?: items.firstOrNull { it.family == "HYDROGEN" }?.id
            ?: items.firstOrNull()?.id.orEmpty()

        val finalQuotaGroups = if (realQuotaGroups.isNotEmpty()) {
            realQuotaGroups
        } else {
            deriveGroupQuotasFromModels(items)
        }

        if (items.isNotEmpty()) {
            return@withContext Result.success(
                ModelsPayload(
                    schemaVersion = 4,
                    models = items,
                    defaultModelId = defaultId,
                    quotaGroups = finalQuotaGroups,
                    fetchedAtMs = System.currentTimeMillis(),
                    aicodeScopeMissing = aicodeScopeMissing
                )
            )
        }
        Result.failure(lastError ?: Exception("No active models returned from Antigravity"))
    }

    /**
     * Step 3 verification probe: validates live generation eligibility for the active account.
     * Catches Google 403 VALIDATION_REQUIRED immediately and returns the exact verification URL.
     */
    suspend fun verifyAccountAccess(
        token: String,
        projectId: String?,
        endpointUrl: String?,
        modelId: String
    ): Result<AccountVerificationResult> = withContext(Dispatchers.IO) {
        val targetModel = modelId.ifBlank { "gemini-2.5-flash" }
        val inner = CloudCodeInnerRequest(
            sessionId = "verify-${UUID.randomUUID()}",
            contents = listOf(ContentPartDto(role = "user", parts = listOf(PartDto(text = "OK")))),
            generationConfig = buildJsonObject {
                put("maxOutputTokens", JsonPrimitive(8))
            }
        )
        val payload = CloudCodeRequest(
            project = projectId?.trim()?.takeIf { isValidRealProjectId(it) },
            model = targetModel,
            requestType = "agent",
            requestId = "verify-${UUID.randomUUID()}",
            userAgent = "antigravity",
            request = inner
        )
        val jsonBody = json.encodeToString(payload)
        var lastErr: Exception? = null

        for (endpoint in orderedCloudEndpoints(endpointUrl)) {
            try {
                val request = Request.Builder()
                    .url("$endpoint/v1internal:generateContent")
                    .headers(getBaseHeaders(token, targetModel))
                    .post(jsonBody.toRequestBody("application/json".toMediaType()))
                    .build()
                client.newCall(request).execute().use { response ->
                    val bodyText = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        checkInBandError(bodyText)?.let { inBand ->
                            if (inBand.reason == "VALIDATION_REQUIRED" || inBand.code == 403) {
                                return@withContext Result.success(
                                    AccountVerificationResult(
                                        verified = false,
                                        needsValidation = true,
                                        validationUrl = inBand.validationUrl,
                                        reason = inBand.reason,
                                        message = inBand.message
                                    )
                                )
                            }
                            lastErr = inBand
                            return@use
                        }
                        return@withContext Result.success(
                            AccountVerificationResult(
                                verified = true,
                                needsValidation = false,
                                message = "Google CloudCode access verified"
                            )
                        )
                    }
                    val err = parseApiError(response.code, bodyText)
                    if (err.reason == "VALIDATION_REQUIRED" || response.code == 403) {
                        return@withContext Result.success(
                            AccountVerificationResult(
                                verified = false,
                                needsValidation = true,
                                validationUrl = err.validationUrl,
                                reason = err.reason.ifBlank { "PERMISSION_DENIED" },
                                message = err.message
                            )
                        )
                    }
                    lastErr = err
                }
            } catch (e: Exception) {
                lastErr = e
            }
        }
        Result.failure(lastErr ?: Exception("Verification check could not reach Antigravity"))
    }

    private fun findMatchingQuotaGroup(
        groups: List<QuotaGroupItem>,
        modelQuotas: Map<String, QuotaBucketItem>,
        modelId: String,
        family: String
    ): QuotaGroupItem? {
        if (groups.isEmpty()) return null
        val lower = modelId.lowercase()
        val exactByFamily = when (family) {
            "CLAUDE" -> groups.firstOrNull {
                it.groupId.contains("claude") || it.groupId.contains("gpt") ||
                    it.label.contains("Claude", ignoreCase = true)
            }
            "ARGON" -> groups.firstOrNull { it.groupId.contains("argon") }
                ?: groups.firstOrNull { it.groupId.contains("gemini") }
            else -> groups.firstOrNull {
                it.groupId.contains("gemini") || it.groupId.contains("antigravity") ||
                    it.label.contains("Gemini", ignoreCase = true)
            }
        }
        return exactByFamily ?: groups.firstOrNull()
    }

    private fun deriveGroupQuotasFromModels(items: List<AntigravityModelItem>): List<QuotaGroupItem> {
        return items.groupBy { it.quotaGroupId ?: it.family.lowercase() }
            .mapNotNull { (groupId, groupModels) ->
                val withQuota = groupModels.filter { it.remainingFraction != null || it.remainingPercent != null }
                if (withQuota.isEmpty()) return@mapNotNull null
                val lowest = withQuota.minByOrNull { it.remainingFraction ?: ((it.remainingPercent ?: 100) / 100f) }
                    ?: return@mapNotNull null
                val frac = lowest.remainingFraction ?: ((lowest.remainingPercent ?: 0) / 100f)
                val pct = lowest.remainingPercent ?: Math.round(frac * 100f).coerceIn(0, 100)
                val bucket = QuotaBucketItem(
                    window = "5h",
                    remainingPercent = pct,
                    remainingFraction = frac,
                    resetTime = lowest.resetTime,
                    resetCountdown = lowest.resetCountdown,
                    remainingPercentExact = frac * 100f,
                    percentText = formatPercentText(frac),
                    windowLabel = "5h"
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

    private fun normalizeQuotaGroupKey(raw: String): String {
        val l = raw.trim().lowercase()
        return when {
            l.contains("claude") || l.contains("gpt") || l.contains("anthropic") -> "claude_gpt"
            l.contains("argon") -> "argon"
            else -> "gemini"
        }
    }

    private fun formatQuotaGroupLabel(groupId: String): String = when (groupId.lowercase()) {
        "argon" -> "Gemini 4 Argon"
        "gemini" -> "Gemini Models"
        "claude_gpt" -> "Claude & GPT"
        else -> groupId.ifBlank { "Antigravity" }
    }

    /**
     * Streams a single Antigravity generation turn, returning accumulated text and any requested tool calls.
     */
    fun streamGenerateTurn(
        token: String,
        projectId: String,
        endpointUrl: String = "",
        modelId: String,
        fallbackRequestModelId: String = "",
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
        onError: (Int?, String, String, String) -> Unit
    ) {
        val isClaude = modelId.contains("claude", ignoreCase = true)
        val isGemini34 = modelId.contains("gemini-3", ignoreCase = true) ||
            modelId.contains("gemini-4", ignoreCase = true) ||
            modelId.contains("hydrogen", ignoreCase = true) ||
            modelId.contains("carbon", ignoreCase = true)
        val inferredLevel = inferThinkingLevelFromIdOrName(modelId, "")

        fun buildPayloadJson(targetModel: String): String {
            val thinkingBudget = if (deepThinking) 8192 else 0
            val generationConfig = buildJsonObject {
                put("maxOutputTokens", JsonPrimitive(if (deepThinking) 16384 else 8192))
                if (isClaude && deepThinking) {
                    put("thinkingConfig", buildJsonObject {
                        put("include_thoughts", JsonPrimitive(true))
                        put("thinking_budget", JsonPrimitive(thinkingBudget))
                    })
                } else if (isGemini34 && (deepThinking || inferredLevel.isNotEmpty())) {
                    put("thinkingConfig", buildJsonObject {
                        put("includeThoughts", JsonPrimitive(true))
                        val lvlProto = toProtoThinkingLevel(inferredLevel.ifBlank { if (deepThinking) "high" else "" })
                        if (lvlProto.isNotEmpty() && targetModel != modelId) {
                            put("thinkingLevel", JsonPrimitive(lvlProto))
                        }
                    })
                } else if (deepThinking && thinkingBudget > 0) {
                    put("thinkingConfig", buildJsonObject {
                        put("includeThoughts", JsonPrimitive(true))
                        put("thinkingBudget", JsonPrimitive(thinkingBudget))
                    })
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
                    put("functionCallingConfig", buildJsonObject { put("mode", JsonPrimitive("AUTO")) })
                }
            } else null

            val payload = CloudCodeRequest(
                project = projectId.trim().takeIf { isValidRealProjectId(it) },
                model = targetModel,
                requestType = "agent",
                requestId = "agent-${UUID.randomUUID()}",
                userAgent = "antigravity",
                request = CloudCodeInnerRequest(
                    sessionId = sessionId,
                    contents = contents,
                    systemInstruction = SystemInstructionDto(role = "user", parts = listOf(PartDto(text = sysText))),
                    generationConfig = generationConfig,
                    tools = toolsList,
                    toolConfig = toolCfg
                )
            )
            return json.encodeToString(payload)
        }

        val endpoints = orderedCloudEndpoints(endpointUrl)
        val modelCandidates = buildList {
            add(modelId)
            val fb = fallbackRequestModelId.trim()
            if (fb.isNotEmpty() && fb != modelId) add(fb)
        }

        val startTime = System.currentTimeMillis()
        var currentToken = token
        var refreshedOnce = false
        var modelIdx = 0
        var epIdx = 0

        while (modelIdx < modelCandidates.size && epIdx < endpoints.size) {
            val activeModel = modelCandidates[modelIdx]
            val endpoint = endpoints[epIdx]
            val jsonBody = buildPayloadJson(activeModel)
            val request = Request.Builder()
                .url("$endpoint/v1internal:streamGenerateContent?alt=sse")
                .headers(getBaseHeaders(currentToken, activeModel).newBuilder().add("Accept", "text/event-stream").build())
                .post(jsonBody.toRequestBody("application/json".toMediaType()))
                .build()

            var retryWithNewToken = false
            var tryNextEndpoint = false
            var tryFallbackModel = false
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
                        val apiErr = parseApiError(response.code, errBody)
                        val lower = apiErr.message.lowercase()
                        val isModelNotFound = (response.code == 400 || response.code == 404) &&
                            (lower.contains("not found") || lower.contains("unknown model") || lower.contains("not supported"))
                        if (isModelNotFound && modelIdx < modelCandidates.lastIndex) {
                            tryFallbackModel = true
                            return@use
                        }
                        val shouldTryNextEp = epIdx < endpoints.lastIndex && (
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
                        if (!shouldTryNextEp) {
                            onError(apiErr.code, apiErr.message, apiErr.reason, apiErr.validationUrl)
                            return
                        }
                        tryNextEndpoint = true
                        return@use
                    }

                    val source = response.body?.byteStream() ?: run {
                        onError(null, "Empty response stream", "", "")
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
                                checkInBandError(dataJson)?.let { inBand ->
                                    onError(inBand.code, inBand.message, inBand.reason, inBand.validationUrl)
                                    return
                                }
                                val chunk = json.decodeFromString<StreamCandidateChunk>(dataJson)
                                val candidates = chunk.activeCandidates.orEmpty()
                                for (cand in candidates) {
                                    for (part in cand.content?.parts.orEmpty()) {
                                        if (!part.thoughtSignature.isNullOrBlank()) {
                                            lastThoughtSignature = part.thoughtSignature
                                        }
                                        val text = part.text.orEmpty()
                                        if (text.isNotEmpty()) {
                                            if (part.thought == true) {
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
                if (epIdx == endpoints.lastIndex) {
                    onError(null, e.message ?: "Stream connection error", "", "")
                    return
                }
                tryNextEndpoint = true
            }
            when {
                retryWithNewToken -> continue
                tryFallbackModel -> {
                    modelIdx++
                    epIdx = 0
                }
                tryNextEndpoint -> epIdx++
            }
        }
    }

    private fun checkInBandError(rawBody: String): HttpStatusException? {
        val trimmed = rawBody.trim()
        if (!trimmed.startsWith("{")) return null
        val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: return null
        val errObj = obj.optJSONObject("error") ?: return null
        val errCode = errObj.optInt("code", 500)
        return parseApiError(if (errCode in 400..599) errCode else 403, trimmed)
    }

    private fun parseApiError(code: Int, rawBody: String): HttpStatusException {
        val trimmed = rawBody.trim()
        if (trimmed.isEmpty()) return HttpStatusException(code, "HTTP $code")
        return try {
            val obj = JSONObject(trimmed)
            val errObj = obj.optJSONObject("error") ?: obj
            val msg = errObj.optString("message").ifBlank { obj.optString("message") }.trim()
            val status = errObj.optString("status").trim()
            var reason = ""
            var valUrl = ""

            val details = errObj.optJSONArray("details") ?: obj.optJSONArray("details")
            if (details != null) {
                for (i in 0 until details.length()) {
                    val d = details.optJSONObject(i) ?: continue
                    val r = d.optString("reason").trim()
                    if (r.isNotEmpty() && reason.isEmpty()) reason = r
                    val meta = d.optJSONObject("metadata")
                    if (meta != null && valUrl.isEmpty()) {
                        valUrl = meta.optString("validation_url")
                            .ifBlank { meta.optString("validationUrl") }
                            .ifBlank { meta.optString("verification_url") }
                            .trim()
                    }
                    if (valUrl.isEmpty()) {
                        valUrl = d.optString("validation_url").ifBlank { d.optString("validationUrl") }.trim()
                    }
                }
            }

            if (valUrl.isEmpty()) {
                valUrl = extractValidationUrlFromText(trimmed)
            }
            if (reason.isEmpty()) {
                reason = when {
                    msg.contains("Verify your account", ignoreCase = true) || valUrl.isNotEmpty() -> "VALIDATION_REQUIRED"
                    trimmed.contains("ACCESS_TOKEN_SCOPE_INSUFFICIENT", ignoreCase = true) -> "ACCESS_TOKEN_SCOPE_INSUFFICIENT"
                    else -> status
                }
            }
            val finalMsg = msg.ifBlank { trimmed.take(300) }
            HttpStatusException(code = code, message = finalMsg, reason = reason, validationUrl = valUrl)
        } catch (_: Exception) {
            val fallbackUrl = extractValidationUrlFromText(trimmed)
            val fallbackReason = if (fallbackUrl.isNotEmpty()) "VALIDATION_REQUIRED" else ""
            HttpStatusException(code, trimmed.take(300), fallbackReason, fallbackUrl)
        }
    }

    private fun extractValidationUrlFromText(raw: String): String {
        return VALIDATION_URL_REGEX.find(raw)?.value?.trimEnd(')', '.', ',', ';') ?: ""
    }

    private fun callWasCancelled(e: Exception): Boolean {
        val msg = e.message?.lowercase().orEmpty()
        return msg.contains("canceled") || msg.contains("cancelled") || msg.contains("socket closed")
    }

    private fun formatPercentText(frac: Float): String {
        val clamped = frac.coerceIn(0f, 1f)
        return when {
            clamped >= 0.9995f -> "100%"
            clamped <= 0.0005f -> "0%"
            else -> String.format(Locale.US, "%.1f%%", clamped * 100f)
        }
    }

    private fun extractJsonPrimitiveString(el: JsonElement?): String {
        return runCatching { el?.jsonPrimitive?.content }.getOrNull()?.trim().orEmpty()
    }

    private fun normalizeThinkingLevelAny(raw: Any?): String {
        return when (raw) {
            is Number -> when (raw.toInt()) {
                1 -> "low"
                2 -> "medium"
                3 -> "high"
                4 -> "minimal"
                5, 7, 100 -> "xhigh"
                6 -> "max"
                else -> ""
            }
            is String -> {
                val upper = raw.trim().uppercase().removePrefix("THINKING_LEVEL_")
                when (upper) {
                    "1" -> "low"
                    "2" -> "medium"
                    "3" -> "high"
                    "4" -> "minimal"
                    "5", "7", "100", "EXTRA_HIGH", "XHIGH" -> "xhigh"
                    "6", "MAX" -> "max"
                    "MINIMAL" -> "minimal"
                    "LOW" -> "low"
                    "MEDIUM", "MED" -> "medium"
                    "HIGH" -> "high"
                    else -> ""
                }
            }
            else -> ""
        }
    }

    private fun inferThinkingLevelFromIdOrName(id: String, name: String): String {
        val lid = id.lowercase()
        return when {
            lid.endsWith("-minimal") -> "minimal"
            lid.endsWith("-low") -> "low"
            lid.endsWith("-medium") || lid.endsWith("-med") -> "medium"
            lid.endsWith("-xhigh") || lid.endsWith("-extra-high") -> "xhigh"
            lid.endsWith("-high") -> "high"
            lid.endsWith("-max") -> "max"
            else -> {
                val m = Regex("""\((Minimal|Low|Medium|Med|High|XHigh|Extra High|Max)\)""", RegexOption.IGNORE_CASE).find(name)
                normalizeThinkingLevelAny(m?.groupValues?.getOrNull(1))
            }
        }
    }

    private fun stripThinkingSuffix(id: String): String {
        return id.replace(Regex("""-(minimal|low|medium|med|xhigh|extra-high|high|max)$""", RegexOption.IGNORE_CASE), "")
    }

    private fun stripTierFromName(name: String): String {
        return name.replace(
            Regex("""\s*\((Minimal|Low|Medium|Med|High|XHigh|Extra High|Max|Thinking)\)$""", RegexOption.IGNORE_CASE),
            ""
        ).trim()
    }

    private fun prettyTierLabel(levelKey: String): String = when (levelKey.lowercase()) {
        "minimal" -> "Minimal"
        "low" -> "Low"
        "medium", "med" -> "Medium"
        "high" -> "High"
        "xhigh", "extra_high", "extra-high" -> "XHigh"
        "max" -> "Max"
        else -> ""
    }

    private fun tierSortOrder(levelKey: String): Int = when (levelKey.lowercase()) {
        "minimal" -> 0
        "low" -> 1
        "medium", "med" -> 2
        "high" -> 3
        "xhigh", "extra_high", "extra-high" -> 4
        "max" -> 5
        else -> 9
    }

    private fun toProtoThinkingLevel(levelKey: String): String = when (levelKey.lowercase()) {
        "minimal" -> "MINIMAL"
        "low" -> "LOW"
        "medium", "med" -> "MEDIUM"
        "high" -> "HIGH"
        "xhigh", "extra_high", "extra-high" -> "HIGH"
        "max" -> "HIGH"
        else -> ""
    }

    private fun formatModelName(id: String): String {
        return id.split("-", "_").joinToString(" ") { part ->
            part.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.US) else it.toString() }
        }
    }

    private fun formatResetCountdown(isoString: String?, compact: Boolean = false): String {
        if (isoString.isNullOrBlank()) return ""
        return try {
            val cleanIso = if (isoString.length > 19) isoString.substring(0, 19) else isoString
            val targetTime = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }.parse(cleanIso)?.time ?: return ""

            val diffMs = targetTime - System.currentTimeMillis()
            if (diffMs <= 0) return if (compact) "Resetting" else "Resetting soon"

            val totalMins = (diffMs / (1000L * 60L)).toInt()
            val days = totalMins / (60 * 24)
            val hours = (totalMins % (60 * 24)) / 60
            val mins = totalMins % 60
            val dur = when {
                days > 0 -> "${days}d ${hours}h"
                hours > 0 -> "${hours}h ${min(mins, 59)}m"
                else -> "${mins}m"
            }
            if (compact) dur else "Resets in $dur"
        } catch (_: Exception) {
            ""
        }
    }
}
