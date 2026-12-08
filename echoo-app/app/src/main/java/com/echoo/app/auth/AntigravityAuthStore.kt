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
    val projectId: String = "rising-fact-p41fc",
    val tier: String = "",
    val selectedModelId: String = "",
    val isListeningForCallback: Boolean = false,
    val isSigningIn: Boolean = false,
    val pendingAuthUrl: String = "",
    val authError: String = ""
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
        get() = (prefs.getString(KEY_PROJECT_ID, DEFAULT_PROJECT_ID) ?: DEFAULT_PROJECT_ID).ifBlank { DEFAULT_PROJECT_ID }
        set(value) = prefs.edit().putString(KEY_PROJECT_ID, value.ifBlank { DEFAULT_PROJECT_ID }).apply()

    var tier: String
        get() = prefs.getString(KEY_TIER, "") ?: ""
        set(value) = prefs.edit().putString(KEY_TIER, value).apply()

    var selectedModelId: String
        get() = prefs.getString(KEY_SELECTED_MODEL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SELECTED_MODEL, value).apply()

    var cachedModelsJson: String
        get() = prefs.getString(KEY_CACHED_MODELS, "") ?: ""
        set(value) = prefs.edit().putString(KEY_CACHED_MODELS, value).apply()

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

    fun saveProjectInfo(projectId: String, tier: String) {
        prefs.edit()
            .putString(KEY_PROJECT_ID, projectId.ifBlank { DEFAULT_PROJECT_ID })
            .putString(KEY_TIER, tier)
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
            .remove(KEY_CACHED_MODELS)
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
            selectedModelId = selectedModelId,
            isListeningForCallback = isListeningForCallback,
            isSigningIn = isSigningIn,
            pendingAuthUrl = pendingAuthUrl,
            authError = authError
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
        private const val KEY_SELECTED_MODEL = "selected_model_id"
        private const val KEY_CACHED_MODELS = "cached_models_json"
        const val DEFAULT_PROJECT_ID = "rising-fact-p41fc"
    }
}
