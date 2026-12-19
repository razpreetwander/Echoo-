package com.echoo.app.bridge

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.content.ContextCompat
import com.echoo.app.api.AntigravityCloudCodeService
import com.echoo.app.api.ContentPartDto
import com.echoo.app.api.FishAudioTtsService
import com.echoo.app.api.FunctionResponseDto
import com.echoo.app.api.HttpStatusException
import com.echoo.app.api.PartDto
import com.echoo.app.api.StreamTurnResult
import com.echoo.app.api.UsageMetadataDto
import com.echoo.app.auth.AntigravityAuthStore
import com.echoo.app.auth.GoogleOAuthManager
import com.echoo.app.nativefeatures.AgentToolExecutor
import com.echoo.app.nativefeatures.AndroidSystemHelper
import com.echoo.app.nativefeatures.ComputeConfig
import com.echoo.app.nativefeatures.EchooBackgroundScheduler
import com.echoo.app.nativefeatures.EchooCheckpointManager
import com.echoo.app.nativefeatures.EchooInAppBrowser
import com.echoo.app.nativefeatures.GitHubRepoSyncService
import com.echoo.app.nativefeatures.LocalShellRunner
import com.echoo.app.nativefeatures.NativeVoiceController
import com.echoo.app.nativefeatures.RemoteMcpClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import okhttp3.Call
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class EchooAndroidBridge(
    private val context: Context,
    private val webView: WebView,
    private val onThemeChanged: (Boolean) -> Unit,
    private val onRequestPermission: (permission: String, callback: (Boolean) -> Unit) -> Unit
) {
    companion object {
        private const val TAG = "EchooBridge"
    }

    private val appContext = context.applicationContext
    private val authStore = AntigravityAuthStore(appContext)
    private val oauthManager = GoogleOAuthManager()
    private val cloudCode = AntigravityCloudCodeService()
    private val fishAudio = FishAudioTtsService(appContext)
    private val shellRunner = LocalShellRunner(appContext)
    private val inAppBrowser = (context as? android.app.Activity)?.let { EchooInAppBrowser(it) }
    private val toolExecutor = AgentToolExecutor(appContext, shellRunner, inAppBrowser)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val tokenMutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val voiceController = NativeVoiceController(appContext) { eventName, payload ->
        emitToJs(eventName, payload.toString())
    }

    private val activeCalls = ConcurrentHashMap<String, Call>()
    private val cancelledRequests = ConcurrentHashMap.newKeySet<String>()

    @Volatile
    private var pendingPkceVerifier: String? = null
    @Volatile
    private var pendingAuthUrl: String = ""
    @Volatile
    private var isSigningIn: Boolean = false
    @Volatile
    private var lastAuthError: String = ""
    private var callbackServerJob: Job? = null

    private fun pushAuthState() {
        val payload = authStore.snapshotJson(
            isListeningForCallback = oauthManager.isServerListening.value,
            isSigningIn = isSigningIn,
            pendingAuthUrl = pendingAuthUrl,
            authError = lastAuthError
        )
        emitToJs("onAuthState", payload)
    }

    private fun emitToJs(handlerName: String, jsonPayload: String) {
        val quoted = JSONObject.quote(jsonPayload)
        webView.post {
            webView.evaluateJavascript(
                "if (window.__echooNative && typeof window.__echooNative.$handlerName === 'function') { window.__echooNative.$handlerName($quoted); }",
                null
            )
        }
    }

    // ---------------- Antigravity Auth ----------------

    @JavascriptInterface
    fun getAuthToken(): String = authStore.accessToken

    @JavascriptInterface
    fun getAuthStateJson(): String {
        return authStore.snapshotJson(
            isListeningForCallback = oauthManager.isServerListening.value,
            isSigningIn = isSigningIn,
            pendingAuthUrl = pendingAuthUrl,
            authError = lastAuthError
        )
    }

    @JavascriptInterface
    fun getCachedModelsJson(): String {
        val cached = authStore.cachedModelsJson
        if (cached.isNotBlank() && !cached.contains("\"schemaVersion\":4")) {
            authStore.cachedModelsJson = ""
            return ""
        }
        return cached
    }

    @JavascriptInterface
    fun setSelectedModel(modelId: String) {
        authStore.selectedModelId = modelId.trim()
    }

    @JavascriptInterface
    fun setThemeSystemBars(isDark: Boolean) {
        webView.post { onThemeChanged(isDark) }
    }

    @JavascriptInterface
    fun startGoogleLogin() {
        lastAuthError = ""
        authStore.saveValidationState("oauth", "", "")
        val pkce = oauthManager.generatePkce()
        pendingPkceVerifier = pkce.codeVerifier
        pendingAuthUrl = pkce.authUrl
        isSigningIn = false

        callbackServerJob?.cancel()
        callbackServerJob = scope.launch {
            oauthManager.startLocalCallbackServer { code ->
                handleOAuthCode(code)
            }
        }

        scope.launch {
            delay(150)
            pushAuthState()
        }

        webView.post { launchBrowser(pkce.authUrl) }
    }

    @JavascriptInterface
    fun reopenAuthUrl() {
        val url = pendingAuthUrl
        if (url.isNotBlank()) {
            webView.post { launchBrowser(url) }
        } else {
            startGoogleLogin()
        }
    }

    @JavascriptInterface
    fun openValidationUrl() {
        val url = authStore.validationUrl.ifBlank { "https://accounts.google.com" }
        webView.post { launchBrowser(url) }
    }

    @JavascriptInterface
    fun verifyAntigravityAccess() {
        if (!authStore.isLoggedIn) {
            startGoogleLogin()
            return
        }
        scope.launch {
            val token = getValidAccessToken(forceRefresh = false)
            if (token.isNullOrBlank()) {
                lastAuthError = "Authentication token missing. Sign in again."
                pushAuthState()
                return@launch
            }
            finalizeAntigravitySession(token)
        }
    }

    @JavascriptInterface
    fun cancelGoogleLogin() {
        callbackServerJob?.cancel()
        callbackServerJob = null
        oauthManager.stopLocalCallbackServer()
        pendingPkceVerifier = null
        pendingAuthUrl = ""
        isSigningIn = false
        lastAuthError = ""
        if (!authStore.isLoggedIn) authStore.authStep = ""
        pushAuthState()
    }

    @JavascriptInterface
    fun submitManualAuthInput(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        lastAuthError = ""

        if (trimmed.contains("code=")) {
            val match = Regex("[?&]code=([^&\\s]+)").find(trimmed)
            val code = match?.groupValues?.get(1)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            if (!code.isNullOrBlank()) {
                handleOAuthCode(code)
                return
            }
        }

        if (trimmed.startsWith("4/0")) {
            val decoded = runCatching { URLDecoder.decode(trimmed, "UTF-8") }.getOrDefault(trimmed)
            handleOAuthCode(decoded)
            return
        }

        if (trimmed.startsWith("ya29.") || !trimmed.contains("://")) {
            applyDirectAccessToken(trimmed)
            return
        }

        lastAuthError = "Could not find an auth code or token in that input."
        pushAuthState()
    }

    private fun applyDirectAccessToken(token: String) {
        isSigningIn = true
        lastAuthError = ""
        authStore.saveValidationState("onboarding", "", "")
        pushAuthState()
        scope.launch {
            try {
                authStore.saveTokens(token, null, 3600L)
                val userRes = oauthManager.fetchUserInfo(token).getOrNull()
                authStore.saveProfile(
                    email = userRes?.email ?: "Google Account",
                    name = userRes?.name ?: "",
                    pictureUrl = userRes?.picture ?: ""
                )
                pendingAuthUrl = ""
                finalizeAntigravitySession(token)
            } catch (e: Exception) {
                isSigningIn = false
                lastAuthError = e.message ?: "Failed applying access token"
                pushAuthState()
            }
        }
    }

    private fun handleOAuthCode(code: String) {
        val verifier = pendingPkceVerifier
        if (verifier.isNullOrBlank()) {
            lastAuthError = "OAuth session expired. Tap Sign in with Google again."
            isSigningIn = false
            pushAuthState()
            return
        }

        isSigningIn = true
        lastAuthError = ""
        authStore.saveValidationState("oauth", "", "")
        pushAuthState()

        scope.launch {
            delay(350L)
            var tokenRes: Result<GoogleOAuthManager.TokenResponse>? = null
            for (attempt in 1..3) {
                tokenRes = oauthManager.exchangeCodeForToken(code.trim(), verifier)
                if (tokenRes.isSuccess) break
                if (attempt < 3) delay(800L * attempt)
            }

            if (tokenRes?.isSuccess == true) {
                val tokenData = tokenRes.getOrThrow()
                authStore.saveTokens(
                    accessToken = tokenData.access_token,
                    refreshToken = tokenData.refresh_token,
                    expiresInSeconds = tokenData.expires_in ?: 3600L
                )

                val user = oauthManager.fetchUserInfo(tokenData.access_token).getOrNull()
                authStore.saveProfile(
                    email = user?.email ?: "Google Account",
                    name = user?.name ?: "",
                    pictureUrl = user?.picture ?: ""
                )

                pendingPkceVerifier = null
                pendingAuthUrl = ""
                oauthManager.stopLocalCallbackServer()
                finalizeAntigravitySession(tokenData.access_token)
            } else {
                isSigningIn = false
                authStore.saveValidationState("oauth", "", "")
                lastAuthError = tokenRes?.exceptionOrNull()?.message ?: "Google token exchange failed"
                pushAuthState()
            }
        }
    }

    private suspend fun finalizeAntigravitySession(initialToken: String) {
        var token = initialToken
        isSigningIn = true
        lastAuthError = ""
        authStore.saveValidationState("onboarding", "", "")
        pushAuthState()

        // Step 2: CloudCode Onboarding (loadCodeAssist + onboardUser)
        val onboardRes = cloudCode.loadAndOnboard(token, authStore.projectId)
        onboardRes.onSuccess { res ->
            authStore.saveProjectInfo(res.projectId, res.tier, res.endpointUrl)
            if (res.validationUrl.isNotBlank() || res.validationReason == "VALIDATION_REQUIRED") {
                authStore.saveValidationState("needs_verification", res.validationUrl, res.validationReason)
                lastAuthError = "Verify your Google account to unlock CloudCode generation."
            }
        }.onFailure { err ->
            if (err is HttpStatusException && (err.validationUrl.isNotBlank() || err.reason == "VALIDATION_REQUIRED" || err.code == 403)) {
                authStore.saveValidationState("needs_verification", err.validationUrl, err.reason.ifBlank { "VALIDATION_REQUIRED" })
                lastAuthError = err.message
                isSigningIn = false
                pushAuthState()
                return
            }
            Log.w(TAG, "Onboarding step warning: ${err.message}")
        }

        // Step 3: Live Model Catalog & Account Verification Probe
        authStore.saveValidationState("verifying", authStore.validationUrl, authStore.validationReason)
        pushAuthState()

        fetchModelsInternal(forceRefresh = true)

        val probeModel = authStore.selectedModelId.ifBlank { "gemini-2.5-flash" }
        val verifyRes = cloudCode.verifyAccountAccess(token, authStore.projectId, authStore.endpointUrl, probeModel)
        verifyRes.onSuccess { vr ->
            if (vr.verified) {
                authStore.saveValidationState("verified", "", "")
                lastAuthError = ""
            } else if (vr.needsValidation) {
                authStore.saveValidationState("needs_verification", vr.validationUrl, vr.reason.ifBlank { "VALIDATION_REQUIRED" })
                lastAuthError = vr.message.ifBlank { "Google account verification required." }
            }
        }.onFailure { err ->
            if (err is HttpStatusException && (err.validationUrl.isNotBlank() || err.reason == "VALIDATION_REQUIRED")) {
                authStore.saveValidationState("needs_verification", err.validationUrl, err.reason.ifBlank { "VALIDATION_REQUIRED" })
                lastAuthError = err.message
            } else if (authStore.validationUrl.isBlank()) {
                // Non-403 transient probe errors should not lock the user out if models loaded cleanly
                authStore.saveValidationState("verified", "", "")
            }
        }

        isSigningIn = false
        pushAuthState()
    }

    @JavascriptInterface
    fun logoutAntigravity() {
        callbackServerJob?.cancel()
        callbackServerJob = null
        oauthManager.stopLocalCallbackServer()
        pendingPkceVerifier = null
        pendingAuthUrl = ""
        isSigningIn = false
        lastAuthError = ""
        authStore.clearAuth()
        pushAuthState()
        emitToJs("onModelsUpdated", JSONObject().put("models", JSONArray()).put("cleared", true).toString())
    }

    @JavascriptInterface
    fun fetchModelsAndQuotas(forceRefresh: Boolean) {
        scope.launch { fetchModelsInternal(forceRefresh) }
    }

    private suspend fun getValidAccessToken(forceRefresh: Boolean = false): String? = tokenMutex.withLock {
        val current = authStore.accessToken
        val refresh = authStore.refreshToken
        val expiresAt = authStore.expiresAtMs
        val expired = forceRefresh || (expiresAt > 0L && System.currentTimeMillis() >= expiresAt - 60_000L)

        if (!expired && current.isNotBlank()) return@withLock current
        if (refresh.isNotBlank()) {
            val res = oauthManager.refreshToken(refresh)
            if (res.isSuccess) {
                val tok = res.getOrThrow()
                authStore.saveTokens(
                    accessToken = tok.access_token,
                    refreshToken = tok.refresh_token ?: refresh,
                    expiresInSeconds = tok.expires_in ?: 3600L
                )
                return@withLock tok.access_token
            }
        }
        return@withLock current.takeIf { it.isNotBlank() }
    }

    private suspend fun fetchModelsInternal(forceRefresh: Boolean) {
        if (!authStore.isLoggedIn) {
            emitToJs("onModelsUpdated", JSONObject().put("error", "Not signed in to Antigravity").toString())
            return
        }

        var token = getValidAccessToken(forceRefresh = false)
        if (token.isNullOrBlank()) {
            emitToJs("onModelsUpdated", JSONObject().put("error", "Authentication token missing. Please sign in again.").toString())
            return
        }

        if (authStore.tier.isBlank() || authStore.projectId.isBlank() || forceRefresh) {
            val assist = cloudCode.loadAndOnboard(token, authStore.projectId)
            if (assist.isFailure && assist.exceptionOrNull().let { it is HttpStatusException && it.code == 401 }) {
                val fresh = getValidAccessToken(forceRefresh = true)
                if (!fresh.isNullOrBlank()) {
                    token = fresh
                    cloudCode.loadAndOnboard(fresh, authStore.projectId).getOrNull()?.let { res ->
                        authStore.saveProjectInfo(res.projectId, res.tier, res.endpointUrl)
                        pushAuthState()
                    }
                }
            } else {
                assist.getOrNull()?.let { res ->
                    authStore.saveProjectInfo(res.projectId, res.tier, res.endpointUrl)
                    if (res.validationUrl.isNotBlank() || res.validationReason == "VALIDATION_REQUIRED") {
                        authStore.saveValidationState("needs_verification", res.validationUrl, res.validationReason)
                    }
                    pushAuthState()
                }
            }
        }

        var modelsRes = cloudCode.fetchAvailableModels(token, authStore.projectId, authStore.endpointUrl)
        if (modelsRes.isFailure && modelsRes.exceptionOrNull().let { it is HttpStatusException && it.code == 401 }) {
            val fresh = getValidAccessToken(forceRefresh = true)
            if (!fresh.isNullOrBlank()) {
                modelsRes = cloudCode.fetchAvailableModels(fresh, authStore.projectId, authStore.endpointUrl)
            }
        }

        modelsRes.onSuccess { payload ->
            val currentSel = authStore.selectedModelId
            if (currentSel.isBlank() || payload.models.none { it.id == currentSel }) {
                val fallbackId = payload.defaultModelId.ifBlank { payload.models.firstOrNull()?.id.orEmpty() }
                if (fallbackId.isNotBlank()) {
                    authStore.selectedModelId = fallbackId
                    pushAuthState()
                }
            }
            val encoded = json.encodeToString(payload)
            authStore.cachedModelsJson = encoded
            emitToJs("onModelsUpdated", encoded)
        }.onFailure { err ->
            val httpErr = err as? HttpStatusException
            if (httpErr != null && (httpErr.validationUrl.isNotBlank() || httpErr.reason == "VALIDATION_REQUIRED")) {
                authStore.saveValidationState("needs_verification", httpErr.validationUrl, httpErr.reason)
                lastAuthError = httpErr.message
                pushAuthState()
            }
            val errObj = JSONObject()
                .put("error", err.message ?: "Failed to fetch models")
                .put("reason", httpErr?.reason.orEmpty())
                .put("validationUrl", httpErr?.validationUrl.orEmpty())
                .toString()
            emitToJs("onModelsUpdated", errObj)
        }
    }

    // ---------------- Antigravity Chat Streaming & Agent Loop ----------------

    private val byomClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    private fun buildEnvironmentContextPrompt(
        projectId: String?,
        projectName: String?,
        isGitHub: Boolean,
        approvalMode: String,
        envContextJson: String?
    ): String {
        val perms = JSONObject(AndroidSystemHelper.getPermissionsStatusJson(appContext))
        val wsRoot = toolExecutor.getWorkspaceRoot(projectId, projectName, isGitHub)
        val cliArr = JSONArray(AndroidSystemHelper.probeDeviceToolsJson(appContext))
        val cliNames = buildList {
            for (i in 0 until cliArr.length()) {
                val item = cliArr.optJSONObject(i) ?: continue
                if (item.optBoolean("available")) add(item.optString("name"))
            }
        }.joinToString(", ")

        val cfg = RemoteMcpClient.loadConfig(appContext)
        return buildString {
            append("--- LIVE ECHOO ENVIRONMENT & PERMISSIONS ---\n")
            append("Active Compute Mode: ").append(cfg.normalizedMode.uppercase())
            if (cfg.isRemote) {
                append(" (Oracle/MCP Server: ").append(cfg.mcpUrl.ifBlank { "unconfigured" }).append(")")
            } else if (cfg.isGitHub) {
                append(" (GitHub Actions: ").append(cfg.githubRepo.ifBlank { "repo unconfigured" }).append(" / ").append(cfg.githubWorkflow).append(")")
            }
            append('\n')
            append("Active workspace dir: ").append(wsRoot.absolutePath)
            append(if (perms.optBoolean("usingPublicFolder")) " (Public /sdcard/Echoo active)" else " (Fallback app storage; /sdcard/Echoo needs All-Files Storage permission)").append('\n')
            append("Permissions Checklist:\n")
            append("  - Storage (/sdcard/Echoo): ").append(if (perms.optBoolean("storage")) "GRANTED" else "MISSING (call request_permission('storage') if user wants /sdcard files)").append('\n')
            append("  - Install APKs: ").append(if (perms.optBoolean("installApk")) "GRANTED" else "MISSING (call request_permission('install_apk') before installing APKs)").append('\n')
            append("  - Microphone: ").append(if (perms.optBoolean("mic")) "GRANTED" else "MISSING").append('\n')
            append("  - Notifications: ").append(if (perms.optBoolean("notifications")) "GRANTED" else "MISSING (important for scheduled task alerts)").append('\n')
            append("  - Accessibility: ").append(if (perms.optBoolean("accessibility")) "ENABLED" else "DISABLED").append('\n')
            append("Agent Security Mode: ").append(approvalMode).append('\n')
            if (cliNames.isNotBlank()) {
                append("Available CLI binaries: ").append(cliNames).append('\n')
            }
            if (!envContextJson.isNullOrBlank()) {
                append("App Settings & Project Context: ").append(envContextJson).append('\n')
            }
            append("--- END ENVIRONMENT ---")
        }
    }

    @JavascriptInterface
    fun startChatStream(payloadJson: String) {
        scope.launch {
            val req = runCatching { JSONObject(payloadJson) }.getOrNull()
            if (req == null) {
                emitStreamEvent("", "error", JSONObject().put("message", "Invalid request payload"))
                return@launch
            }

            val requestId = req.optString("requestId").ifBlank { UUID.randomUUID().toString() }
            val sessionId = req.optString("sessionId").ifBlank { UUID.randomUUID().toString() }
            val modelId = req.optString("modelId")
            val deepThink = req.optBoolean("deepThink", false)
            val enableToolsReq = req.optBoolean("enableTools", true)
            val customSystemPrompt = req.optString("systemPrompt").takeIf { it.isNotBlank() }
            val projectId = req.optString("projectId").takeIf { it.isNotBlank() }
            val projectName = req.optString("projectName").takeIf { it.isNotBlank() }
            val isGitHub = req.optBoolean("isGitHub", false)
            val approvalMode = req.optString("approvalMode", "auto").ifBlank { "auto" }
            val denyRulesArr = req.optJSONArray("denyRules")
            val denyRules = buildList {
                if (denyRulesArr != null) {
                    for (i in 0 until denyRulesArr.length()) {
                        denyRulesArr.optString(i).trim().takeIf { it.isNotEmpty() }?.let { add(it) }
                    }
                }
            }
            val savedCfg = RemoteMcpClient.loadConfig(appContext)
            val reqCompute = req.optJSONObject("compute")
            val computeConfig = savedCfg.copy(
                mode = req.optString("computeMode").ifBlank { reqCompute?.optString("mode").orEmpty().ifBlank { savedCfg.mode } },
                mcpUrl = req.optString("mcpUrl").ifBlank { reqCompute?.optString("endpoint").orEmpty().ifBlank { savedCfg.mcpUrl } },
                mcpToken = req.optString("mcpToken").ifBlank { savedCfg.mcpToken },
                githubRepo = req.optString("githubRepo").ifBlank { reqCompute?.optString("repo").orEmpty().ifBlank { savedCfg.githubRepo } },
                githubBranch = req.optString("githubBranch").ifBlank { reqCompute?.optString("branch").orEmpty().ifBlank { savedCfg.githubBranch } },
                githubWorkflow = req.optString("githubWorkflow").ifBlank { reqCompute?.optString("workflow").orEmpty().ifBlank { savedCfg.githubWorkflow } },
                githubToken = req.optString("githubToken").ifBlank { reqCompute?.optString("token").orEmpty().ifBlank { savedCfg.githubToken } }
            )
            val contextLimit = req.optInt("contextLimit", 0)
            val envContext = req.optString("envContext").takeIf { it.isNotBlank() }
            val customApi = req.optJSONObject("customApi")

            val historyArr = req.optJSONArray("messages") ?: JSONArray()

            // Route custom BYOM OpenAI-compatible API models directly when selected
            if (customApi != null && customApi.optString("baseUrl").isNotBlank() && customApi.optString("apiKey").isNotBlank()) {
                streamCustomApi(requestId, customApi, customSystemPrompt, historyArr)
                return@launch
            }

            req.optJSONArray("projectFiles")?.let { filesArr ->
                toolExecutor.hydrateProjectFiles(filesArr, projectId, projectName, isGitHub)
            }

            val contents = mutableListOf<ContentPartDto>()
            for (i in 0 until historyArr.length()) {
                val item = historyArr.optJSONObject(i) ?: continue
                val role = if (item.optString("role", "user") == "user") "user" else "model"
                val text = item.optString("text", "").trim()
                if (text.isNotEmpty()) {
                    contents.add(ContentPartDto(role = role, parts = listOf(PartDto(text = text))))
                }
            }

            val token = getValidAccessToken(forceRefresh = false)
            if (token.isNullOrBlank()) {
                emitStreamEvent(requestId, "error", JSONObject().put("message", "Please sign in with Antigravity first."))
                return@launch
            }

            if (modelId.isBlank()) {
                emitStreamEvent(requestId, "error", JSONObject().put("message", "No Antigravity model selected."))
                return@launch
            }

            val fallbackReqModelId = req.optString("requestModelId").trim()
            if (authStore.projectId.isBlank()) {
                cloudCode.loadAndOnboard(token, "").onSuccess { res ->
                    authStore.saveProjectInfo(res.projectId, res.tier, res.endpointUrl)
                    pushAuthState()
                }
            }

            authStore.selectedModelId = modelId
            cancelledRequests.remove(requestId)

            val envPrompt = buildEnvironmentContextPrompt(projectId, projectName, isGitHub, approvalMode, envContext)
            val combinedSystemPrompt = if (customSystemPrompt.isNullOrBlank()) {
                envPrompt
            } else {
                "$customSystemPrompt\n\n$envPrompt"
            }

            val loopStartMs = System.currentTimeMillis()
            var useTools = enableToolsReq
            val maxTurns = if (useTools) 8 else 1
            var latestUsage: UsageMetadataDto? = null
            var retriedWithoutTools = false
            var turn = 0

            data class TurnErrInfo(val code: Int?, val message: String, val reason: String, val validationUrl: String)

            while (turn < maxTurns) {
                if (cancelledRequests.remove(requestId)) {
                    emitStreamEvent(requestId, "done", JSONObject().put("durationMs", System.currentTimeMillis() - loopStartMs).put("cancelled", true))
                    return@launch
                }

                val currentToken = getValidAccessToken(forceRefresh = false) ?: token
                var turnResult: StreamTurnResult? = null
                var turnError: TurnErrInfo? = null

                cloudCode.streamGenerateTurn(
                    token = currentToken,
                    projectId = authStore.projectId,
                    endpointUrl = authStore.endpointUrl,
                    modelId = modelId,
                    fallbackRequestModelId = fallbackReqModelId,
                    sessionId = sessionId,
                    contents = contents.toList(),
                    deepThinking = deepThink,
                    customSystemPrompt = combinedSystemPrompt,
                    toolDeclarations = if (useTools) toolExecutor.functionDeclarations() else null,
                    onCallCreated = { call ->
                        activeCalls[requestId] = call
                        if (cancelledRequests.contains(requestId)) {
                            call.cancel()
                        }
                    },
                    onThoughtChunk = { thought ->
                        emitStreamEvent(requestId, "thought", JSONObject().put("text", thought))
                    },
                    onTextChunk = { text ->
                        emitStreamEvent(requestId, "text", JSONObject().put("text", text))
                    },
                    onCompleted = { result ->
                        turnResult = result
                    },
                    refreshTokenOn401 = {
                        runBlocking { getValidAccessToken(forceRefresh = true) }
                    },
                    onError = { code, message, reason, validationUrl ->
                        turnError = TurnErrInfo(code, message, reason, validationUrl)
                    }
                )
                activeCalls.remove(requestId)

                if (cancelledRequests.remove(requestId)) {
                    emitStreamEvent(requestId, "done", JSONObject().put("durationMs", System.currentTimeMillis() - loopStartMs).put("cancelled", true))
                    return@launch
                }

                val err = turnError
                if (err != null) {
                    val errLower = err.message.lowercase()
                    val canFallbackNoTools = !retriedWithoutTools && turn == 0 && useTools && err.code == 400 &&
                        (errLower.contains("tool") || errLower.contains("function"))
                    if (canFallbackNoTools) {
                        retriedWithoutTools = true
                        useTools = false
                        continue
                    }
                    if (err.reason == "VALIDATION_REQUIRED" || err.validationUrl.isNotBlank()) {
                        authStore.saveValidationState("needs_verification", err.validationUrl, err.reason.ifBlank { "VALIDATION_REQUIRED" })
                        lastAuthError = err.message
                        pushAuthState()
                    }
                    val msg = err.code?.let { "HTTP $it: ${err.message}" } ?: err.message
                    emitStreamEvent(
                        requestId,
                        "error",
                        JSONObject()
                            .put("message", msg)
                            .put("code", err.code ?: 0)
                            .put("reason", err.reason)
                            .put("validationUrl", err.validationUrl)
                    )
                    return@launch
                }

                if (authStore.authStep != "verified") {
                    authStore.saveValidationState("verified", "", "")
                    lastAuthError = ""
                    pushAuthState()
                }

                val outcome = turnResult
                if (outcome == null) {
                    emitStreamEvent(requestId, "error", JSONObject().put("message", "Empty model turn outcome"))
                    return@launch
                }

                if (outcome.usage != null) {
                    latestUsage = outcome.usage
                }

                if (!useTools || outcome.functionCallParts.isEmpty() || turn >= maxTurns - 1) {
                    if (useTools && outcome.functionCallParts.isNotEmpty() && turn >= maxTurns - 1) {
                        emitStreamEvent(requestId, "text", JSONObject().put("text", "\n\n*(Reached max agent tool steps cleanly.)*"))
                    }
                    val data = JSONObject()
                        .put("durationMs", System.currentTimeMillis() - loopStartMs)
                        .put("modelId", modelId)
                        .put("contextLimit", contextLimit)
                    val u = latestUsage
                    if (u != null) {
                        val pTok = u.promptTokenCount ?: 0
                        val oTok = u.candidatesTokenCount ?: 0
                        val tTok = u.totalTokenCount ?: (pTok + oTok)
                        data.put("promptTokens", pTok)
                        data.put("outputTokens", oTok)
                        data.put("cachedTokens", u.cachedContentTokenCount ?: u.cacheReadInputTokens ?: 0)
                        data.put("totalTokens", tTok)
                        if (contextLimit > 0 && tTok > 0) {
                            data.put("contextPercent", ((tTok.toDouble() / contextLimit.toDouble()) * 100.0).toInt().coerceIn(1, 100))
                        }
                    }
                    emitStreamEvent(requestId, "done", data)
                    runCatching {
                        EchooCheckpointManager.saveCheckpoint(
                            appContext,
                            JSONObject()
                                .put("lastSessionId", sessionId)
                                .put("projectId", projectId ?: "default")
                                .put("projectName", projectName ?: "Default")
                                .put("computeMode", computeConfig.normalizedMode)
                                .put("lastModelId", modelId)
                                .put("lastResponseSnippet", outcome.assistantText.take(400))
                                .toString(),
                            syncToOracle = computeConfig.isRemote && computeConfig.mcpUrl.isNotBlank()
                        )
                    }
                    return@launch
                }

                val modelTurnParts = buildList {
                    if (outcome.assistantText.isNotEmpty()) {
                        add(PartDto(text = outcome.assistantText))
                    }
                    addAll(outcome.functionCallParts)
                }
                contents.add(ContentPartDto(role = "model", parts = modelTurnParts))

                val responseParts = mutableListOf<PartDto>()
                for ((idx, fcPart) in outcome.functionCallParts.withIndex()) {
                    if (cancelledRequests.remove(requestId)) {
                        emitStreamEvent(requestId, "done", JSONObject().put("durationMs", System.currentTimeMillis() - loopStartMs).put("cancelled", true))
                        return@launch
                    }
                    val fc = fcPart.functionCall ?: continue
                    val toolId = "${requestId}_t${turn}_${idx}"
                    val (previewType, previewVerb0, previewTarget) = toolExecutor.previewMeta(fc.name, fc.args)
                    val remoteRouted = computeConfig.isRemote && computeConfig.mcpUrl.isNotBlank() &&
                        fc.name in setOf("list_files", "read_file", "write_file", "edit_file", "search_files", "run_shell")
                    val previewVerb = if (remoteRouted) "[${computeConfig.otherLabel.ifBlank { "Oracle" }}] $previewVerb0" else previewVerb0

                    emitStreamEvent(
                        requestId,
                        "tool",
                        JSONObject()
                            .put("id", toolId)
                            .put("name", fc.name)
                            .put("toolType", previewType)
                            .put("verb", previewVerb)
                            .put("target", previewTarget)
                            .put("status", "running")
                    )

                    val execRes = toolExecutor.execute(
                        sessionId = sessionId,
                        name = fc.name,
                        args = fc.args,
                        projectId = projectId,
                        projectName = projectName,
                        isGitHub = isGitHub,
                        approvalMode = approvalMode,
                        denyRules = denyRules,
                        computeConfig = computeConfig
                    )
                    val doneToolJson = JSONObject()
                        .put("id", toolId)
                        .put("name", fc.name)
                        .put("toolType", execRes.toolType)
                        .put("verb", execRes.verb)
                        .put("target", execRes.target)
                        .put("status", if (execRes.ok) "done" else "error")
                        .put("durationMs", execRes.durationMs)
                        .put("output", execRes.output)
                    execRes.exitCode?.let { doneToolJson.put("exitCode", it) }
                    execRes.fileOp?.let { doneToolJson.put("fileOp", it) }
                    execRes.uiAction?.let { doneToolJson.put("uiAction", it) }
                    emitStreamEvent(requestId, "tool", doneToolJson)
                    execRes.uiAction?.let { action ->
                        emitStreamEvent(requestId, "ui", action)
                    }

                    responseParts.add(
                        PartDto(
                            functionResponse = FunctionResponseDto(
                                id = fc.id,
                                name = fc.name,
                                response = buildJsonObject {
                                    put("ok", JsonPrimitive(execRes.ok))
                                    put("output", JsonPrimitive(execRes.output))
                                }
                            )
                        )
                    )
                }

                if (responseParts.isEmpty()) {
                    emitStreamEvent(requestId, "done", JSONObject().put("durationMs", System.currentTimeMillis() - loopStartMs))
                    return@launch
                }
                contents.add(ContentPartDto(role = "user", parts = responseParts))
                turn++
            }
        }
    }

    private fun streamCustomApi(
        requestId: String,
        cfg: JSONObject,
        systemPrompt: String?,
        historyArr: JSONArray
    ) {
        val baseUrl = cfg.optString("baseUrl").trim().trimEnd('/')
        val apiKey = cfg.optString("apiKey").trim()
        val apiModel = cfg.optString("model").trim()
        val startMs = System.currentTimeMillis()
        cancelledRequests.remove(requestId)

        val msgs = JSONArray()
        if (!systemPrompt.isNullOrBlank()) {
            msgs.put(JSONObject().put("role", "system").put("content", systemPrompt))
        }
        for (i in 0 until historyArr.length()) {
            val item = historyArr.optJSONObject(i) ?: continue
            val role = if (item.optString("role") == "assistant") "assistant" else "user"
            val text = item.optString("text").trim()
            if (text.isNotEmpty()) {
                msgs.put(JSONObject().put("role", role).put("content", text))
            }
        }
        val bodyObj = JSONObject()
            .put("model", apiModel)
            .put("messages", msgs)
            .put("stream", true)

        val url = if (baseUrl.endsWith("/chat/completions")) baseUrl else "$baseUrl/chat/completions"
        val req = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(bodyObj.toString().toRequestBody("application/json".toMediaType()))
            .build()

        try {
            val call = byomClient.newCall(req)
            activeCalls[requestId] = call
            call.execute().use { resp ->
                if (!resp.isSuccessful) {
                    val err = resp.body?.string().orEmpty().take(300)
                    emitStreamEvent(requestId, "error", JSONObject().put("message", "HTTP ${resp.code}: $err").put("code", resp.code))
                    return
                }
                val stream = resp.body?.byteStream() ?: run {
                    emitStreamEvent(requestId, "error", JSONObject().put("message", "Empty stream from custom API"))
                    return
                }
                BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (!line.startsWith("data:")) continue
                        val raw = line.substring(5).trim()
                        if (raw.isEmpty() || raw == "[DONE]") continue
                        runCatching {
                            val obj = JSONObject(raw)
                            val choice = obj.optJSONArray("choices")?.optJSONObject(0) ?: return@runCatching
                            val delta = choice.optJSONObject("delta") ?: choice.optJSONObject("message") ?: return@runCatching
                            val reason = delta.optString("reasoning_content")
                            if (reason.isNotEmpty()) emitStreamEvent(requestId, "thought", JSONObject().put("text", reason))
                            val text = delta.optString("content")
                            if (text.isNotEmpty()) emitStreamEvent(requestId, "text", JSONObject().put("text", text))
                        }
                    }
                }
                emitStreamEvent(
                    requestId,
                    "done",
                    JSONObject().put("durationMs", System.currentTimeMillis() - startMs).put("modelId", apiModel)
                )
            }
        } catch (e: Exception) {
            if (cancelledRequests.remove(requestId)) {
                emitStreamEvent(requestId, "done", JSONObject().put("durationMs", System.currentTimeMillis() - startMs).put("cancelled", true))
            } else {
                emitStreamEvent(requestId, "error", JSONObject().put("message", e.message ?: "Custom API error"))
            }
        } finally {
            activeCalls.remove(requestId)
        }
    }

    @JavascriptInterface
    fun stopChatStream(requestId: String) {
        cancelledRequests.add(requestId)
        activeCalls.remove(requestId)?.cancel()
    }

    // ---------------- Native Android Voice (STT & TTS) ----------------

    @JavascriptInterface
    fun startVoiceRecognition(language: String, continuous: Boolean) {
        val granted = ContextCompat.checkSelfPermission(appContext, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (granted) {
            voiceController.startListening(language, continuous)
            return
        }
        webView.post {
            onRequestPermission(Manifest.permission.RECORD_AUDIO) { ok ->
                emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
                if (ok) {
                    voiceController.startListening(language, continuous)
                } else {
                    emitToJs("sttError", JSONObject().put("message", "Microphone permission denied").toString())
                }
            }
        }
    }

    @JavascriptInterface
    fun stopVoiceRecognition() {
        voiceController.stopListening()
    }

    @JavascriptInterface
    fun cancelVoiceRecognition() {
        voiceController.cancelListening()
    }

    @Volatile
    private var streamVoiceLang: String = "en-IN"
    @Volatile
    private var streamUsesFish: Boolean = false
    @Volatile
    private var streamOfflineFirst: Boolean = true
    @Volatile
    private var streamOfflinePending: String? = null
    private val streamOfflineLock = Any()

    @JavascriptInterface
    fun speakText(text: String, language: String) {
        fishAudio.stop()
        voiceController.stopSpeaking()
        synchronized(streamOfflineLock) { streamOfflinePending = null }
        val clean = NativeVoiceController.cleanSpeechText(text)
        if (clean.isBlank()) {
            emitToJs("ttsDone", JSONObject().toString())
            return
        }
        if (fishAudio.shouldUseFish()) {
            fishAudio.speak(
                cleanText = clean,
                onCompleted = { err ->
                    val payload = JSONObject()
                    if (err != null) payload.put("error", err)
                    emitToJs("ttsDone", payload.toString())
                },
                onOfflineFallback = { fallbackText ->
                    voiceController.speak(fallbackText, language)
                }
            )
        } else {
            voiceController.speak(clean, language)
        }
    }

    @JavascriptInterface
    fun beginStreamingSpeech(language: String) {
        fishAudio.stop()
        voiceController.stopSpeaking()
        streamVoiceLang = language.ifBlank { "en-IN" }
        synchronized(streamOfflineLock) {
            streamOfflineFirst = true
            streamOfflinePending = null
        }
        streamUsesFish = fishAudio.shouldUseFish()
        if (streamUsesFish) {
            fishAudio.beginStreamSession(
                onCompleted = { err ->
                    val payload = JSONObject()
                    if (err != null) payload.put("error", err)
                    emitToJs("ttsDone", payload.toString())
                },
                onOfflineFallback = { fallbackText ->
                    voiceController.speak(fallbackText, streamVoiceLang)
                }
            )
        }
    }

    @JavascriptInterface
    fun enqueueSpeechChunk(clause: String, language: String) {
        val clean = NativeVoiceController.cleanSpeechText(clause)
        if (clean.isBlank()) return
        val lang = language.ifBlank { streamVoiceLang }
        if (streamUsesFish) {
            fishAudio.enqueueStreamClause(clean)
        } else {
            val toSpeakNow: String?
            val flushNow: Boolean
            synchronized(streamOfflineLock) {
                toSpeakNow = streamOfflinePending
                flushNow = streamOfflineFirst
                if (toSpeakNow != null) streamOfflineFirst = false
                streamOfflinePending = clean
            }
            if (toSpeakNow != null) {
                voiceController.speakQueued(toSpeakNow, lang, flush = flushNow, isFinal = false)
            }
        }
    }

    @JavascriptInterface
    fun endStreamingSpeech(language: String) {
        val lang = language.ifBlank { streamVoiceLang }
        if (streamUsesFish) {
            fishAudio.finishStreamSession()
        } else {
            val lastClause: String?
            val flushNow: Boolean
            synchronized(streamOfflineLock) {
                lastClause = streamOfflinePending
                streamOfflinePending = null
                flushNow = streamOfflineFirst
            }
            if (lastClause != null) {
                voiceController.speakQueued(lastClause, lang, flush = flushNow, isFinal = true)
            } else {
                emitToJs("ttsDone", JSONObject().toString())
            }
        }
    }

    @JavascriptInterface
    fun stopSpeaking() {
        synchronized(streamOfflineLock) { streamOfflinePending = null }
        fishAudio.stop()
        voiceController.stopSpeaking()
    }

    // ---------------- Fish.audio Free TTS & Voice Presets ----------------

    @JavascriptInterface
    fun getFishConfigJson(): String = fishAudio.getConfigJson()

    @JavascriptInterface
    fun setFishVoice(voiceId: String, voiceName: String) {
        fishAudio.selectVoice(voiceId, voiceName)
        emitToJs("onFishConfigUpdated", fishAudio.getConfigJson())
    }

    @JavascriptInterface
    fun setFishSettings(enabled: Boolean, model: String, apiKey: String) {
        fishAudio.isEnabled = enabled
        fishAudio.ttsModel = model
        if (apiKey.isNotBlank()) {
            fishAudio.apiKey = apiKey
        }
        emitToJs("onFishConfigUpdated", fishAudio.getConfigJson())
    }

    @JavascriptInterface
    fun setFishVoiceSpeed(speed: Float) {
        fishAudio.playbackSpeed = speed
        voiceController.setSpeechRate(speed)
        emitToJs("onFishConfigUpdated", fishAudio.getConfigJson())
    }

    @JavascriptInterface
    fun setFishStreamAudio(enabled: Boolean) {
        fishAudio.streamAudioEnabled = enabled
        emitToJs("onFishConfigUpdated", fishAudio.getConfigJson())
    }

    @JavascriptInterface
    fun vibrateAlert(style: String) {
        AndroidSystemHelper.vibrateAlert(appContext, style)
    }

    @JavascriptInterface
    fun searchFishVoicesAsync(requestId: String, query: String, language: String) {
        scope.launch {
            val raw = fishAudio.searchVoices(query, language)
            val obj = runCatching { JSONObject(raw) }.getOrElse {
                JSONObject().put("error", "Parse error").put("voices", JSONArray())
            }
            obj.put("requestId", requestId)
            emitToJs("onFishVoicesResult", obj.toString())
        }
    }

    @JavascriptInterface
    fun checkFishStatusAsync(requestId: String) {
        scope.launch {
            val raw = fishAudio.checkCreditsAndHealth()
            val obj = runCatching { JSONObject(raw) }.getOrElse {
                JSONObject().put("ok", false).put("creditText", "Check failed")
            }
            obj.put("requestId", requestId)
            emitToJs("onFishStatusResult", obj.toString())
        }
    }

    // ---------------- Sandboxed Local Shell (Terminal) ----------------

    @JavascriptInterface
    fun execLocalShell(requestId: String, sessionId: String, command: String) {
        scope.launch {
            val res = shellRunner.exec(sessionId.ifBlank { "1" }, command)
            res.put("requestId", requestId)
            emitToJs("onShellResult", res.toString())
        }
    }

    @JavascriptInterface
    fun execTermuxCommand(command: String): String {
        return runBlocking {
            shellRunner.exec("1", command).toString()
        }
    }

    // ---------------- System Utilities (Notifications, Share, Storage, Permissions, Files) ----------------

    @JavascriptInterface
    fun getPermissionsStatusJson(): String = AndroidSystemHelper.getPermissionsStatusJson(appContext)

    @JavascriptInterface
    fun requestAppPermission(kind: String) {
        when (kind.lowercase()) {
            "storage", "files" -> {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                    webView.post { AndroidSystemHelper.openAllFilesAccessSettings(appContext) }
                } else {
                    webView.post {
                        onRequestPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) {
                            emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
                        }
                    }
                }
                return
            }
            "install_apk", "install", "packages" -> {
                webView.post { AndroidSystemHelper.openInstallPackagesSettings(appContext) }
                return
            }
            "mic", "microphone" -> {
                webView.post {
                    onRequestPermission(Manifest.permission.RECORD_AUDIO) {
                        emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
                    }
                }
                return
            }
            "camera" -> {
                webView.post {
                    onRequestPermission(Manifest.permission.CAMERA) {
                        emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
                    }
                }
                return
            }
            "notifications", "notif" -> {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    val already = ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
                    if (already) {
                        emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
                    } else {
                        webView.post {
                            onRequestPermission(Manifest.permission.POST_NOTIFICATIONS) { ok ->
                                emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
                                if (!ok) AndroidSystemHelper.openNotificationSettings(appContext)
                            }
                        }
                    }
                } else {
                    emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
                }
                return
            }
            "settings" -> {
                openAppSettings()
                return
            }
            "accessibility" -> {
                openAccessibilitySettings()
                return
            }
        }
    }

    @JavascriptInterface
    fun openFileWithSystem(path: String): String =
        AndroidSystemHelper.openFileWithSystem(appContext, path).toString()

    @JavascriptInterface
    fun shareFilePath(path: String): String =
        AndroidSystemHelper.shareFile(appContext, path).toString()

    @JavascriptInterface
    fun copyFileToDownloads(path: String): String =
        AndroidSystemHelper.copyFileToDownloads(appContext, path).toString()

    @JavascriptInterface
    fun listWorkspaceDirJson(path: String): String =
        AndroidSystemHelper.listDirectoryJson(appContext, path)

    @JavascriptInterface
    fun readWorkspaceFileJson(path: String): String =
        AndroidSystemHelper.readFileSnippet(appContext, path).toString()

    @JavascriptInterface
    fun writeWorkspaceFileJson(path: String, content: String): String {
        val base = AndroidSystemHelper.getDefaultWorkspaceDir(appContext)
        val clean = path.trim().removePrefix("file://").replace('\\', '/')
        if (clean.isBlank()) return JSONObject().put("ok", false).put("message", "Empty path").toString()
        val file = if (clean.startsWith("/")) File(clean) else File(base, clean)
        return runCatching {
            file.parentFile?.mkdirs()
            file.writeText(content, Charsets.UTF_8)
            JSONObject().put("ok", true).put("path", file.absolutePath).put("name", file.name).toString()
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("message", e.message ?: "Write failed").toString()
        }
    }

    @JavascriptInterface
    fun deleteWorkspaceFileJson(path: String): String {
        val target = AndroidSystemHelper.resolveExistingFile(appContext, path)
            ?: return JSONObject().put("ok", false).put("message", "Not found").toString()
        val ok = runCatching {
            if (target.isDirectory) target.deleteRecursively() else target.delete()
        }.getOrDefault(false)
        return JSONObject().put("ok", ok).put("message", if (ok) "Deleted" else "Delete failed").toString()
    }

    @JavascriptInterface
    fun probeDeviceToolsJson(): String = AndroidSystemHelper.probeDeviceToolsJson(appContext)

    @JavascriptInterface
    fun getCheckpointsJson(): String = toolExecutor.getCheckpointsJson()

    @JavascriptInterface
    fun restoreCheckpointJson(id: String): String = toolExecutor.restoreCheckpoint(id).toString()

    @JavascriptInterface
    fun showNotification(title: String, body: String): Boolean {
        return AndroidSystemHelper.showNotification(appContext, title, body)
    }

    @JavascriptInterface
    fun getStorageInfoJson(): String = AndroidSystemHelper.getStorageInfoJson(appContext)

    @JavascriptInterface
    fun shareText(title: String, text: String) {
        webView.post {
            runCatching { AndroidSystemHelper.shareText(context, title, text) }
                .onFailure { Log.w(TAG, "shareText failed: ${it.message}") }
        }
    }

    @JavascriptInterface
    fun copyToClipboard(text: String) {
        webView.post {
            val cm = appContext.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Echoo", text))
        }
    }

    @JavascriptInterface
    fun openExternalUrl(url: String) {
        webView.post {
            runCatching {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.onFailure {
                Log.w(TAG, "Failed opening URL $url: ${it.message}")
            }
        }
    }

    @JavascriptInterface
    fun openAppSettings() {
        webView.post {
            runCatching {
                val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", appContext.packageName, null)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }
        }
    }

    @JavascriptInterface
    fun openAccessibilitySettings() {
        webView.post {
            runCatching {
                context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    @JavascriptInterface
    fun saveTextFile(filename: String, content: String): Boolean {
        return AndroidSystemHelper.saveBytesToDownloads(
            appContext,
            filename,
            "text/plain",
            content.toByteArray(Charsets.UTF_8)
        ) != null
    }

    @JavascriptInterface
    fun saveFileBase64(filename: String, mimeType: String, base64Data: String): String {
        return AndroidSystemHelper.saveBase64ToDownloads(appContext, filename, mimeType, base64Data) ?: ""
    }

    @JavascriptInterface
    fun openInAppBrowser(target: String, title: String) {
        val browser = inAppBrowser
        if (browser != null) {
            browser.open(target, title.ifBlank { "Echoo Browser" })
        } else {
            val u = if (target.startsWith("http://", true) || target.startsWith("https://", true)) target else ""
            if (u.isNotBlank()) openExternalUrl(u)
        }
    }

    @JavascriptInterface
    fun startBackgroundServer(name: String, command: String): String =
        shellRunner.startBackgroundServer(name, command, "1").toString()

    @JavascriptInterface
    fun stopBackgroundServer(id: String): String =
        shellRunner.stopBackgroundServer(id).toString()

    @JavascriptInterface
    fun listBackgroundServersJson(): String =
        shellRunner.listBackgroundServersJson()

    @JavascriptInterface
    fun setVaultEnvJson(envJson: String) {
        shellRunner.setVaultEnvJson(envJson)
    }

    // ---------------- Compute Mode, Oracle MCP, GitHub Sync/CI, WorkManager Scheduler & Checkpoints ----------------

    private fun emitAsyncResult(callbackId: String, payload: JSONObject) {
        emitToJs(
            "onNativeAsyncResult",
            JSONObject()
                .put("id", callbackId)
                .put("result", payload)
                .toString()
        )
    }

    @JavascriptInterface
    fun saveComputeConfigJson(configJson: String): String {
        val merged = RemoteMcpClient.saveConfig(appContext, configJson)
        return RemoteMcpClient.toJson(merged).put("ok", true).toString()
    }

    @JavascriptInterface
    fun getComputeConfigJson(): String {
        return RemoteMcpClient.toJson(RemoteMcpClient.loadConfig(appContext)).toString()
    }

    @JavascriptInterface
    fun testRemoteMcpAsync(callbackId: String, mcpUrl: String, mcpToken: String) {
        scope.launch {
            val saved = RemoteMcpClient.loadConfig(appContext)
            val url = mcpUrl.trim().ifBlank { saved.mcpUrl }
            val tok = mcpToken.trim().ifBlank { saved.mcpToken }
            val res = RemoteMcpClient.testConnection(url, tok)
            emitAsyncResult(callbackId, res)
        }
    }

    @JavascriptInterface
    fun bindProjectWorkspace(projectId: String, projectName: String, isGitHub: Boolean): String {
        val ws = AndroidSystemHelper.resolveWorkspaceDir(
            appContext,
            projectId.takeIf { it.isNotBlank() },
            projectName.takeIf { it.isNotBlank() },
            isGitHub
        )
        shellRunner.setWorkingDir("1", ws.absolutePath)
        val diskFiles = JSONArray()
        var count = 0
        runCatching {
            val baseLen = ws.canonicalPath.length
            ws.walkTopDown()
                .maxDepth(4)
                .onEnter { dir -> dir.name !in setOf(".git", ".echoo", "node_modules", "build", ".gradle") }
                .filter { it.isFile }
                .take(120)
                .forEach { f ->
                    count++
                    val rel = f.canonicalPath.substring(baseLen).trimStart(File.separatorChar).replace(File.separatorChar, '/')
                    if (rel.isNotBlank()) {
                        diskFiles.put(
                            JSONObject()
                                .put("name", rel)
                                .put("path", f.absolutePath)
                                .put("size", f.length())
                        )
                    }
                }
        }
        return JSONObject()
            .put("ok", true)
            .put("projectId", projectId.ifBlank { "default" })
            .put("projectName", projectName.ifBlank { "Default" })
            .put("workspacePath", ws.absolutePath)
            .put("fileCount", count)
            .put("files", diskFiles)
            .toString()
    }

    @JavascriptInterface
    fun githubPullRepoAsync(
        callbackId: String,
        repo: String,
        branch: String,
        token: String,
        projectId: String,
        projectName: String
    ) {
        scope.launch {
            val res = GitHubRepoSyncService.pullRepoToWorkspace(
                context = appContext,
                repoInput = repo,
                branchInput = branch,
                tokenInput = token,
                projectId = projectId,
                projectName = projectName
            )
            emitAsyncResult(callbackId, res)
        }
    }

    @JavascriptInterface
    fun githubPushFilesAsync(
        callbackId: String,
        repo: String,
        branch: String,
        token: String,
        commitMsg: String,
        filesJson: String,
        projectId: String,
        projectName: String
    ) {
        scope.launch {
            val wsRoot = AndroidSystemHelper.resolveWorkspaceDir(
                appContext,
                projectId.takeIf { it.isNotBlank() },
                projectName.takeIf { it.isNotBlank() },
                isGitHub = true
            )
            val filesArr = runCatching { JSONArray(filesJson) }.getOrElse { JSONArray() }
            val res = GitHubRepoSyncService.commitAndPushFiles(
                context = appContext,
                repoInput = repo,
                branchInput = branch,
                tokenInput = token,
                commitMessage = commitMsg,
                filesArray = filesArr,
                wsRoot = wsRoot
            )
            emitAsyncResult(callbackId, res)
        }
    }

    @JavascriptInterface
    fun githubTriggerBuildAsync(
        callbackId: String,
        repo: String,
        workflow: String,
        branch: String,
        token: String
    ) {
        scope.launch {
            val res = GitHubRepoSyncService.triggerWorkflowDispatch(
                context = appContext,
                repoInput = repo,
                workflowInput = workflow,
                branchInput = branch,
                tokenInput = token
            )
            emitAsyncResult(callbackId, res)
        }
    }

    @JavascriptInterface
    fun githubFetchApkAsync(
        callbackId: String,
        repo: String,
        token: String,
        runIdStr: String,
        autoInstall: Boolean
    ) {
        scope.launch {
            val runId = runIdStr.trim().toLongOrNull() ?: 0L
            val res = GitHubRepoSyncService.fetchWorkflowStatusAndApk(
                context = appContext,
                repoInput = repo,
                tokenInput = token,
                runIdInput = runId,
                autoInstall = autoInstall
            )
            emitAsyncResult(callbackId, res)
        }
    }

    @JavascriptInterface
    fun scheduleBackgroundJobJson(jobJson: String): String =
        EchooBackgroundScheduler.scheduleJob(appContext, jobJson).toString()

    @JavascriptInterface
    fun listScheduledJobsJson(): String =
        EchooBackgroundScheduler.listJobsJson(appContext)

    @JavascriptInterface
    fun clearMissedNotifFlag() {
        EchooBackgroundScheduler.clearMissedNotifFlag(appContext)
    }

    @JavascriptInterface
    fun runScheduledJobNowAsync(callbackId: String, jobId: String) {
        scope.launch {
            val res = EchooBackgroundScheduler.runJobById(appContext, jobId)
            emitAsyncResult(callbackId, res)
        }
    }

    @JavascriptInterface
    fun cancelScheduledJob(jobId: String): String =
        EchooBackgroundScheduler.cancelJob(appContext, jobId).toString()

    @JavascriptInterface
    fun testNtfyNotificationAsync(callbackId: String, ntfyUrl: String, topic: String) {
        scope.launch {
            val saved = RemoteMcpClient.loadConfig(appContext)
            val res = EchooBackgroundScheduler.sendNtfyNotification(
                ntfyUrl = ntfyUrl.ifBlank { saved.ntfyUrl },
                topic = topic.ifBlank { saved.ntfyTopic },
                title = "Echoo Push Alert Test",
                body = "ntfy push channel connected cleanly."
            )
            emitAsyncResult(callbackId, res)
        }
    }

    @JavascriptInterface
    fun saveStateCheckpointJson(snapshotJson: String, syncToOracle: Boolean): String =
        EchooCheckpointManager.saveCheckpoint(appContext, snapshotJson, syncToOracle).toString()

    @JavascriptInterface
    fun loadStateCheckpointJson(): String =
        EchooCheckpointManager.loadCheckpoint(appContext).toString()

    @JavascriptInterface
    fun syncStateToOracleAsync(callbackId: String, mode: String, snapshotJson: String) {
        scope.launch {
            val cfg = RemoteMcpClient.loadConfig(appContext)
            val res = if (mode.equals("pull", true)) {
                RemoteMcpClient.fetchStateFromOracle(cfg.mcpUrl, cfg.mcpToken)
            } else {
                val saveRes = EchooCheckpointManager.saveCheckpoint(appContext, snapshotJson.ifBlank { "{}" }, syncToOracle = true)
                saveRes
            }
            emitAsyncResult(callbackId, res)
        }
    }

    fun onHostResume() {
        pushAuthState()
        emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
    }

    fun destroy() {
        callbackServerJob?.cancel()
        oauthManager.stopLocalCallbackServer()
        fishAudio.destroy()
        voiceController.destroy()
        shellRunner.stopAllServers()
        inAppBrowser?.destroy()
        activeCalls.values.forEach { runCatching { it.cancel() } }
        activeCalls.clear()
    }

    private fun emitStreamEvent(requestId: String, type: String, payload: JSONObject) {
        val obj = JSONObject()
            .put("requestId", requestId)
            .put("type", type)
            .put("data", payload)
        emitToJs("onStreamEvent", obj.toString())
    }

    private fun launchBrowser(url: String) {
        val uri = Uri.parse(url)
        val launchedCustomTab = runCatching {
            val customTabs = CustomTabsIntent.Builder().setShowTitle(true).build()
            customTabs.launchUrl(context, uri)
            true
        }.getOrDefault(false)

        if (!launchedCustomTab) {
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure {
                lastAuthError = "No browser app found to open Google sign-in."
                pushAuthState()
            }
        }
    }
}
