package com.echoo.app.nativefeatures

import android.content.Context
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

data class ComputeConfig(
    val mode: String = "local",
    val mcpUrl: String = "",
    val mcpToken: String = "",
    val otherLabel: String = "Oracle Cloud",
    val githubRepo: String = "",
    val githubBranch: String = "main",
    val githubWorkflow: String = "build-echoo-apk.yml",
    val githubToken: String = "",
    val ntfyUrl: String = "https://ntfy.sh",
    val ntfyTopic: String = ""
) {
    val isRemote: Boolean
        get() = mode.equals("remote", ignoreCase = true) || mode.equals("other", ignoreCase = true)

    val isGitHub: Boolean
        get() = mode.equals("github", ignoreCase = true)

    val normalizedMode: String
        get() = when {
            isRemote -> "remote"
            isGitHub -> "github"
            else -> "local"
        }
}

object RemoteMcpClient {
    private const val PREFS_NAME = "echoo_compute_prefs"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val rpcCounter = AtomicInteger(1)

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    fun saveConfig(context: Context, jsonStr: String): ComputeConfig {
        val obj = runCatching { JSONObject(jsonStr) }.getOrNull() ?: JSONObject()
        val existing = loadConfig(context)
        val merged = ComputeConfig(
            mode = obj.optString("mode", existing.mode).ifBlank { "local" },
            mcpUrl = obj.optString("mcpUrl", obj.optString("otherEndpoint", existing.mcpUrl)).trim(),
            mcpToken = if (obj.has("mcpToken")) obj.optString("mcpToken").trim() else existing.mcpToken,
            otherLabel = obj.optString("otherLabel", existing.otherLabel).ifBlank { "Oracle Cloud" },
            githubRepo = obj.optString("githubRepo", existing.githubRepo).trim(),
            githubBranch = obj.optString("githubBranch", existing.githubBranch).ifBlank { "main" },
            githubWorkflow = obj.optString("githubWorkflow", existing.githubWorkflow).ifBlank { "build-echoo-apk.yml" },
            githubToken = if (obj.has("githubToken")) obj.optString("githubToken").trim() else existing.githubToken,
            ntfyUrl = obj.optString("ntfyUrl", existing.ntfyUrl).ifBlank { "https://ntfy.sh" },
            ntfyTopic = if (obj.has("ntfyTopic")) obj.optString("ntfyTopic").trim() else existing.ntfyTopic
        )
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            putString("mode", merged.mode)
            putString("mcpUrl", merged.mcpUrl)
            putString("mcpToken", merged.mcpToken)
            putString("otherLabel", merged.otherLabel)
            putString("githubRepo", merged.githubRepo)
            putString("githubBranch", merged.githubBranch)
            putString("githubWorkflow", merged.githubWorkflow)
            putString("githubToken", merged.githubToken)
            putString("ntfyUrl", merged.ntfyUrl)
            putString("ntfyTopic", merged.ntfyTopic)
            apply()
        }
        return merged
    }

    fun loadConfig(context: Context): ComputeConfig {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return ComputeConfig(
            mode = sp.getString("mode", "local") ?: "local",
            mcpUrl = sp.getString("mcpUrl", "") ?: "",
            mcpToken = sp.getString("mcpToken", "") ?: "",
            otherLabel = sp.getString("otherLabel", "Oracle Cloud") ?: "Oracle Cloud",
            githubRepo = sp.getString("githubRepo", "") ?: "",
            githubBranch = sp.getString("githubBranch", "main") ?: "main",
            githubWorkflow = sp.getString("githubWorkflow", "build-echoo-apk.yml") ?: "build-echoo-apk.yml",
            githubToken = sp.getString("githubToken", "") ?: "",
            ntfyUrl = sp.getString("ntfyUrl", "https://ntfy.sh") ?: "https://ntfy.sh",
            ntfyTopic = sp.getString("ntfyTopic", "") ?: ""
        )
    }

    fun toJson(cfg: ComputeConfig): JSONObject = JSONObject()
        .put("mode", cfg.normalizedMode)
        .put("mcpUrl", cfg.mcpUrl)
        .put("hasMcpToken", cfg.mcpToken.isNotBlank())
        .put("otherLabel", cfg.otherLabel)
        .put("githubRepo", cfg.githubRepo)
        .put("githubBranch", cfg.githubBranch)
        .put("githubWorkflow", cfg.githubWorkflow)
        .put("hasGithubToken", cfg.githubToken.isNotBlank())
        .put("ntfyUrl", cfg.ntfyUrl)
        .put("ntfyTopic", cfg.ntfyTopic)

    private fun baseEndpoint(rawUrl: String): String {
        val trimmed = rawUrl.trim().trimEnd('/')
        if (trimmed.isBlank()) return ""
        return trimmed
            .removeSuffix("/mcp")
            .removeSuffix("/rpc")
            .removeSuffix("/api/exec")
            .removeSuffix("/api/tool")
    }

    private fun isJsonRpcPrimary(rawUrl: String): Boolean {
        val low = rawUrl.trim().lowercase()
        return low.endsWith("/mcp") || low.endsWith("/rpc")
    }

    private fun Request.Builder.withBearer(token: String, projectName: String = ""): Request.Builder {
        if (token.isNotBlank()) header("Authorization", "Bearer $token")
        if (projectName.isNotBlank()) header("X-Echoo-Project", projectName)
        header("Accept", "application/json, text/event-stream")
        return this
    }

    fun testConnection(mcpUrl: String, mcpToken: String): JSONObject {
        val url = mcpUrl.trim()
        if (url.isBlank()) {
            return JSONObject().put("ok", false).put("message", "Enter Oracle / MCP Server URL first")
        }
        val started = System.currentTimeMillis()
        val base = baseEndpoint(url)
        val healthCandidates = listOf("$base/health", "$base/api/health", base)
        var lastError = ""
        for (probeUrl in healthCandidates.distinct()) {
            runCatching {
                val req = Request.Builder().url(probeUrl).get().withBearer(mcpToken).build()
                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string().orEmpty()
                    val latency = System.currentTimeMillis() - started
                    if (resp.isSuccessful) {
                        val parsed = runCatching { JSONObject(body) }.getOrNull()
                        val tools = parsed?.optJSONArray("tools")?.length() ?: 0
                        return JSONObject()
                            .put("ok", true)
                            .put("status", resp.code)
                            .put("latencyMs", latency)
                            .put("url", probeUrl)
                            .put("toolsCount", tools)
                            .put("message", "Connected to Oracle/MCP (${resp.code}) in ${latency}ms")
                            .put("body", body.take(800))
                    } else if (resp.code == 401 || resp.code == 403) {
                        return JSONObject()
                            .put("ok", false)
                            .put("status", resp.code)
                            .put("message", "Auth rejected (${resp.code}). Check Bearer mcpToken.")
                    } else {
                        lastError = "HTTP ${resp.code} at $probeUrl"
                    }
                }
            }.onFailure { lastError = it.message ?: "Connection error" }
        }

        // Try MCP JSON-RPC tools/list
        val rpcUrl = if (isJsonRpcPrimary(url)) url else "$base/mcp"
        val rpc = callMcpJsonRpc(rpcUrl, mcpToken, "tools/list", JSONObject())
        val latency = System.currentTimeMillis() - started
        if (rpc.optBoolean("ok", false)) {
            val resObj = rpc.optJSONObject("result")
            val tools = resObj?.optJSONArray("tools")?.length() ?: 0
            return JSONObject()
                .put("ok", true)
                .put("status", 200)
                .put("latencyMs", latency)
                .put("url", rpcUrl)
                .put("toolsCount", tools)
                .put("message", "Connected via MCP JSON-RPC ($tools tools) in ${latency}ms")
        }
        return JSONObject()
            .put("ok", false)
            .put("latencyMs", latency)
            .put("message", lastError.ifBlank { rpc.optString("message", "Could not reach $url") })
    }

    fun executeRemoteTool(
        mcpUrl: String,
        mcpToken: String,
        toolName: String,
        args: JSONObject,
        projectName: String = "",
        repoUrl: String = ""
    ): JSONObject {
        val cleanUrl = mcpUrl.trim()
        if (cleanUrl.isBlank()) {
            return JSONObject().put("ok", false).put("message", "Remote mcpUrl is not configured")
        }
        val base = baseEndpoint(cleanUrl)

        if (!isJsonRpcPrimary(cleanUrl)) {
            // Try REST bridge endpoints on Oracle server first
            val restCandidates = buildList {
                if (toolName == "run_shell") {
                    add("$base/api/exec" to JSONObject()
                        .put("command", args.optString("command"))
                        .put("project", projectName)
                        .put("repoUrl", repoUrl))
                }
                add("$base/api/tool" to JSONObject()
                    .put("tool", toolName)
                    .put("name", toolName)
                    .put("arguments", args)
                    .put("args", args)
                    .put("project", projectName)
                    .put("repoUrl", repoUrl))
            }

            var lastFailure: JSONObject? = null
            for ((endpoint, payload) in restCandidates) {
                val res = postJson(endpoint, mcpToken, payload, projectName)
                if (res.optBoolean("ok", false) || res.optInt("status", 0) !in listOf(404, 405)) {
                    return res
                }
                lastFailure = res
            }

            // Fallback to /mcp JSON-RPC
            val rpcRes = callMcpTool(if (cleanUrl.endsWith("/mcp")) cleanUrl else "$base/mcp", mcpToken, toolName, args, projectName)
            if (rpcRes.optBoolean("ok", false) || rpcRes.optInt("status", 0) !in listOf(404, 405)) {
                return rpcRes
            }
            return lastFailure ?: rpcRes
        }

        // Endpoint explicitly uses MCP JSON-RPC (/mcp or /rpc)
        val rpcRes = callMcpTool(cleanUrl, mcpToken, toolName, args, projectName)
        if (rpcRes.optBoolean("ok", false) || rpcRes.optInt("status", 0) !in listOf(404, 405)) {
            return rpcRes
        }
        return postJson("$base/api/tool", mcpToken, JSONObject().put("tool", toolName).put("arguments", args).put("project", projectName), projectName)
    }

    fun executeRemotePromptOrJob(
        mcpUrl: String,
        mcpToken: String,
        prompt: String,
        projectName: String,
        jobId: String = ""
    ): JSONObject {
        val base = baseEndpoint(mcpUrl)
        if (base.isBlank()) return JSONObject().put("ok", false).put("message", "mcpUrl not configured")
        val payload = JSONObject()
            .put("prompt", prompt)
            .put("project", projectName)
            .put("jobId", jobId)

        val candidates = listOf("$base/api/agent/run", "$base/api/jobs/run", "$base/api/jobs")
        for (url in candidates) {
            val res = postJson(url, mcpToken, payload, projectName)
            if (res.optBoolean("ok", false) || res.optInt("status", 0) !in listOf(404, 405)) {
                return res
            }
        }
        return callMcpTool(if (isJsonRpcPrimary(mcpUrl)) mcpUrl else "$base/mcp", mcpToken, "run_task", payload, projectName)
    }

    fun syncStateToOracle(
        mcpUrl: String,
        mcpToken: String,
        snapshot: JSONObject
    ): JSONObject {
        val base = baseEndpoint(mcpUrl)
        if (base.isBlank()) return JSONObject().put("ok", false).put("message", "mcpUrl not configured")
        val res = postJson("$base/api/sync", mcpToken, snapshot, snapshot.optString("projectName"))
        if (res.optBoolean("ok", false) || res.optInt("status", 0) !in listOf(404, 405)) {
            return res
        }
        return callMcpTool(if (isJsonRpcPrimary(mcpUrl)) mcpUrl else "$base/mcp", mcpToken, "echoo_sync_state", snapshot, "")
    }

    fun fetchStateFromOracle(mcpUrl: String, mcpToken: String): JSONObject {
        val base = baseEndpoint(mcpUrl)
        if (base.isBlank()) return JSONObject().put("ok", false).put("message", "mcpUrl not configured")
        return runCatching {
            val req = Request.Builder().url("$base/api/sync").get().withBearer(mcpToken).build()
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@runCatching JSONObject().put("ok", false).put("status", resp.code).put("message", "HTTP ${resp.code}: ${text.take(240)}")
                }
                val parsed = runCatching { JSONObject(text) }.getOrNull() ?: JSONObject()
                if (!parsed.has("ok")) parsed.put("ok", true)
                parsed
            }
        }.getOrElse { JSONObject().put("ok", false).put("message", it.message ?: "Sync fetch failed") }
    }

    private fun postJson(
        url: String,
        token: String,
        payload: JSONObject,
        projectName: String
    ): JSONObject {
        return runCatching {
            val body = payload.toString().toRequestBody(JSON_MEDIA)
            val req = Request.Builder().url(url).post(body).withBearer(token, projectName).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@runCatching JSONObject()
                        .put("ok", false)
                        .put("status", resp.code)
                        .put("message", "Remote HTTP ${resp.code}: ${raw.take(400)}")
                }
                val parsed = runCatching { JSONObject(raw) }.getOrNull()
                if (parsed != null) {
                    val outText = listOf(
                        parsed.optString("output"),
                        parsed.optString("stdout"),
                        parsed.optString("result"),
                        parsed.optString("text"),
                        parsed.optString("message")
                    ).firstOrNull { it.isNotBlank() }.orEmpty()
                    val stderr = parsed.optString("stderr")
                    val combined = if (stderr.isNotBlank() && !outText.contains(stderr)) {
                        listOf(outText, "[stderr]\n$stderr").filter { it.isNotBlank() }.joinToString("\n")
                    } else {
                        outText.ifBlank { raw }
                    }
                    val ok = if (parsed.has("ok")) parsed.optBoolean("ok", true) else (parsed.optInt("exitCode", 0) == 0)
                    JSONObject()
                        .put("ok", ok)
                        .put("status", resp.code)
                        .put("output", combined)
                        .put("message", combined)
                        .put("data", parsed)
                } else {
                    JSONObject().put("ok", true).put("status", resp.code).put("output", raw).put("message", raw)
                }
            }
        }.getOrElse {
            JSONObject().put("ok", false).put("status", 0).put("message", it.message ?: "Network error reaching $url")
        }
    }

    private fun callMcpTool(
        rpcUrl: String,
        token: String,
        toolName: String,
        args: JSONObject,
        projectName: String
    ): JSONObject {
        val params = JSONObject()
            .put("name", toolName)
            .put("arguments", args)
        val rpc = callMcpJsonRpc(rpcUrl, token, "tools/call", params, projectName)
        if (!rpc.optBoolean("ok", false)) return rpc
        val result = rpc.optJSONObject("result")
        val contentArr = result?.optJSONArray("content") ?: JSONArray()
        val textParts = buildList {
            for (i in 0 until contentArr.length()) {
                val item = contentArr.optJSONObject(i) ?: continue
                val txt = item.optString("text")
                if (txt.isNotBlank()) add(txt)
            }
        }
        val output = if (textParts.isNotEmpty()) textParts.joinToString("\n") else (result?.toString(2) ?: "OK")
        val isErr = result?.optBoolean("isError", false) == true
        return JSONObject()
            .put("ok", !isErr)
            .put("status", 200)
            .put("output", output)
            .put("message", output)
    }

    private fun callMcpJsonRpc(
        rpcUrl: String,
        token: String,
        method: String,
        params: JSONObject,
        projectName: String = ""
    ): JSONObject {
        val rpcPayload = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", rpcCounter.getAndIncrement())
            .put("method", method)
            .put("params", params)
        return runCatching {
            val req = Request.Builder()
                .url(rpcUrl)
                .post(rpcPayload.toString().toRequestBody(JSON_MEDIA))
                .withBearer(token, projectName)
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@runCatching JSONObject()
                        .put("ok", false)
                        .put("status", resp.code)
                        .put("message", "MCP HTTP ${resp.code}: ${raw.take(300)}")
                }
                val jsonText = if (raw.contains("data:")) {
                    raw.lineSequence()
                        .map { it.trim() }
                        .filter { it.startsWith("data:") }
                        .map { it.removePrefix("data:").trim() }
                        .lastOrNull { it.startsWith("{") } ?: raw
                } else {
                    raw
                }
                val parsed = runCatching { JSONObject(jsonText) }.getOrNull()
                    ?: return@runCatching JSONObject().put("ok", true).put("status", resp.code).put("result", JSONObject().put("raw", raw))
                val err = parsed.optJSONObject("error")
                if (err != null) {
                    JSONObject().put("ok", false).put("status", resp.code).put("message", err.optString("message", err.toString()))
                } else {
                    JSONObject().put("ok", true).put("status", resp.code).put("result", parsed.opt("result") ?: parsed)
                }
            }
        }.getOrElse {
            JSONObject().put("ok", false).put("status", 0).put("message", it.message ?: "MCP call failed")
        }
    }
}
