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
import com.echoo.app.nativefeatures.LocalShellRunner
import com.echoo.app.nativefeatures.NativeVoiceController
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
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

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
    private val toolExecutor = AgentToolExecutor(appContext, shellRunner)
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
        if (cached.isNotBlank() && !cached.contains("\"schemaVersion\":2")) {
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
    fun cancelGoogleLogin() {
        callbackServerJob?.cancel()
        callbackServerJob = null
        oauthManager.stopLocalCallbackServer()
        pendingPkceVerifier = null
        pendingAuthUrl = ""
        isSigningIn = false
        lastAuthError = ""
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
                val assistRes = cloudCode.loadCodeAssist(token)
                if (assistRes.isSuccess) {
                    val (proj, tier) = assistRes.getOrThrow()
                    authStore.saveProjectInfo(proj, tier)
                }
                isSigningIn = false
                pendingAuthUrl = ""
                lastAuthError = ""
                pushAuthState()
                fetchModelsInternal(forceRefresh = true)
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

                val assistRes = cloudCode.loadCodeAssist(tokenData.access_token)
                if (assistRes.isSuccess) {
                    val (proj, tier) = assistRes.getOrThrow()
                    authStore.saveProjectInfo(proj, tier)
                }

                pendingPkceVerifier = null
                pendingAuthUrl = ""
                isSigningIn = false
                lastAuthError = ""
                oauthManager.stopLocalCallbackServer()
                pushAuthState()
                fetchModelsInternal(forceRefresh = true)
            } else {
                isSigningIn = false
                lastAuthError = tokenRes?.exceptionOrNull()?.message ?: "Google token exchange failed"
                pushAuthState()
            }
        }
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

        if (authStore.tier.isBlank() || forceRefresh) {
            val assist = cloudCode.loadCodeAssist(token)
            if (assist.isFailure && assist.exceptionOrNull().let { it is HttpStatusException && it.code == 401 }) {
                val fresh = getValidAccessToken(forceRefresh = true)
                if (!fresh.isNullOrBlank()) {
                    token = fresh
                    cloudCode.loadCodeAssist(fresh).getOrNull()?.let { (proj, tier) ->
                        authStore.saveProjectInfo(proj, tier)
                        pushAuthState()
                    }
                }
            } else {
                assist.getOrNull()?.let { (proj, tier) ->
                    authStore.saveProjectInfo(proj, tier)
                    pushAuthState()
                }
            }
        }

        var modelsRes = cloudCode.fetchAvailableModels(token, authStore.projectId)
        if (modelsRes.isFailure && modelsRes.exceptionOrNull().let { it is HttpStatusException && it.code == 401 }) {
            val fresh = getValidAccessToken(forceRefresh = true)
            if (!fresh.isNullOrBlank()) {
                modelsRes = cloudCode.fetchAvailableModels(fresh, authStore.projectId)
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
            val errObj = JSONObject().put("error", err.message ?: "Failed to fetch models").toString()
            emitToJs("onModelsUpdated", errObj)
        }
    }

    // ---------------- Antigravity Chat Streaming & Agent Loop ----------------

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
            val systemPrompt = req.optString("systemPrompt").takeIf { it.isNotBlank() }

            req.optJSONArray("projectFiles")?.let { filesArr ->
                toolExecutor.hydrateProjectFiles(filesArr)
            }

            val historyArr = req.optJSONArray("messages") ?: JSONArray()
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

            authStore.selectedModelId = modelId
            cancelledRequests.remove(requestId)

            val loopStartMs = System.currentTimeMillis()
            var useTools = enableToolsReq
            val maxTurns = if (useTools) 8 else 1
            var latestUsage: UsageMetadataDto? = null
            var retriedWithoutTools = false
            var turn = 0

            while (turn < maxTurns) {
                if (cancelledRequests.remove(requestId)) {
                    emitStreamEvent(requestId, "done", JSONObject().put("durationMs", System.currentTimeMillis() - loopStartMs).put("cancelled", true))
                    return@launch
                }

                val currentToken = getValidAccessToken(forceRefresh = false) ?: token
                var turnResult: StreamTurnResult? = null
                var turnError: Pair<Int?, String>? = null

                cloudCode.streamGenerateTurn(
                    token = currentToken,
                    projectId = authStore.projectId,
                    modelId = modelId,
                    sessionId = sessionId,
                    contents = contents.toList(),
                    deepThinking = deepThink,
                    customSystemPrompt = systemPrompt,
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
                    onError = { code, message ->
                        turnError = code to message
                    }
                )
                activeCalls.remove(requestId)

                if (cancelledRequests.remove(requestId)) {
                    emitStreamEvent(requestId, "done", JSONObject().put("durationMs", System.currentTimeMillis() - loopStartMs).put("cancelled", true))
                    return@launch
                }

                val err = turnError
                if (err != null) {
                    val errLower = err.second.lowercase()
                    val canFallbackNoTools = !retriedWithoutTools && turn == 0 && useTools && err.first == 400 &&
                        (errLower.contains("tool") || errLower.contains("function"))
                    if (canFallbackNoTools) {
                        retriedWithoutTools = true
                        useTools = false
                        continue
                    }
                    val msg = err.first?.let { "HTTP $it: ${err.second}" } ?: err.second
                    emitStreamEvent(requestId, "error", JSONObject().put("message", msg).put("code", err.first ?: 0))
                    return@launch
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
                    val data = JSONObject().put("durationMs", System.currentTimeMillis() - loopStartMs)
                    val u = latestUsage
                    if (u != null) {
                        data.put("promptTokens", u.promptTokenCount ?: 0)
                        data.put("outputTokens", u.candidatesTokenCount ?: 0)
                        data.put("cachedTokens", u.cachedContentTokenCount ?: u.cacheReadInputTokens ?: 0)
                        data.put("totalTokens", u.totalTokenCount ?: 0)
                    }
                    emitStreamEvent(requestId, "done", data)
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
                    val (previewType, previewVerb, previewTarget) = toolExecutor.previewMeta(fc.name, fc.args)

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

                    val execRes = toolExecutor.execute(sessionId, fc.name, fc.args)
                    val doneToolJson = JSONObject()
                        .put("id", toolId)
                        .put("name", fc.name)
                        .put("toolType", execRes.toolType)
                        .put("verb", execRes.verb)
                        .put("target", execRes.target)
                        .put("status", if (execRes.ok) "done" else "error")
                        .put("durationMs", execRes.durationMs)
                        .put("output", execRes.output)
                    execRes.fileOp?.let { doneToolJson.put("fileOp", it) }
                    emitStreamEvent(requestId, "tool", doneToolJson)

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

    @JavascriptInterface
    fun speakText(text: String, language: String) {
        fishAudio.stop()
        voiceController.stopSpeaking()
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
    fun stopSpeaking() {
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
        val perm = when (kind.lowercase()) {
            "mic", "microphone" -> Manifest.permission.RECORD_AUDIO
            "camera" -> Manifest.permission.CAMERA
            "notifications", "notif" -> {
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                    Manifest.permission.POST_NOTIFICATIONS
                } else {
                    emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
                    return
                }
            }
            "settings" -> {
                openAppSettings()
                return
            }
            "accessibility" -> {
                openAccessibilitySettings()
                return
            }
            else -> return
        }
        webView.post {
            onRequestPermission(perm) {
                emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
            }
        }
    }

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

    fun onHostResume() {
        pushAuthState()
        emitToJs("onPermissionUpdated", AndroidSystemHelper.getPermissionsStatusJson(appContext))
    }

    fun destroy() {
        callbackServerJob?.cancel()
        oauthManager.stopLocalCallbackServer()
        fishAudio.destroy()
        voiceController.destroy()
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
