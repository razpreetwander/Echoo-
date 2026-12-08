package com.echoo.app.auth

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class AntigravityAuthState(
    val isLoggedIn: Boolean = false,
    val email: String = "",
    val name: String = "",
    val picture: String = "",
    val projectId: String = "",
    val tier: String = "",
    val endpointUrl: String = "",
    val selectedModelId: String = "",
    val isListeningForCallback: Boolean = false,
    val isSigningIn: Boolean = false,
    val pendingAuthUrl: String = "",
    val authError: String = "",
    val validationUrl: String = "",
    val validationReason: String = "",
    val authStep: String = ""
)

class AntigravityAuthStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    var accessToken: String
        get() = prefs.getString(KEY_ACCESS_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ACCESS_TOKEN, value).apply()

    var refreshToken: String
        get() = prefs.getString(KEY_REFRESH_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_REFRESH_TOKEN, value).apply()

    var expiresAtMs: Long
        get() = prefs.getLong(KEY_EXPIRES_AT, 0L)
        set(value) = prefs.edit().putLong(KEY_EXPIRES_AT, value).apply()

    var email: String
        get() = prefs.getString(KEY_EMAIL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_EMAIL, value).apply()

    var name: String
        get() = prefs.getString(KEY_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_NAME, value).apply()

    var pictureUrl: String
        get() = prefs.getString(KEY_PICTURE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_PICTURE, value).apply()

    var projectId: String
        get() = (prefs.getString(KEY_PROJECT_ID, "") ?: "").let { if (it == LEGACY_BLOCKED_PROJECT_ID) "" else it }
        set(value) = prefs.edit().putString(KEY_PROJECT_ID, value.trim()).apply()

    var tier: String
        get() = prefs.getString(KEY_TIER, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TIER, value).apply()

    var endpointUrl: String
        get() = prefs.getString(KEY_ENDPOINT_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ENDPOINT_URL, value).apply()

    var selectedModelId: String
        get() = prefs.getString(KEY_SELECTED_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SELECTED_MODEL, value).apply()

    var cachedModelsJson: String
        get() = prefs.getString(KEY_CACHED_MODELS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CACHED_MODELS, value).apply()

    var validationUrl: String
        get() = prefs.getString(KEY_VALIDATION_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_VALIDATION_URL, value).apply()

    var validationReason: String
        get() = prefs.getString(KEY_VALIDATION_REASON, "") ?: ""
        set(value) = prefs.edit().putString(KEY_VALIDATION_REASON, value).apply()

    var authStep: String
        get() = prefs.getString(KEY_AUTH_STEP, "") ?: ""
        set(value) = prefs.edit().putString(KEY_AUTH_STEP, value).apply()

    val isLoggedIn: Boolean
        get() = accessToken.isNotBlank() || refreshToken.isNotBlank()

    fun saveTokens(
        accessToken: String,
        refreshToken: String?,
        expiresInSeconds: Long = 3600L
    ) {
        val editor = prefs.edit()
            .putString(KEY_ACCESS_TOKEN, accessToken)
            .putLong(KEY_EXPIRES_AT, System.currentTimeMillis() + expiresInSeconds * 1000L)
        if (!refreshToken.isNullOrBlank()) {
            editor.putString(KEY_REFRESH_TOKEN, refreshToken)
        }
        editor.apply()
    }

    fun saveProfile(email: String, name: String, pictureUrl: String) {
        prefs.edit()
            .putString(KEY_EMAIL, email)
            .putString(KEY_NAME, name)
            .putString(KEY_PICTURE, pictureUrl)
            .apply()
    }

    fun saveProjectInfo(projectId: String, tier: String, endpointUrl: String = this.endpointUrl) {
        prefs.edit()
            .putString(KEY_PROJECT_ID, projectId.trim())
            .putString(KEY_TIER, tier)
            .putString(KEY_ENDPOINT_URL, endpointUrl.trim())
            .apply()
    }

    fun saveValidationState(step: String, url: String = "", reason: String = "") {
        prefs.edit()
            .putString(KEY_AUTH_STEP, step)
            .putString(KEY_VALIDATION_URL, url)
            .putString(KEY_VALIDATION_REASON, reason)
            .apply()
    }

    fun clearValidationState() {
        prefs.edit()
            .remove(KEY_VALIDATION_URL)
            .remove(KEY_VALIDATION_REASON)
            .apply()
    }

    fun clearAuth() {
        prefs.edit()
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .remove(KEY_EXPIRES_AT)
            .remove(KEY_EMAIL)
            .remove(KEY_NAME)
            .remove(KEY_PICTURE)
            .remove(KEY_PROJECT_ID)
            .remove(KEY_TIER)
            .remove(KEY_ENDPOINT_URL)
            .remove(KEY_CACHED_MODELS)
            .remove(KEY_VALIDATION_URL)
            .remove(KEY_VALIDATION_REASON)
            .remove(KEY_AUTH_STEP)
            .apply()
    }

    fun snapshot(
        isListeningForCallback: Boolean = false,
        isSigningIn: Boolean = false,
        pendingAuthUrl: String = "",
        authError: String = ""
    ): AntigravityAuthState {
        return AntigravityAuthState(
            isLoggedIn = isLoggedIn,
            email = email,
            name = name,
            picture = pictureUrl,
            projectId = projectId,
            tier = tier,
            endpointUrl = endpointUrl,
            selectedModelId = selectedModelId,
            isListeningForCallback = isListeningForCallback,
            isSigningIn = isSigningIn,
            pendingAuthUrl = pendingAuthUrl,
            authError = authError,
            validationUrl = validationUrl,
            validationReason = validationReason,
            authStep = authStep
        )
    }

    fun snapshotJson(
        isListeningForCallback: Boolean = false,
        isSigningIn: Boolean = false,
        pendingAuthUrl: String = "",
        authError: String = ""
    ): String {
        return json.encodeToString(snapshot(isListeningForCallback, isSigningIn, pendingAuthUrl, authError))
    }

    companion object {
        private const val PREFS_NAME = "echoo_antigravity_auth"
        private const val KEY_ACCESS_TOKEN = "access_token"
        private const val KEY_REFRESH_TOKEN = "refresh_token"
        private const val KEY_EXPIRES_AT = "expires_at"
        private const val KEY_EMAIL = "email"
        private const val KEY_NAME = "name"
        private const val KEY_PICTURE = "picture_url"
        private const val KEY_PROJECT_ID = "project_id"
        private const val KEY_TIER = "tier"
        private const val KEY_ENDPOINT_URL = "endpoint_url"
        private const val KEY_SELECTED_MODEL = "selected_model_id"
        private const val KEY_CACHED_MODELS = "cached_models_json"
        private const val KEY_VALIDATION_URL = "validation_url"
        private const val KEY_VALIDATION_REASON = "validation_reason"
        private const val KEY_AUTH_STEP = "auth_step"
        private const val LEGACY_BLOCKED_PROJECT_ID = "rising-fact-p41fc"
        const val DEFAULT_PROJECT_ID = ""
    }
}
