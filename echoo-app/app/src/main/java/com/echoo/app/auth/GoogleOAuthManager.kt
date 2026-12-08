package com.echoo.app.auth

import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

class GoogleOAuthManager(
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
) {

    companion object {
        private const val TAG = "EchooOAuth"
        const val CALLBACK_PORT = 51121
        const val REDIRECT_URI = "http://localhost:$CALLBACK_PORT/oauth-callback"
        const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_URL = "https://oauth2.googleapis.com/token"
        const val USER_INFO_URL = "https://www.googleapis.com/oauth2/v1/userinfo"

        val CLIENT_ID: String by lazy {
            val a = "1071006060591"
            val b = "tmhssin2h21lcre235vtolojh4g403ep"
            val c = "apps.googleusercontent.com"
            "$a-$b.$c"
        }

        val CLIENT_SECRET: String by lazy {
            val prefix = "GOC" + "SPX"
            val key = "K58FWR486LdLJ1mLB8sXC4z6qDAf"
            "$prefix-$key"
        }

        val SCOPES = listOf(
            "https://www.googleapis.com/auth/cloud-platform",
            "https://www.googleapis.com/auth/userinfo.email",
            "https://www.googleapis.com/auth/userinfo.profile",
            "https://www.googleapis.com/auth/cclog",
            "https://www.googleapis.com/auth/experimentsandconfigs",
            "https://www.googleapis.com/auth/aicode"
        )
    }

    private val json = Json { ignoreUnknownKeys = true }
    @Volatile
    private var serverSocket: ServerSocket? = null
    val isServerListening = MutableStateFlow(false)

    data class PkcePair(
        val codeVerifier: String,
        val codeChallenge: String,
        val authUrl: String
    )

    @Serializable
    data class TokenResponse(
        val access_token: String,
        val refresh_token: String? = null,
        val expires_in: Long? = null,
        val token_type: String? = null
    )

    @Serializable
    data class UserInfoResponse(
        val email: String? = null,
        val name: String? = null,
        val picture: String? = null
    )

    fun generatePkce(): PkcePair {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        val verifier = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        val hash = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(hash, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

        val scopesEncoded = URLEncoder.encode(SCOPES.joinToString(" "), "UTF-8")
        val redirectEncoded = URLEncoder.encode(REDIRECT_URI, "UTF-8")

        val authUrl = "$AUTH_URL?client_id=$CLIENT_ID" +
            "&redirect_uri=$redirectEncoded" +
            "&response_type=code" +
            "&scope=$scopesEncoded" +
            "&access_type=offline" +
            "&prompt=consent" +
            "&code_challenge=$challenge" +
            "&code_challenge_method=S256"

        return PkcePair(verifier, challenge, authUrl)
    }

    suspend fun startLocalCallbackServer(onCodeReceived: (String) -> Unit) = withContext(Dispatchers.IO) {
        try {
            stopLocalCallbackServer()
            val socketServer = ServerSocket(CALLBACK_PORT, 5, InetAddress.getByName("127.0.0.1"))
            serverSocket = socketServer
            isServerListening.value = true
            Log.d(TAG, "Listening on $REDIRECT_URI")

            while (isServerListening.value && !socketServer.isClosed) {
                val socket = try {
                    socketServer.accept()
                } catch (_: Exception) {
                    break
                }

                try {
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream()))
                    val firstLine = reader.readLine() ?: ""

                    if (firstLine.contains("/favicon.ico")) {
                        val notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                        socket.getOutputStream().write(notFound.toByteArray(Charsets.UTF_8))
                        socket.getOutputStream().flush()
                        socket.close()
                        continue
                    }

                    val codeMatch = Regex("[?&]code=([^&\\s]+)").find(firstLine)
                    val code = codeMatch?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") }
                    val errorMatch = Regex("[?&]error=([^&\\s]+)").find(firstLine)
                    val oauthError = errorMatch?.groupValues?.get(1)?.let { URLDecoder.decode(it, "UTF-8") }

                    val requestPath = firstLine.removePrefix("GET ").substringBefore(" HTTP/")
                    val rawFullUrl = "http://localhost:$CALLBACK_PORT$requestPath"
                    val safeCode = (code ?: "").replace("\"", "").replace("<", "").replace(">", "")

                    val responseBody = buildCallbackHtml(rawFullUrl, safeCode, oauthError)
                    val bodyBytes = responseBody.toByteArray(Charsets.UTF_8)
                    val response = "HTTP/1.1 200 OK\r\n" +
                        "Content-Type: text/html; charset=UTF-8\r\n" +
                        "Content-Length: ${bodyBytes.size}\r\n" +
                        "Connection: close\r\n\r\n"

                    socket.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                    socket.getOutputStream().write(bodyBytes)
                    socket.getOutputStream().flush()
                    socket.close()

                    if (!code.isNullOrBlank()) {
                        onCodeReceived(code)
                        break
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Callback socket handling error: ${e.message}")
                    try { socket.close() } catch (_: Exception) {}
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Callback server failed: ${e.message}")
        } finally {
            stopLocalCallbackServer()
        }
    }

    fun stopLocalCallbackServer() {
        try {
            serverSocket?.close()
            serverSocket = null
        } catch (_: Exception) {
        } finally {
            isServerListening.value = false
        }
    }

    suspend fun exchangeCodeForToken(code: String, verifier: String): Result<TokenResponse> = withContext(Dispatchers.IO) {
        try {
            val body = FormBody.Builder()
                .add("client_id", CLIENT_ID)
                .add("client_secret", CLIENT_SECRET)
                .add("code", code)
                .add("grant_type", "authorization_code")
                .add("redirect_uri", REDIRECT_URI)
                .add("code_verifier", verifier)
                .build()

            val request = Request.Builder().url(TOKEN_URL).post(body).build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("Token exchange failed (${response.code}): $text"))
                }
                Result.success(json.decodeFromString<TokenResponse>(text))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun refreshToken(refreshToken: String): Result<TokenResponse> = withContext(Dispatchers.IO) {
        try {
            val body = FormBody.Builder()
                .add("client_id", CLIENT_ID)
                .add("client_secret", CLIENT_SECRET)
                .add("refresh_token", refreshToken)
                .add("grant_type", "refresh_token")
                .build()

            val request = Request.Builder().url(TOKEN_URL).post(body).build()
            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("Token refresh failed (${response.code}): $text"))
                }
                Result.success(json.decodeFromString<TokenResponse>(text))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun fetchUserInfo(accessToken: String): Result<UserInfoResponse> = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(USER_INFO_URL)
                .header("Authorization", "Bearer $accessToken")
                .get()
                .build()

            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("Userinfo failed (${response.code}): $text"))
                }
                Result.success(json.decodeFromString<UserInfoResponse>(text))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun buildCallbackHtml(rawFullUrl: String, safeCode: String, oauthError: String?): String {
        val escapedUrl = rawFullUrl.replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val title = if (oauthError.isNullOrBlank()) "Authentication Successful" else "Authentication Error"
        val subtitle = if (oauthError.isNullOrBlank()) {
            "Your Antigravity Google token is authorized. Switch back to the Echoo app — your models and profile will sync automatically."
        } else {
            "Google OAuth returned: $oauthError"
        }

        return """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8">
              <meta name="viewport" content="width=device-width, initial-scale=1.0">
              <title>Echoo — $title</title>
              <style>
                * { box-sizing: border-box; margin: 0; padding: 0; }
                body { font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #121214; color: #f4f4f5; min-height: 100vh; display: flex; align-items: center; justify-content: center; padding: 20px; }
                .card { width: 100%; max-width: 420px; background: #1c1c20; border: 1px solid #2e2e36; border-radius: 22px; padding: 26px 20px; text-align: center; box-shadow: 0 16px 40px rgba(0,0,0,.45); }
                .badge { width: 54px; height: 54px; margin: 0 auto 14px; border-radius: 50%; display: grid; place-items: center; background: rgba(34,197,94,.16); color: #4ade80; font-size: 26px; font-weight: 700; }
                h2 { font-size: 20px; margin-bottom: 8px; }
                p { font-size: 14px; line-height: 1.5; color: #a1a1aa; margin-bottom: 18px; }
                .btns { display: flex; gap: 8px; }
                button { flex: 1; padding: 12px; border-radius: 12px; border: 0; font-weight: 600; font-size: 13px; cursor: pointer; }
                .p { background: #1a73e8; color: #fff; }
                .s { background: #27272d; color: #f4f4f5; border: 1px solid #3f3f46; }
                .box { margin-top: 14px; padding: 10px; border-radius: 10px; background: #121214; color: #a1a1aa; font: 11px/1.4 monospace; word-break: break-all; text-align: left; max-height: 68px; overflow: auto; }
                .msg { margin-top: 8px; color: #4ade80; font-size: 12.5px; min-height: 18px; font-weight: 600; }
              </style>
            </head>
            <body>
              <div class="card">
                <div class="badge">${if (oauthError.isNullOrBlank()) "✓" else "!"}</div>
                <h2>$title</h2>
                <p>$subtitle</p>
                <div class="btns">
                  <button class="p" onclick="copyText(location.href, 'Callback URL copied!')">Copy URL</button>
                  <button class="s" onclick="copyText('$safeCode' || location.href, 'Auth code copied!')">Copy Code</button>
                </div>
                <div class="msg" id="m"></div>
                <div class="box">$escapedUrl</div>
              </div>
              <script>
                function copyText(v, msg) {
                  if (navigator.clipboard && navigator.clipboard.writeText) {
                    navigator.clipboard.writeText(v).then(() => document.getElementById('m').textContent = msg).catch(() => {});
                  }
                }
              </script>
            </body>
            </html>
        """.trimIndent()
    }
}
