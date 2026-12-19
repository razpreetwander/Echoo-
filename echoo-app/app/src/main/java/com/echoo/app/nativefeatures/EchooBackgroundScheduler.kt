package com.echoo.app.nativefeatures

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.echoo.app.api.AntigravityCloudCodeService
import com.echoo.app.api.ContentPartDto
import com.echoo.app.api.PartDto
import com.echoo.app.auth.AntigravityAuthStore
import com.echoo.app.auth.GoogleOAuthManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar
import java.util.UUID
import java.util.concurrent.TimeUnit

object EchooBackgroundScheduler {
    private const val PREFS_NAME = "echoo_scheduled_jobs"
    private const val KEY_JOBS = "jobs_json"
    private const val KEY_MISSED_NOTIF = "missed_notif_permission"
    private val TEXT_MEDIA = "text/plain; charset=utf-8".toMediaType()

    private val ntfyClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()
    }

    private fun jobsFile(context: Context): File {
        val dir = File(AndroidSystemHelper.getDefaultWorkspaceDir(context), ".echoo/checkpoints").apply { mkdirs() }
        return File(dir, "scheduled_jobs.json")
    }

    @Synchronized
    fun loadJobsArray(context: Context): JSONArray {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = sp.getString(KEY_JOBS, "[]") ?: "[]"
        return runCatching { JSONArray(raw) }.getOrElse { JSONArray() }
    }

    @Synchronized
    fun saveJobsArray(context: Context, arr: JSONArray) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_JOBS, arr.toString())
            .apply()
        runCatching { jobsFile(context).writeText(arr.toString(2)) }
    }

    fun listJobsJson(context: Context): String {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return JSONObject()
            .put("jobs", loadJobsArray(context))
            .put("missedNotifPermission", sp.getBoolean(KEY_MISSED_NOTIF, false))
            .toString()
    }

    fun clearMissedNotifFlag(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_MISSED_NOTIF, false).apply()
    }

    fun scheduleJob(context: Context, rawJson: String): JSONObject {
        val input = runCatching { JSONObject(rawJson) }.getOrNull()
            ?: return JSONObject().put("ok", false).put("message", "Invalid schedule JSON")

        val cfg = RemoteMcpClient.loadConfig(context)
        val id = input.optString("id").trim().ifBlank { "job_" + UUID.randomUUID().toString().take(8) }
        val name = input.optString("name").trim().ifBlank { "Scheduled Task" }
        val prompt = input.optString("prompt").trim()
        if (prompt.isBlank()) {
            return JSONObject().put("ok", false).put("message", "Job prompt/command cannot be empty")
        }

        val scheduleType = input.optString("scheduleType", "daily").trim().lowercase()
        val dailyTime = input.optString("dailyTime", "09:00").trim().ifBlank { "09:00" }
        val intervalMinutes = input.optLong("intervalMinutes", 60L).coerceAtLeast(1L)
        val delaySeconds = input.optLong("delaySeconds", 15L).coerceAtLeast(1L)
        val targetMode = input.optString("targetMode", cfg.normalizedMode).trim().lowercase()
        val enabled = input.optBoolean("enabled", true)
        val projectId = input.optString("projectId", "default")
        val projectName = input.optString("projectName", "Default")
        val ntfyTopic = input.optString("ntfyTopic", cfg.ntfyTopic).trim()
        val ntfyUrl = input.optString("ntfyUrl", cfg.ntfyUrl).trim().ifBlank { "https://ntfy.sh" }

        val nextRunAt = when (scheduleType) {
            "once" -> System.currentTimeMillis() + delaySeconds * 1000L
            "interval" -> System.currentTimeMillis() + intervalMinutes * 60_000L
            else -> System.currentTimeMillis() + computeDelayToDailyTimeMs(dailyTime)
        }

        val jobObj = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("prompt", prompt)
            .put("scheduleType", scheduleType)
            .put("dailyTime", dailyTime)
            .put("intervalMinutes", intervalMinutes)
            .put("delaySeconds", delaySeconds)
            .put("targetMode", targetMode)
            .put("projectId", projectId)
            .put("projectName", projectName)
            .put("ntfyUrl", ntfyUrl)
            .put("ntfyTopic", ntfyTopic)
            .put("enabled", enabled)
            .put("nextRunAt", nextRunAt)
            .put("updatedAt", System.currentTimeMillis())

        val arr = loadJobsArray(context)
        val updated = JSONArray()
        var preservedReports = JSONArray()
        var prevStatus = "scheduled"
        var prevRunAt = 0L
        var prevOutput = ""
        for (i in 0 until arr.length()) {
            val cur = arr.optJSONObject(i) ?: continue
            if (cur.optString("id") == id) {
                preservedReports = cur.optJSONArray("reports") ?: JSONArray()
                prevStatus = cur.optString("lastStatus", "scheduled")
                prevRunAt = cur.optLong("lastRunAt", 0L)
                prevOutput = cur.optString("lastOutput", "")
            } else {
                updated.put(cur)
            }
        }
        jobObj.put("reports", preservedReports)
        jobObj.put("lastStatus", if (enabled) prevStatus else "paused")
        jobObj.put("lastRunAt", prevRunAt)
        jobObj.put("lastOutput", prevOutput)

        val finalArr = JSONArray().apply { put(jobObj) }
        for (i in 0 until updated.length()) finalArr.put(updated.optJSONObject(i))
        saveJobsArray(context, finalArr)

        val wm = WorkManager.getInstance(context.applicationContext)
        val workName = "echoo_job_$id"
        if (!enabled) {
            wm.cancelUniqueWork(workName)
            return JSONObject().put("ok", true).put("id", id).put("message", "Paused job '$name'")
        }

        enqueueWorkForJob(context, jobObj)
        return JSONObject()
            .put("ok", true)
            .put("id", id)
            .put("name", name)
            .put("targetMode", targetMode)
            .put("nextRunAt", nextRunAt)
            .put("job", jobObj)
            .put("message", "Scheduled '$name' (${scheduleType}, target: $targetMode) via Android WorkManager")
    }

    internal fun enqueueWorkForJob(context: Context, jobObj: JSONObject) {
        val wm = WorkManager.getInstance(context.applicationContext)
        val id = jobObj.optString("id")
        val workName = "echoo_job_$id"
        val scheduleType = jobObj.optString("scheduleType", "daily")
        val data = Data.Builder().putString("jobId", id).build()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        when (scheduleType) {
            "once" -> {
                val delaySec = jobObj.optLong("delaySeconds", 15L).coerceAtLeast(1L)
                val req = OneTimeWorkRequestBuilder<EchooScheduledWorker>()
                    .setInitialDelay(delaySec, TimeUnit.SECONDS)
                    .setInputData(data)
                    .setConstraints(constraints)
                    .build()
                wm.enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, req)
            }
            "interval" -> {
                val mins = jobObj.optLong("intervalMinutes", 60L).coerceAtLeast(1L)
                if (mins >= 15L) {
                    val req = PeriodicWorkRequestBuilder<EchooScheduledWorker>(mins, TimeUnit.MINUTES)
                        .setInputData(data)
                        .setConstraints(constraints)
                        .build()
                    wm.enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, req)
                } else {
                    val req = OneTimeWorkRequestBuilder<EchooScheduledWorker>()
                        .setInitialDelay(mins, TimeUnit.MINUTES)
                        .setInputData(data)
                        .setConstraints(constraints)
                        .build()
                    wm.enqueueUniqueWork(workName, ExistingWorkPolicy.REPLACE, req)
                }
            }
            else -> {
                val dailyTime = jobObj.optString("dailyTime", "09:00")
                val initialDelay = computeDelayToDailyTimeMs(dailyTime)
                val req = PeriodicWorkRequestBuilder<EchooScheduledWorker>(24, TimeUnit.HOURS)
                    .setInitialDelay(initialDelay, TimeUnit.MILLISECONDS)
                    .setInputData(data)
                    .setConstraints(constraints)
                    .build()
                wm.enqueueUniquePeriodicWork(workName, ExistingPeriodicWorkPolicy.UPDATE, req)
            }
        }
    }

    fun cancelJob(context: Context, jobId: String): JSONObject {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork("echoo_job_$jobId")
        val arr = loadJobsArray(context)
        val next = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("id") == jobId) {
                removed = true
            } else {
                next.put(item)
            }
        }
        saveJobsArray(context, next)
        return JSONObject().put("ok", removed).put("message", if (removed) "Cancelled job $jobId" else "Job not found")
    }

    suspend fun runJobById(context: Context, jobId: String): JSONObject = withContext(Dispatchers.IO) {
        val arr = loadJobsArray(context)
        var job: JSONObject? = null
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (item.optString("id") == jobId) {
                job = item
                break
            }
        }
        if (job == null) {
            return@withContext JSONObject().put("ok", false).put("message", "Scheduled job $jobId not found")
        }

        val cfg = RemoteMcpClient.loadConfig(context)
        val targetMode = job.optString("targetMode", cfg.normalizedMode)
        val prompt = job.optString("prompt")
        val name = job.optString("name", "Echoo Task")
        val projectId = job.optString("projectId", "default")
        val projectName = job.optString("projectName", "Default")

        val execRes: JSONObject = when (targetMode) {
            "remote", "other" -> {
                if (cfg.mcpUrl.isNotBlank()) {
                    if (prompt.startsWith("!") || prompt.startsWith("sh:")) {
                        val cmd = prompt.removePrefix("!").removePrefix("sh:").trim()
                        RemoteMcpClient.executeRemoteTool(
                            cfg.mcpUrl, cfg.mcpToken, "run_shell",
                            JSONObject().put("command", cmd), projectName, cfg.githubRepo
                        )
                    } else {
                        RemoteMcpClient.executeRemotePromptOrJob(cfg.mcpUrl, cfg.mcpToken, prompt, projectName, jobId)
                    }
                } else {
                    JSONObject().put("ok", false).put("message", "Remote Oracle mcpUrl is not configured")
                }
            }
            "github" -> {
                if (cfg.githubRepo.isNotBlank()) {
                    val inputs = JSONObject().put("prompt", prompt.take(450))
                    GitHubRepoSyncService.triggerWorkflowDispatch(
                        context, cfg.githubRepo, cfg.githubWorkflow, cfg.githubBranch, cfg.githubToken, inputs
                    )
                } else {
                    JSONObject().put("ok", false).put("message", "GitHub repository is not configured")
                }
            }
            else -> runLocalAutonomousTask(context, prompt, projectId, projectName)
        }

        val ok = execRes.optBoolean("ok", false)
        val output = execRes.optString("output", execRes.optString("message")).ifBlank {
            if (ok) "Completed successfully" else "Execution failed"
        }

        val reports = job.optJSONArray("reports") ?: JSONArray()
        val updatedReports = JSONArray().apply {
            put(JSONObject().put("ts", System.currentTimeMillis()).put("ok", ok).put("text", output.take(1500)))
        }
        for (i in 0 until minOf(reports.length(), 15)) {
            updatedReports.put(reports.optJSONObject(i))
        }
        job.put("reports", updatedReports)
            .put("lastStatus", if (ok) "completed" else "error")
            .put("lastRunAt", System.currentTimeMillis())
            .put("lastOutput", output.take(1500))

        // Persist updated jobs array
        val nextArr = JSONArray()
        for (i in 0 until arr.length()) {
            val cur = arr.optJSONObject(i) ?: continue
            nextArr.put(if (cur.optString("id") == jobId) job else cur)
        }
        saveJobsArray(context, nextArr)

        // Update checkpoint + sync if Oracle is configured
        EchooCheckpointManager.saveCheckpoint(
            context,
            JSONObject()
                .put("lastScheduledJobId", jobId)
                .put("lastScheduledJobName", name)
                .put("lastScheduledJobOk", ok)
                .put("lastScheduledJobOutput", output.take(600))
                .toString(),
            syncToOracle = cfg.mcpUrl.isNotBlank()
        )

        // Send push notification via Android Notification + ntfy
        val notifShown = AndroidSystemHelper.showNotification(
            context,
            title = if (ok) "Echoo: $name ✓" else "Echoo: $name ⚠",
            body = output.take(220),
            id = (jobId.hashCode() and 0x7fff) + 2000
        )
        if (!notifShown) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit().putBoolean(KEY_MISSED_NOTIF, true).apply()
        }

        val ntfyTopic = job.optString("ntfyTopic").ifBlank { cfg.ntfyTopic }
        val ntfyUrl = job.optString("ntfyUrl").ifBlank { cfg.ntfyUrl }
        if (ntfyTopic.isNotBlank()) {
            sendNtfyNotification(
                ntfyUrl = ntfyUrl,
                topic = ntfyTopic,
                title = "Echoo: $name (${if (ok) "Done" else "Alert"})",
                body = output.take(500)
            )
        }

        JSONObject()
            .put("ok", ok)
            .put("jobId", jobId)
            .put("notifShown", notifShown)
            .put("output", output)
            .put("message", output.take(300))
    }

    private suspend fun runLocalAutonomousTask(
        context: Context,
        prompt: String,
        projectId: String,
        projectName: String
    ): JSONObject {
        val trimmed = prompt.trim()
        if (trimmed.startsWith("!") || trimmed.startsWith("sh:")) {
            val cmd = trimmed.removePrefix("!").removePrefix("sh:").trim()
            val wsDir = AndroidSystemHelper.resolveWorkspaceDir(context, projectId, projectName, false)
            val shell = LocalShellRunner(context)
            shell.setSessionWorkingDir("sched_$projectId", wsDir)
            val res = shell.exec("sched_$projectId", cmd, 60L)
            val stdout = res.optString("stdout")
            val stderr = res.optString("stderr")
            val exitCode = res.optInt("exit_code", -1)
            val txt = buildString {
                if (stdout.isNotBlank()) append(stdout)
                if (stderr.isNotBlank()) {
                    if (isNotEmpty()) append('\n')
                    append(stderr)
                }
            }.ifBlank { "Exit code: $exitCode" }
            return JSONObject().put("ok", exitCode == 0).put("output", txt)
        }

        val authStore = AntigravityAuthStore(context)
        if (!authStore.isLoggedIn) {
            return JSONObject().put("ok", false).put("message", "Sign in to Antigravity for background AI tasks (or prefix prompt with ! for shell commands).")
        }
        val oauth = GoogleOAuthManager()
        val cloud = AntigravityCloudCodeService()
        var token = authStore.accessToken
        if (token.isBlank() || (authStore.expiresAtMs > 0L && System.currentTimeMillis() >= authStore.expiresAtMs - 60_000L)) {
            if (authStore.refreshToken.isNotBlank()) {
                val res = oauth.refreshToken(authStore.refreshToken)
                if (res.isSuccess) {
                    val tok = res.getOrThrow()
                    authStore.saveTokens(tok.access_token, tok.refresh_token ?: authStore.refreshToken, tok.expires_in ?: 3600L)
                    token = tok.access_token
                }
            }
        }
        if (token.isBlank()) {
            return JSONObject().put("ok", false).put("message", "Could not refresh Antigravity OAuth token.")
        }

        val modelId = authStore.selectedModelId.ifBlank { "gemini-2.5-flash" }
        val textOut = StringBuilder()
        var errMsg = ""
        cloud.streamGenerateTurn(
            token = token,
            projectId = authStore.projectId,
            endpointUrl = authStore.endpointUrl,
            modelId = modelId,
            sessionId = "sched_${System.currentTimeMillis()}",
            contents = listOf(ContentPartDto(role = "user", parts = listOf(PartDto(text = trimmed)))),
            deepThinking = false,
            customSystemPrompt = "You are Echoo running a scheduled background automation. Be concise and report clear factual output.",
            toolDeclarations = null,
            onThoughtChunk = {},
            onTextChunk = { textOut.append(it) },
            onCompleted = { res ->
                if (textOut.isEmpty() && res.assistantText.isNotBlank()) textOut.append(res.assistantText)
            },
            refreshTokenOn401 = {
                if (authStore.refreshToken.isBlank()) null
                else kotlinx.coroutines.runBlocking { oauth.refreshToken(authStore.refreshToken) }.getOrNull()?.let { tok ->
                    authStore.saveTokens(tok.access_token, tok.refresh_token ?: authStore.refreshToken, tok.expires_in ?: 3600L)
                    tok.access_token
                }
            },
            onError = { _, msg, _, _ -> errMsg = msg }
        )

        val finalTxt = textOut.toString().trim()
        return if (errMsg.isNotBlank() && finalTxt.isBlank()) {
            JSONObject().put("ok", false).put("message", errMsg)
        } else {
            JSONObject().put("ok", true).put("output", finalTxt.ifBlank { "Background AI task completed." })
        }
    }

    fun sendNtfyNotification(
        ntfyUrl: String = "https://ntfy.sh",
        topic: String,
        title: String,
        body: String
    ): JSONObject {
        val cleanTopic = topic.trim().trimStart('/')
        if (cleanTopic.isBlank()) {
            return JSONObject().put("ok", false).put("message", "ntfy topic is empty")
        }
        val base = ntfyUrl.trim().trimEnd('/').ifBlank { "https://ntfy.sh" }
        val targetUrl = if (cleanTopic.startsWith("http://") || cleanTopic.startsWith("https://")) {
            cleanTopic
        } else {
            "$base/$cleanTopic"
        }
        return runCatching {
            val req = Request.Builder()
                .url(targetUrl)
                .header("Title", title.take(120))
                .header("Tags", "robot")
                .post(body.toRequestBody(TEXT_MEDIA))
                .build()
            ntfyClient.newCall(req).execute().use { resp ->
                JSONObject()
                    .put("ok", resp.isSuccessful)
                    .put("status", resp.code)
                    .put("url", targetUrl)
                    .put("message", if (resp.isSuccessful) "Sent ntfy alert to $cleanTopic" else "ntfy HTTP ${resp.code}")
            }
        }.getOrElse {
            JSONObject().put("ok", false).put("message", it.message ?: "ntfy push failed")
        }
    }

    private fun computeDelayToDailyTimeMs(hhmm: String): Long {
        val parts = hhmm.split(':')
        val hh = parts.getOrNull(0)?.toIntOrNull()?.coerceIn(0, 23) ?: 9
        val mm = parts.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 59) ?: 0
        val now = Calendar.getInstance()
        val next = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hh)
            set(Calendar.MINUTE, mm)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (next.timeInMillis <= now.timeInMillis + 15_000L) {
            next.add(Calendar.DAY_OF_YEAR, 1)
        }
        return (next.timeInMillis - now.timeInMillis).coerceAtLeast(15_000L)
    }
}

class EchooScheduledWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val jobId = inputData.getString("jobId").orEmpty()
        if (jobId.isBlank()) return Result.failure()

        val res = EchooBackgroundScheduler.runJobById(applicationContext, jobId)

        // If sub-15-minute recurring interval is enabled, chain next one-shot request
        val arr = EchooBackgroundScheduler.loadJobsArray(applicationContext)
        for (i in 0 until arr.length()) {
            val job = arr.optJSONObject(i) ?: continue
            if (job.optString("id") == jobId &&
                job.optBoolean("enabled", false) &&
                job.optString("scheduleType") == "interval" &&
                job.optLong("intervalMinutes", 60L) < 15L
            ) {
                EchooBackgroundScheduler.enqueueWorkForJob(applicationContext, job)
                break
            }
        }

        return if (res.optBoolean("ok", false)) Result.success() else Result.retry()
    }
}
