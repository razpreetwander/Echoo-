package com.echoo.app.nativefeatures

import android.content.Context
import android.util.Base64
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

data class GitHubRepoRef(val owner: String, val repo: String, val url: String)

object GitHubRepoSyncService {
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val SKIP_SEGMENTS = setOf(".git", "node_modules", ".gradle", "build", "__pycache__", ".venv", "dist")
    private val SKIP_EXT = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "ico", "apk", "aab", "jar", "zip",
        "tar", "gz", "so", "dex", "class", "ttf", "otf", "woff", "woff2", "mp3", "mp4", "pdf"
    )

    private val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private val downloadClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    fun parseRepo(raw: String): GitHubRepoRef? {
        val s = raw.trim()
        if (s.isBlank()) return null
        val urlMatch = Regex("""github\.com[:/]([^/\s]+)/([^/\s#?]+)""", RegexOption.IGNORE_CASE).find(s)
        val slugMatch = if (urlMatch == null) Regex("""^([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)$""").find(s) else null
        val m = urlMatch ?: slugMatch ?: return null
        val owner = m.groupValues[1]
        val repo = m.groupValues[2].removeSuffix(".git")
        if (owner.isBlank() || repo.isBlank()) return null
        return GitHubRepoRef(owner, repo, "https://github.com/$owner/$repo")
    }

    private fun githubReq(url: String, token: String, accept: String = "application/vnd.github+json"): Request.Builder {
        val b = Request.Builder()
            .url(url)
            .header("Accept", accept)
            .header("User-Agent", "Echoo-Android/2.4")
        if (token.isNotBlank()) b.header("Authorization", "Bearer ${token.trim()}")
        return b
    }

    private fun encodePathSegments(relPath: String): String {
        return relPath.trimStart('/')
            .split('/')
            .filter { it.isNotBlank() }
            .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
    }

    private fun isPriorityFile(path: String): Int {
        val lower = path.lowercase()
        return when {
            lower == "readme.md" || lower.endsWith("/readme.md") -> 0
            lower == "package.json" || lower.endsWith("build.gradle.kts") || lower.endsWith("build.gradle") -> 1
            lower.endsWith("mainactivity.kt") || lower.endsWith("index.html") || lower.endsWith("app.py") || lower.endsWith("main.py") -> 2
            lower.contains(".github/workflows/") -> 3
            lower.endsWith(".kt") || lower.endsWith(".ts") || lower.endsWith(".js") || lower.endsWith(".py") -> 4
            lower.endsWith(".md") || lower.endsWith(".json") || lower.endsWith(".yml") || lower.endsWith(".yaml") -> 5
            else -> 6
        }
    }

    fun pullRepoToWorkspace(
        context: Context,
        repoInput: String,
        branchInput: String = "",
        tokenInput: String = "",
        projectId: String = "",
        projectName: String = "",
        maxHydrate: Int = 36
    ): JSONObject {
        val parsed = parseRepo(repoInput)
            ?: return JSONObject().put("ok", false).put("message", "Invalid GitHub repo: $repoInput")
        val cfg = RemoteMcpClient.loadConfig(context)
        val token = tokenInput.trim().ifBlank { cfg.githubToken }

        return runCatching {
            val metaReq = githubReq("https://api.github.com/repos/${parsed.owner}/${parsed.repo}", token).get().build()
            var defaultBranch = branchInput.trim().ifBlank { "main" }
            apiClient.newCall(metaReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@runCatching JSONObject()
                        .put("ok", false)
                        .put("status", resp.code)
                        .put("message", "GitHub HTTP ${resp.code}: ${if (resp.code == 404) "Repo not found or token missing" else raw.take(240)}")
                }
                val meta = JSONObject(raw)
                if (branchInput.isBlank()) {
                    defaultBranch = meta.optString("default_branch", "main").ifBlank { "main" }
                }
            }

            val wsDir = AndroidSystemHelper.resolveWorkspaceDir(
                context = context,
                projectId = projectId.ifBlank { "${parsed.owner}_${parsed.repo}" },
                projectName = projectName.ifBlank { parsed.repo },
                isGitHub = true
            )

            val treeUrl = "https://api.github.com/repos/${parsed.owner}/${parsed.repo}/git/trees/${URLEncoder.encode(defaultBranch, "UTF-8")}?recursive=1"
            val treeReq = githubReq(treeUrl, token).get().build()
            val treeArr = apiClient.newCall(treeReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@runCatching JSONObject()
                        .put("ok", false)
                        .put("status", resp.code)
                        .put("message", "Git tree HTTP ${resp.code}: ${raw.take(240)}")
                }
                JSONObject(raw).optJSONArray("tree") ?: JSONArray()
            }

            data class BlobItem(val path: String, val size: Long, val sha: String)
            val candidates = mutableListOf<BlobItem>()
            for (i in 0 until treeArr.length()) {
                val item = treeArr.optJSONObject(i) ?: continue
                if (item.optString("type") != "blob") continue
                val p = item.optString("path").trimStart('/')
                if (p.isBlank()) continue
                val parts = p.split('/')
                if (parts.any { it in SKIP_SEGMENTS }) continue
                val ext = p.substringAfterLast('.', "").lowercase()
                if (ext in SKIP_EXT) continue
                val size = item.optLong("size", 0L)
                if (size > 350_000L) continue
                candidates.add(BlobItem(p, size, item.optString("sha")))
            }

            val sorted = candidates.sortedWith(compareBy<BlobItem>({ isPriorityFile(it.path) }, { it.path.length })).take(120)
            val filesJson = JSONArray()
            var hydratedCount = 0
            val wsCanon = wsDir.canonicalPath

            sorted.forEachIndexed { idx, blob ->
                var content = ""
                var hydrated = false
                if (idx < maxHydrate && blob.size <= 160_000L) {
                    val encodedPath = encodePathSegments(blob.path)
                    val fileUrl = "https://api.github.com/repos/${parsed.owner}/${parsed.repo}/contents/$encodedPath?ref=${URLEncoder.encode(defaultBranch, "UTF-8")}"
                    val fReq = githubReq(fileUrl, token, "application/vnd.github.raw+json").get().build()
                    runCatching {
                        apiClient.newCall(fReq).execute().use { fResp ->
                            if (fResp.isSuccessful) {
                                content = fResp.body?.string().orEmpty()
                                hydrated = true
                                val dest = File(wsDir, blob.path)
                                if (dest.canonicalPath.startsWith(wsCanon)) {
                                    dest.parentFile?.mkdirs()
                                    dest.writeText(content)
                                    hydratedCount++
                                }
                            }
                        }
                    }
                }
                filesJson.put(
                    JSONObject()
                        .put("name", blob.path)
                        .put("path", File(wsDir, blob.path).absolutePath)
                        .put("sha", blob.sha)
                        .put("size", blob.size)
                        .put("hydrated", hydrated)
                        .put("content", if (hydrated) content else "// Not yet fetched ($idx/${sorted.size}) — use read_file or ask agent to pull.")
                )
            }

            JSONObject()
                .put("ok", true)
                .put("owner", parsed.owner)
                .put("repo", parsed.repo)
                .put("repoUrl", parsed.url)
                .put("branch", defaultBranch)
                .put("workspacePath", wsDir.absolutePath)
                .put("totalCount", sorted.size)
                .put("hydratedCount", hydratedCount)
                .put("files", filesJson)
                .put("message", "Synced ${sorted.size} files ($hydratedCount written to ${wsDir.absolutePath}) from ${parsed.owner}/${parsed.repo}@$defaultBranch")
        }.getOrElse {
            JSONObject().put("ok", false).put("message", it.message ?: "GitHub pull failed")
        }
    }

    fun commitAndPushFiles(
        context: Context,
        repoInput: String,
        branchInput: String = "main",
        tokenInput: String = "",
        commitMessage: String = "Update via Echoo Agent",
        filesArray: JSONArray,
        wsRoot: File? = null
    ): JSONObject {
        val parsed = parseRepo(repoInput)
            ?: return JSONObject().put("ok", false).put("message", "Invalid GitHub repo: $repoInput")
        val cfg = RemoteMcpClient.loadConfig(context)
        val token = tokenInput.trim().ifBlank { cfg.githubToken }
        if (token.isBlank()) {
            return JSONObject().put("ok", false).put("message", "GitHub PAT token is required to commit/push.")
        }
        val branch = branchInput.trim().ifBlank { "main" }
        val pushed = JSONArray()
        val errors = JSONArray()

        for (i in 0 until filesArray.length()) {
            val item = filesArray.optJSONObject(i) ?: continue
            val relPath = item.optString("path").trim().trimStart('/')
            if (relPath.isBlank()) continue
            val textContent = if (item.has("content")) {
                item.optString("content")
            } else if (wsRoot != null && File(wsRoot, relPath).isFile) {
                File(wsRoot, relPath).readText()
            } else {
                errors.put("$relPath: missing content")
                continue
            }

            val encodedPath = encodePathSegments(relPath)
            val apiUrl = "https://api.github.com/repos/${parsed.owner}/${parsed.repo}/contents/$encodedPath"
            runCatching {
                var existingSha = ""
                val getReq = githubReq("$apiUrl?ref=${URLEncoder.encode(branch, "UTF-8")}", token).get().build()
                apiClient.newCall(getReq).execute().use { gResp ->
                    if (gResp.isSuccessful) {
                        existingSha = runCatching { JSONObject(gResp.body?.string().orEmpty()).optString("sha") }.getOrDefault("")
                    }
                }
                val payload = JSONObject()
                    .put("message", commitMessage.ifBlank { "Update $relPath via Echoo" })
                    .put("content", Base64.encodeToString(textContent.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
                    .put("branch", branch)
                if (existingSha.isNotBlank()) payload.put("sha", existingSha)

                val putReq = githubReq(apiUrl, token).put(payload.toString().toRequestBody(JSON_MEDIA)).build()
                apiClient.newCall(putReq).execute().use { pResp ->
                    val raw = pResp.body?.string().orEmpty()
                    if (pResp.isSuccessful) {
                        val sha = runCatching { JSONObject(raw).optJSONObject("commit")?.optString("sha") }.getOrDefault("")
                        pushed.put(JSONObject().put("path", relPath).put("commitSha", sha))
                    } else {
                        errors.put("$relPath: HTTP ${pResp.code} ${raw.take(160)}")
                    }
                }
            }.onFailure { errors.put("$relPath: ${it.message}") }
        }

        val ok = pushed.length() > 0 && errors.length() == 0
        return JSONObject()
            .put("ok", ok)
            .put("repo", "${parsed.owner}/${parsed.repo}")
            .put("branch", branch)
            .put("pushedCount", pushed.length())
            .put("pushed", pushed)
            .put("errors", errors)
            .put("message", if (ok) "Pushed ${pushed.length()} file(s) to ${parsed.owner}/${parsed.repo}@$branch" else "Pushed ${pushed.length()}, errors: $errors")
    }

    fun triggerWorkflowDispatch(
        context: Context,
        repoInput: String,
        workflowInput: String = "build-echoo-apk.yml",
        branchInput: String = "main",
        tokenInput: String = "",
        inputs: JSONObject = JSONObject()
    ): JSONObject {
        val parsed = parseRepo(repoInput)
            ?: return JSONObject().put("ok", false).put("message", "Invalid GitHub repo: $repoInput")
        val cfg = RemoteMcpClient.loadConfig(context)
        val token = tokenInput.trim().ifBlank { cfg.githubToken }
        if (token.isBlank()) {
            return JSONObject().put("ok", false).put("message", "GitHub PAT token is required to dispatch workflows.")
        }
        val workflow = workflowInput.trim().ifBlank { "build-echoo-apk.yml" }
        val branch = branchInput.trim().ifBlank { "main" }

        return runCatching {
            val bodyObj = JSONObject().put("ref", branch)
            if (inputs.length() > 0) bodyObj.put("inputs", inputs)
            val dispatchUrl = "https://api.github.com/repos/${parsed.owner}/${parsed.repo}/actions/workflows/${URLEncoder.encode(workflow, "UTF-8")}/dispatches"
            val req = githubReq(dispatchUrl, token).post(bodyObj.toString().toRequestBody(JSON_MEDIA)).build()
            apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful && resp.code != 204) {
                    val err = resp.body?.string().orEmpty().take(300)
                    return@runCatching JSONObject()
                        .put("ok", false)
                        .put("status", resp.code)
                        .put("message", "Workflow dispatch failed (${resp.code}): $err")
                }
            }

            Thread.sleep(1600L)
            val runsUrl = "https://api.github.com/repos/${parsed.owner}/${parsed.repo}/actions/workflows/${URLEncoder.encode(workflow, "UTF-8")}/runs?per_page=1"
            var runId = 0L
            var htmlUrl = "https://github.com/${parsed.owner}/${parsed.repo}/actions"
            var status = "queued"
            runCatching {
                apiClient.newCall(githubReq(runsUrl, token).get().build()).execute().use { rResp ->
                    if (rResp.isSuccessful) {
                        val first = JSONObject(rResp.body?.string().orEmpty()).optJSONArray("workflow_runs")?.optJSONObject(0)
                        if (first != null) {
                            runId = first.optLong("id", 0L)
                            htmlUrl = first.optString("html_url", htmlUrl)
                            status = first.optString("status", status)
                        }
                    }
                }
            }
            JSONObject()
                .put("ok", true)
                .put("owner", parsed.owner)
                .put("repo", parsed.repo)
                .put("workflow", workflow)
                .put("branch", branch)
                .put("runId", runId)
                .put("status", status)
                .put("htmlUrl", htmlUrl)
                .put("message", "Dispatched $workflow on $branch (Run #$runId)")
        }.getOrElse {
            JSONObject().put("ok", false).put("message", it.message ?: "Workflow dispatch error")
        }
    }

    fun fetchWorkflowStatusAndApk(
        context: Context,
        repoInput: String,
        tokenInput: String = "",
        runIdInput: Long = 0L,
        autoInstall: Boolean = false
    ): JSONObject {
        val parsed = parseRepo(repoInput)
            ?: return JSONObject().put("ok", false).put("message", "Invalid GitHub repo: $repoInput")
        val cfg = RemoteMcpClient.loadConfig(context)
        val token = tokenInput.trim().ifBlank { cfg.githubToken }

        return runCatching {
            val runObj: JSONObject = if (runIdInput > 0L) {
                val r = githubReq("https://api.github.com/repos/${parsed.owner}/${parsed.repo}/actions/runs/$runIdInput", token).get().build()
                apiClient.newCall(r).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@runCatching JSONObject().put("ok", false).put("message", "GitHub run HTTP ${resp.code}")
                    }
                    JSONObject(resp.body?.string().orEmpty())
                }
            } else {
                val r = githubReq("https://api.github.com/repos/${parsed.owner}/${parsed.repo}/actions/runs?per_page=1", token).get().build()
                apiClient.newCall(r).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        return@runCatching JSONObject().put("ok", false).put("message", "GitHub runs HTTP ${resp.code}")
                    }
                    JSONObject(resp.body?.string().orEmpty()).optJSONArray("workflow_runs")?.optJSONObject(0)
                        ?: return@runCatching JSONObject().put("ok", false).put("message", "No workflow runs found")
                }
            }

            val runId = runObj.optLong("id", 0L)
            val status = runObj.optString("status")
            val conclusion = runObj.optString("conclusion")
            val htmlUrl = runObj.optString("html_url")
            val name = runObj.optString("name", "Workflow")

            val out = JSONObject()
                .put("ok", true)
                .put("runId", runId)
                .put("name", name)
                .put("status", status)
                .put("conclusion", conclusion)
                .put("htmlUrl", htmlUrl)
                .put("message", "$name #$runId: $status${if (conclusion.isNotBlank()) " ($conclusion)" else ""}")

            if (status == "completed" && conclusion == "success") {
                val artReq = githubReq("https://api.github.com/repos/${parsed.owner}/${parsed.repo}/actions/runs/$runId/artifacts", token).get().build()
                val artifacts = apiClient.newCall(artReq).execute().use { aResp ->
                    if (aResp.isSuccessful) JSONObject(aResp.body?.string().orEmpty()).optJSONArray("artifacts") ?: JSONArray() else JSONArray()
                }
                var apkArtifact: JSONObject? = null
                for (i in 0 until artifacts.length()) {
                    val a = artifacts.optJSONObject(i) ?: continue
                    if (a.optBoolean("expired", false)) continue
                    if (apkArtifact == null || a.optString("name").contains("apk", ignoreCase = true)) {
                        apkArtifact = a
                    }
                }
                if (apkArtifact != null && token.isNotBlank()) {
                    val dlUrl = apkArtifact.optString("archive_download_url")
                    val zipBytes = downloadWithNoAuthOnExternalRedirect(dlUrl, token)
                    if (zipBytes != null) {
                        val extracted = extractApkFromZip(context, zipBytes, "${parsed.repo}-${runId}.apk")
                        if (extracted != null) {
                            val downloadsPath = AndroidSystemHelper.saveBytesToDownloads(
                                context,
                                extracted.name,
                                "application/vnd.android.package-archive",
                                extracted.readBytes()
                            )
                            out.put("apkPath", extracted.absolutePath)
                                .put("downloadsPath", downloadsPath ?: "")
                                .put("apkSize", extracted.length())
                                .put("message", "APK ready (${extracted.length() / 1024} KB): ${extracted.absolutePath}")
                            if (autoInstall) {
                                val installRes = AndroidSystemHelper.openFileWithSystem(context, extracted.absolutePath)
                                out.put("installTriggered", installRes.optBoolean("ok", false))
                                    .put("installMessage", installRes.optString("message"))
                            }
                        }
                    }
                } else if (apkArtifact != null && token.isBlank()) {
                    out.put("artifactNote", "Add GitHub PAT to download CI artifact directly.")
                }
            }
            out
        }.getOrElse {
            JSONObject().put("ok", false).put("message", it.message ?: "Failed checking workflow run")
        }
    }

    private fun downloadWithNoAuthOnExternalRedirect(startUrl: String, token: String): ByteArray? {
        var currentUrl = startUrl
        repeat(5) {
            val reqBuilder = Request.Builder().url(currentUrl).get().header("User-Agent", "Echoo-Android/2.4")
            if (currentUrl.contains("api.github.com") || currentUrl.contains("github.com")) {
                if (token.isNotBlank()) reqBuilder.header("Authorization", "Bearer $token")
                reqBuilder.header("Accept", "application/vnd.github+json")
            }
            downloadClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code in listOf(301, 302, 303, 307, 308)) {
                    val loc = resp.header("Location") ?: return null
                    currentUrl = loc
                } else if (resp.isSuccessful) {
                    return resp.body?.bytes()
                } else {
                    return null
                }
            }
        }
        return null
    }

    private fun extractApkFromZip(context: Context, zipBytes: ByteArray, fallbackName: String): File? {
        val apkDir = File(AndroidSystemHelper.getDefaultWorkspaceDir(context), "apk").apply { mkdirs() }
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".apk", ignoreCase = true)) {
                    val outName = File(entry.name).name.ifBlank { fallbackName }
                    val outFile = File(apkDir, outName)
                    outFile.outputStream().use { fos -> zis.copyTo(fos) }
                    return outFile
                }
                entry = zis.nextEntry
            }
        }
        return null
    }
}
