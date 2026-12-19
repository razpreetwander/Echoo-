package com.echoo.app.nativefeatures

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

data class AgentToolResult(
    val ok: Boolean,
    val toolType: String,
    val verb: String,
    val target: String,
    val output: String,
    val durationMs: Long,
    val exitCode: Int? = null,
    val fileOp: JSONObject? = null,
    val uiAction: JSONObject? = null
)

/**
 * Full-capability Android workspace tool executor for Echoo's Antigravity agent loop.
 * Uses `/sdcard/Echoo` when All-Files Storage access is granted (falling back to app-private storage),
 * records automatic file checkpoints before edits, and triggers inline UI cards for files, previews,
 * permissions, and settings updates.
 */
class AgentToolExecutor(
    context: Context,
    private val shellRunner: LocalShellRunner,
    private val inAppBrowser: EchooInAppBrowser? = null
) {
    private val appContext = context.applicationContext
    private val checkpointsDir = File(appContext.filesDir, "checkpoints").apply { mkdirs() }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getWorkspaceRoot(projectId: String? = null, projectName: String? = null, isGitHub: Boolean = false): File =
        AndroidSystemHelper.resolveWorkspaceDir(appContext, projectId, projectName, isGitHub)

    fun hydrateProjectFiles(
        projectFiles: JSONArray?,
        projectId: String? = null,
        projectName: String? = null,
        isGitHub: Boolean = false
    ) {
        if (projectFiles == null || projectFiles.length() == 0) return
        val wsRoot = getWorkspaceRoot(projectId, projectName, isGitHub)
        val rootCanon = wsRoot.canonicalFile
        for (i in 0 until projectFiles.length()) {
            val item = projectFiles.optJSONObject(i) ?: continue
            val rawName = item.optString("name").trim().replace('\\', '/')
            if (rawName.isBlank()) continue
            val content = item.optString("content", "")
            if (content.startsWith("data:") && content.length > 4096) continue
            val cleanRel = rawName.trimStart('/')
            val target = File(wsRoot, cleanRel).canonicalFile
            if (!isInsideDir(target, rootCanon)) continue
            runCatching {
                target.parentFile?.mkdirs()
                target.writeText(content, Charsets.UTF_8)
            }
        }
    }

    fun getCheckpointsJson(): String {
        val list = checkpointsDir.listFiles { f -> f.isFile && f.name.endsWith(".meta.json") }
            ?.sortedByDescending { it.lastModified() }
            ?.take(60)
            ?: emptyList()
        val arr = JSONArray()
        for (metaFile in list) {
            runCatching {
                val meta = JSONObject(metaFile.readText(Charsets.UTF_8))
                arr.put(meta)
            }
        }
        return arr.toString()
    }

    fun restoreCheckpoint(checkpointId: String): JSONObject {
        val safeId = checkpointId.replace(Regex("[^a-zA-Z0-9._-]"), "")
        if (safeId.isBlank()) return JSONObject().put("ok", false).put("message", "Invalid checkpoint ID")
        val metaFile = File(checkpointsDir, "$safeId.meta.json")
        val dataFile = File(checkpointsDir, "$safeId.bak")
        if (!metaFile.exists() || !dataFile.exists()) {
            return JSONObject().put("ok", false).put("message", "Checkpoint not found")
        }
        return runCatching {
            val meta = JSONObject(metaFile.readText(Charsets.UTF_8))
            val absPath = meta.getString("absPath")
            val target = File(absPath)
            target.parentFile?.mkdirs()
            target.writeText(dataFile.readText(Charsets.UTF_8), Charsets.UTF_8)
            JSONObject()
                .put("ok", true)
                .put("path", absPath)
                .put("name", target.name)
                .put("message", "Restored ${target.name}")
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("message", e.message ?: "Restore failed")
        }
    }

    private fun saveCheckpoint(target: File, relLabel: String) {
        if (!target.exists() || !target.isFile || target.length() > 512_000L) return
        runCatching {
            val id = "${System.currentTimeMillis()}_${target.name.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(32)}"
            File(checkpointsDir, "$id.bak").writeText(target.readText(Charsets.UTF_8), Charsets.UTF_8)
            val meta = JSONObject()
                .put("id", id)
                .put("ts", System.currentTimeMillis())
                .put("name", target.name)
                .put("relPath", relLabel)
                .put("absPath", target.absolutePath)
                .put("size", target.length())
            File(checkpointsDir, "$id.meta.json").writeText(meta.toString(), Charsets.UTF_8)
            // Keep at most 80 checkpoints
            val old = checkpointsDir.listFiles { f -> f.name.endsWith(".meta.json") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(80)
                ?: emptyList()
            for (m in old) {
                val base = m.name.removeSuffix(".meta.json")
                m.delete()
                File(checkpointsDir, "$base.bak").delete()
            }
        }
    }

    fun functionDeclarations(): JsonArray = buildJsonArray {
        add(toolDecl(
            name = "list_files",
            description = "List files and folders inside the active Echoo workspace (/sdcard/Echoo when granted) or readable /sdcard/ folder.",
            properties = buildJsonObject {
                put("path", prop("string", "Relative path inside workspace or absolute /sdcard/... path (default: '.')"))
            }
        ))
        add(toolDecl(
            name = "read_file",
            description = "Read UTF-8 text lines from a file in the workspace or accessible storage.",
            properties = buildJsonObject {
                put("path", prop("string", "Relative workspace path or absolute file path"))
                put("start_line", prop("integer", "Optional 1-indexed start line"))
                put("end_line", prop("integer", "Optional 1-indexed end line (max 300 lines per call)"))
            },
            required = listOf("path")
        ))
        add(toolDecl(
            name = "write_file",
            description = "Create or overwrite a text file in the active workspace (auto-saves a checkpoint & syncs project files).",
            properties = buildJsonObject {
                put("path", prop("string", "Relative path inside workspace or absolute path under /sdcard/Echoo"))
                put("content", prop("string", "Complete file content to write"))
            },
            required = listOf("path", "content")
        ))
        add(toolDecl(
            name = "edit_file",
            description = "Replace an exact text snippet inside an existing workspace file (auto-saves checkpoint).",
            properties = buildJsonObject {
                put("path", prop("string", "Relative or absolute accessible file path"))
                put("old_text", prop("string", "Exact existing text to replace"))
                put("new_text", prop("string", "Replacement text"))
            },
            required = listOf("path", "old_text", "new_text")
        ))
        add(toolDecl(
            name = "search_files",
            description = "Search filenames and text content inside the active Echoo workspace.",
            properties = buildJsonObject {
                put("query", prop("string", "Case-insensitive search text"))
                put("path", prop("string", "Optional relative subdirectory (default: '.')"))
            },
            required = listOf("query")
        ))
        add(toolDecl(
            name = "run_shell",
            description = "Execute a sandboxed Android shell command inside the workspace (/sdcard/Echoo when granted).",
            properties = buildJsonObject {
                put("command", prop("string", "Shell command to run via /system/bin/sh"))
            },
            required = listOf("command")
        ))
        add(toolDecl(
            name = "fetch_url",
            description = "Fetch text/JSON/HTML from an HTTP/HTTPS or localhost URL.",
            properties = buildJsonObject {
                put("url", prop("string", "HTTP or HTTPS URL to fetch"))
            },
            required = listOf("url")
        ))
        add(toolDecl(
            name = "get_environment_status",
            description = "Inspect live Echoo permissions (storage /sdcard/Echoo, install_apk, mic, notifications, accessibility), available CLI binaries, storage stats, and active workspace path.",
            properties = buildJsonObject {}
        ))
        add(toolDecl(
            name = "request_permission",
            description = "Show an interactive permission checklist card inside the chat so the user can 1-tap grant Storage (/sdcard/Echoo), APK Install, Microphone, Notifications, or Accessibility.",
            properties = buildJsonObject {
                put("kind", prop("string", "One of: storage, install_apk, mic, notifications, accessibility, all"))
                put("reason", prop("string", "Short user-friendly explanation of why this permission is needed"))
            },
            required = listOf("kind")
        ))
        add(toolDecl(
            name = "present_file",
            description = "Attach an interactive output card in chat for a file or APK so the user can tap it to Install APK, Live Preview HTML, Edit Code, Share, or Save to Downloads.",
            properties = buildJsonObject {
                put("path", prop("string", "Relative workspace path or absolute file path"))
                put("label", prop("string", "Optional short label shown on the card"))
            },
            required = listOf("path")
        ))
        add(toolDecl(
            name = "open_preview",
            description = "Open an HTML file from the workspace or a localhost/web URL inside Echoo's in-app fullscreen Live Preview browser.",
            properties = buildJsonObject {
                put("target", prop("string", "Workspace HTML relative/absolute path or http://127.0.0.1:<port>/https:// URL"))
                put("title", prop("string", "Optional preview title"))
            },
            required = listOf("target")
        ))
        add(toolDecl(
            name = "update_echoo_setting",
            description = "Update an Echoo app setting requested by the user (theme, voice_id, deep_think, tts_enabled, notif, approval_mode).",
            properties = buildJsonObject {
                put("key", prop("string", "Setting key: theme | deep_think | tts_enabled | notif | approval_mode | voice_id"))
                put("value", prop("string", "New value (e.g. dark/light/system, true/false, auto/ask_shell/read_only)"))
            },
            required = listOf("key", "value")
        ))
        add(toolDecl(
            name = "remember_memory",
            description = "Save an important user preference or project fact into persistent Agent Memory (.echoo/MEMORY.md + UI Memory).",
            properties = buildJsonObject {
                put("fact", prop("string", "Short clear fact or preference to remember across chats"))
            },
            required = listOf("fact")
        ))
        add(toolDecl(
            name = "manage_notes",
            description = "Create, read, list, or delete Markdown notes in the workspace (.echoo/notes/).",
            properties = buildJsonObject {
                put("action", prop("string", "One of: list, read, write, delete"))
                put("title", prop("string", "Note title / filename"))
                put("content", prop("string", "Markdown note content (for write)"))
            },
            required = listOf("action")
        ))
        add(toolDecl(
            name = "manage_server",
            description = "Start, stop, or list background dev servers in Echoo Shell (e.g. python3 -m http.server 8080).",
            properties = buildJsonObject {
                put("action", prop("string", "One of: start, stop, list"))
                put("name", prop("string", "Short server label (for start)"))
                put("command", prop("string", "Shell command to run in background (for start)"))
                put("id", prop("string", "Server ID (for stop)"))
            },
            required = listOf("action")
        ))
        add(toolDecl(
            name = "browser_action",
            description = "Control Echoo's built-in Android WebView browser: open any URL/local HTML/search, read active page text & links, or evaluate JS.",
            properties = buildJsonObject {
                put("action", prop("string", "One of: open, read_page, eval_js"))
                put("target", prop("string", "URL, search query, or local HTML path (for open)"))
                put("script", prop("string", "JavaScript snippet to evaluate inside the active browser page (for eval_js)"))
            },
            required = listOf("action")
        ))
        add(toolDecl(
            name = "github_sync",
            description = "Sync GitHub repository files to workspace (pull), commit & push file edits without local git binary (push), or inspect repo config.",
            properties = buildJsonObject {
                put("action", prop("string", "One of: pull, push, status"))
                put("repo", prop("string", "GitHub owner/repo or https://github.com/owner/repo"))
                put("branch", prop("string", "Branch name (default: repo default branch)"))
                put("path", prop("string", "Relative file path in repo (for single-file push)"))
                put("content", prop("string", "File content to push (optional if reading from workspace path)"))
                put("commit_message", prop("string", "Git commit message for push"))
            },
            required = listOf("action")
        ))
        add(toolDecl(
            name = "github_trigger_apk",
            description = "Trigger GitHub Actions workflow_dispatch (e.g. build APK), check run status, or download & open APK artifact installer.",
            properties = buildJsonObject {
                put("action", prop("string", "One of: trigger, status, download_apk"))
                put("repo", prop("string", "GitHub owner/repo or URL"))
                put("workflow", prop("string", "Workflow filename (e.g. build-echoo-apk.yml)"))
                put("branch", prop("string", "Git branch (e.g. master or main)"))
                put("run_id", prop("string", "Optional workflow run ID for status/download_apk"))
                put("auto_install", prop("string", "true/false to open Android APK installer when download succeeds"))
            },
            required = listOf("action")
        ))
        add(toolDecl(
            name = "schedule_task",
            description = "Schedule an autonomous background task via Android WorkManager (or Oracle server when Remote mode active) with Notification + ntfy alerts.",
            properties = buildJsonObject {
                put("name", prop("string", "Short task label"))
                put("prompt", prop("string", "Prompt or !shell command to run when scheduled"))
                put("schedule_type", prop("string", "One of: once, interval, daily"))
                put("daily_time", prop("string", "HH:mm for daily schedule (e.g. 09:00)"))
                put("interval_minutes", prop("integer", "Minutes for interval schedule"))
                put("delay_seconds", prop("integer", "Delay in seconds for one-shot schedule"))
                put("target_mode", prop("string", "Execution target: local | remote | github"))
            },
            required = listOf("name", "prompt")
        ))
        add(toolDecl(
            name = "sync_checkpoint",
            description = "Save/load persistent state checkpoint locally (.echoo/checkpoints) or sync state with Oracle server.",
            properties = buildJsonObject {
                put("action", prop("string", "One of: save, load, push_oracle, pull_oracle"))
                put("note", prop("string", "Optional task status or context note to persist"))
            },
            required = listOf("action")
        ))
    }

    fun previewMeta(name: String, args: JsonObject?): Triple<String, String, String> {
        val path = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        return when (name) {
            "list_files" -> Triple("list", "Listing files", path.ifBlank { "." })
            "read_file" -> Triple("read", "Reading file", path.ifBlank { "file" })
            "write_file" -> Triple("write", "Writing file", path.ifBlank { "file" })
            "edit_file" -> Triple("edit", "Editing file", path.ifBlank { "file" })
            "search_files" -> Triple("search", "Searching files", args?.get("query")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "." })
            "run_shell" -> Triple("shell", "Running bash", args?.get("command")?.jsonPrimitive?.contentOrNull?.trim()?.take(80).orEmpty().ifBlank { "sh" })
            "fetch_url" -> Triple("web", "Fetching URL", args?.get("url")?.jsonPrimitive?.contentOrNull?.trim()?.take(80).orEmpty().ifBlank { "https://" })
            "get_environment_status" -> Triple("env", "Checking environment", "permissions & tools")
            "request_permission" -> Triple("perm", "Requesting permission", args?.get("kind")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "storage" })
            "present_file" -> Triple("file_card", "Attaching file", path.ifBlank { "output" })
            "open_preview" -> Triple("preview", "Opening preview", args?.get("target")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "preview" })
            "update_echoo_setting" -> Triple("setting", "Updating setting", args?.get("key")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "setting" })
            "remember_memory" -> Triple("env", "Saving memory", args?.get("fact")?.jsonPrimitive?.contentOrNull?.trim()?.take(50).orEmpty())
            "manage_notes" -> Triple("write", "Notes", args?.get("title")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { args?.get("action")?.jsonPrimitive?.contentOrNull ?: "notes" })
            "manage_server" -> Triple("shell", "Local server", args?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { args?.get("action")?.jsonPrimitive?.contentOrNull ?: "server" })
            "browser_action" -> Triple("web", "Echoo Browser", args?.get("target")?.jsonPrimitive?.contentOrNull?.trim()?.take(60).orEmpty().ifBlank { args?.get("action")?.jsonPrimitive?.contentOrNull ?: "browser" })
            "github_sync" -> Triple("web", "GitHub Sync", args?.get("repo")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { args?.get("action")?.jsonPrimitive?.contentOrNull ?: "sync" })
            "github_trigger_apk" -> Triple("shell", "GitHub Actions", args?.get("workflow")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { args?.get("action")?.jsonPrimitive?.contentOrNull ?: "workflow" })
            "schedule_task" -> Triple("env", "Scheduling task", args?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "automation" })
            "sync_checkpoint" -> Triple("env", "Checkpoint sync", args?.get("action")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "save" })
            else -> Triple("shell", "Running tool", name)
        }
    }

    suspend fun execute(
        sessionId: String,
        name: String,
        args: JsonObject?,
        projectId: String? = null,
        projectName: String? = null,
        isGitHub: Boolean = false,
        approvalMode: String = "auto",
        denyRules: List<String> = emptyList(),
        computeConfig: ComputeConfig = RemoteMcpClient.loadConfig(appContext)
    ): AgentToolResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        fun elapsed() = (System.currentTimeMillis() - started).coerceAtLeast(1L)

        val wsRoot = getWorkspaceRoot(projectId, projectName, isGitHub)

        if (approvalMode == "read_only" && name in setOf("write_file", "edit_file", "run_shell", "update_echoo_setting")) {
            val (toolType, verb, target) = previewMeta(name, args)
            return@withContext failResult(
                toolType,
                verb,
                target,
                "Blocked by Agent Security policy ('Read-Only Safe Mode'). User can change this in Agent -> Security, Presets & Rules.",
                elapsed()
            )
        }

        if (denyRules.isNotEmpty()) {
            val (toolType, verb, target) = previewMeta(name, args)
            val actionTag = when (name) {
                "run_shell" -> "shell"
                "write_file", "edit_file" -> "write"
                "read_file", "list_files", "search_files" -> "read"
                "fetch_url" -> "web"
                else -> name
            }
            val cmdArg = args?.get("command")?.jsonPrimitive?.contentOrNull
                ?: args?.get("path")?.jsonPrimitive?.contentOrNull
                ?: args?.get("url")?.jsonPrimitive?.contentOrNull
                ?: target
            val matchedRule = denyRules.firstOrNull { rule -> matchesPermissionRule(rule, actionTag, cmdArg) }
            if (matchedRule != null) {
                return@withContext failResult(
                    toolType,
                    verb,
                    target,
                    "Blocked by Agent Security Deny Rule `$matchedRule` (configurable in Agent -> Security, Presets & Rules).",
                    elapsed()
                )
            }
        }

        val remoteRoutedTools = setOf("list_files", "read_file", "write_file", "edit_file", "search_files", "run_shell")
        val result: AgentToolResult = try {
            if (computeConfig.isRemote && computeConfig.mcpUrl.isNotBlank() && name in remoteRoutedTools) {
                val (toolType, verb, target) = previewMeta(name, args)
                val orgArgs = runCatching { JSONObject(args?.toString() ?: "{}") }.getOrElse { JSONObject() }
                val res = RemoteMcpClient.executeRemoteTool(
                    mcpUrl = computeConfig.mcpUrl,
                    mcpToken = computeConfig.mcpToken,
                    toolName = name,
                    args = orgArgs,
                    projectName = projectName.orEmpty(),
                    repoUrl = computeConfig.githubRepo
                )
                AgentToolResult(
                    ok = res.optBoolean("ok", false),
                    toolType = toolType,
                    verb = "[${computeConfig.otherLabel.ifBlank { "Oracle" }}] $verb",
                    target = target,
                    output = res.optString("output", res.optString("message")),
                    durationMs = elapsed()
                )
            } else {
                when (name) {
                    "list_files" -> execListFiles(wsRoot, args, ::elapsed)
                    "read_file" -> execReadFile(wsRoot, args, ::elapsed)
                    "write_file" -> execWriteFile(wsRoot, args, ::elapsed)
                    "edit_file" -> execEditFile(wsRoot, args, ::elapsed)
                    "search_files" -> execSearchFiles(wsRoot, args, ::elapsed)
                    "run_shell" -> execShell(wsRoot, sessionId, args, ::elapsed)
                    "fetch_url" -> execFetchUrl(args, ::elapsed)
                    "get_environment_status" -> execEnvStatus(wsRoot, ::elapsed)
                    "request_permission" -> execRequestPermission(args, ::elapsed)
                    "present_file" -> execPresentFile(wsRoot, args, ::elapsed)
                    "open_preview" -> execOpenPreview(wsRoot, args, ::elapsed)
                    "update_echoo_setting" -> execUpdateSetting(args, ::elapsed)
                    "remember_memory" -> execRememberMemory(wsRoot, args, ::elapsed)
                    "manage_notes" -> execManageNotes(wsRoot, args, ::elapsed)
                    "manage_server" -> execManageServer(args, ::elapsed)
                    "browser_action" -> execBrowserAction(wsRoot, args, ::elapsed)
                    "github_sync" -> execGitHubSync(wsRoot, projectId, projectName, computeConfig, args, ::elapsed)
                    "github_trigger_apk" -> execGitHubTriggerApk(computeConfig, args, ::elapsed)
                    "schedule_task" -> execScheduleTask(projectId, projectName, computeConfig, args, ::elapsed)
                    "sync_checkpoint" -> execSyncCheckpoint(computeConfig, args, ::elapsed)
                    else -> AgentToolResult(false, "shell", "Unknown tool", name, "Unsupported tool: $name", elapsed())
                }
            }
        } catch (e: Exception) {
            val (toolType, verb, target) = previewMeta(name, args)
            AgentToolResult(false, toolType, verb, target, e.message ?: "Tool execution failed", elapsed())
        }

        EchooCheckpointManager.recordToolExecution(
            context = appContext,
            sessionId = sessionId,
            computeMode = computeConfig.normalizedMode,
            toolName = name,
            target = result.target,
            ok = result.ok,
            summary = result.output.take(260),
            durationMs = result.durationMs
        )
        return@withContext result
    }

    private fun execListFiles(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "." }
        val target = resolveAccessiblePath(wsRoot, rel)
            ?: return storageAccessError("list", "Listed files", rel, elapsed())
        if (!target.exists()) {
            return failResult("list", "Listed files", rel, "Directory not found: ${target.absolutePath}", elapsed())
        }
        val entries = (target.listFiles()?.toList() ?: emptyList())
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .take(150)
        val out = buildString {
            append("Directory: ").append(target.absolutePath).append('\n')
            if (entries.isEmpty()) {
                append("(empty directory)")
            } else {
                append(entries.joinToString("\n") { f ->
                    if (f.isDirectory) "${f.name}/" else "${f.name} (${f.length()} bytes)"
                })
            }
        }
        return AgentToolResult(true, "list", "Listed files", rel, out, elapsed())
    }

    private fun execReadFile(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rel.isBlank()) return failResult("read", "Read file", "", "Missing required parameter 'path'", elapsed())
        val target = resolveAccessiblePath(wsRoot, rel)
            ?: return storageAccessError("read", "Read file", rel, elapsed())
        if (!target.exists() || !target.isFile) {
            return failResult("read", "Read file", rel, "File not found: ${target.absolutePath}", elapsed())
        }
        if (target.length() > 512_000L) {
            return failResult("read", "Read file", rel, "File too large (${target.length()} bytes; limit 512 KB)", elapsed())
        }
        val allLines = target.readLines(Charsets.UTF_8)
        val start = (args?.get("start_line")?.jsonPrimitive?.intOrNull ?: 1).coerceAtLeast(1)
        val requestedEnd = args?.get("end_line")?.jsonPrimitive?.intOrNull ?: (start + 249)
        val end = requestedEnd.coerceIn(start, (start + 299).coerceAtMost(allLines.size.coerceAtLeast(start)))
        val out = if (allLines.isEmpty()) {
            "(empty file)"
        } else if (start > allLines.size) {
            "(file has only ${allLines.size} lines)"
        } else {
            val slice = (start..end).joinToString("\n") { idx -> "$idx: ${allLines[idx - 1]}" }
            val truncatedNote = if (end < allLines.size) "\n... (${allLines.size - end} more lines)" else ""
            slice + truncatedNote
        }
        return AgentToolResult(true, "read", "Read file", rel, out.take(24_000), elapsed())
    }

    private fun execWriteFile(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val content = args?.get("content")?.jsonPrimitive?.contentOrNull
        if (rel.isBlank() || content == null) {
            return failResult("write", "Wrote file", rel.ifBlank { "file" }, "Missing 'path' or 'content'", elapsed())
        }
        val target = resolveAccessiblePath(wsRoot, rel)
            ?: return storageAccessError("write", "Wrote file", rel, elapsed())
        val cleanRel = displayRelPath(wsRoot, target)
        saveCheckpoint(target, cleanRel)
        target.parentFile?.mkdirs()
        target.writeText(content, Charsets.UTF_8)
        val lines = content.lines().size
        val fileOp = JSONObject()
            .put("action", "write")
            .put("path", cleanRel)
            .put("absPath", target.absolutePath)
            .put("content", content)
        return AgentToolResult(
            ok = true,
            toolType = "write",
            verb = "Wrote file",
            target = cleanRel,
            output = "Wrote ${content.length} chars ($lines lines) to ${target.absolutePath}",
            durationMs = elapsed(),
            fileOp = fileOp,
            uiAction = buildFileCardAction(target, "Created/updated file")
        )
    }

    private fun execEditFile(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val oldText = args?.get("old_text")?.jsonPrimitive?.contentOrNull
        val newText = args?.get("new_text")?.jsonPrimitive?.contentOrNull
        if (rel.isBlank() || oldText == null || newText == null) {
            return failResult("edit", "Edited file", rel.ifBlank { "file" }, "Missing 'path', 'old_text', or 'new_text'", elapsed())
        }
        val target = resolveAccessiblePath(wsRoot, rel)
            ?: return storageAccessError("edit", "Edited file", rel, elapsed())
        if (!target.exists() || !target.isFile) {
            return failResult("edit", "Edited file", rel, "File not found: ${target.absolutePath}", elapsed())
        }
        val original = target.readText(Charsets.UTF_8)
        val firstIdx = original.indexOf(oldText)
        if (firstIdx < 0) {
            return failResult("edit", "Edited file", rel, "old_text not found in $rel", elapsed())
        }
        if (original.indexOf(oldText, firstIdx + oldText.length.coerceAtLeast(1)) >= 0) {
            return failResult("edit", "Edited file", rel, "old_text matched multiple places; provide more surrounding context", elapsed())
        }
        val cleanRel = displayRelPath(wsRoot, target)
        saveCheckpoint(target, cleanRel)
        val updated = original.replaceFirst(oldText, newText)
        target.writeText(updated, Charsets.UTF_8)
        val fileOp = JSONObject()
            .put("action", "write")
            .put("path", cleanRel)
            .put("absPath", target.absolutePath)
            .put("content", updated)
        return AgentToolResult(
            ok = true,
            toolType = "edit",
            verb = "Edited file",
            target = cleanRel,
            output = "Updated ${target.absolutePath} (${updated.lines().size} lines)",
            durationMs = elapsed(),
            fileOp = fileOp,
            uiAction = buildFileCardAction(target, "Edited file")
        )
    }

    private fun execSearchFiles(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val query = args?.get("query")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "." }
        if (query.isBlank()) return failResult("search", "Searched", rel, "Missing 'query'", elapsed())
        val base = resolveAccessiblePath(wsRoot, rel)
            ?: return storageAccessError("search", "Searched", query, elapsed())
        if (!base.exists()) return failResult("search", "Searched", query, "Path not found: ${base.absolutePath}", elapsed())

        val matches = mutableListOf<String>()
        val qLower = query.lowercase()
        val walkFiles = base.walkTopDown().maxDepth(6).filter { it.isFile && it.length() <= 256_000L }
        for (file in walkFiles) {
            val relPath = displayRelPath(wsRoot, file)
            if (relPath.lowercase().contains(qLower)) {
                matches += "[file] $relPath"
            }
            val lines = runCatching { file.readLines(Charsets.UTF_8) }.getOrNull() ?: continue
            for (idx in lines.indices) {
                if (lines[idx].lowercase().contains(qLower)) {
                    matches += "$relPath:${idx + 1}: ${lines[idx].trim().take(120)}"
                    if (matches.size >= 40) break
                }
            }
            if (matches.size >= 40) break
        }
        val out = if (matches.isEmpty()) "No matches found for \"$query\"" else matches.joinToString("\n")
        return AgentToolResult(true, "search", "Searched", query, out, elapsed())
    }

    private suspend fun execShell(wsRoot: File, sessionId: String, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val command = args?.get("command")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (command.isBlank()) return failResult("shell", "Ran bash", "", "Missing 'command'", elapsed())
        shellRunner.setSessionWorkingDir(sessionId.ifBlank { "1" }, wsRoot)
        val res = shellRunner.exec(sessionId.ifBlank { "1" }, command, timeoutSec = 25L)
        val exitCode = res.optInt("exit_code", 0)
        val stdout = res.optString("stdout").trimEnd()
        val stderr = res.optString("stderr").trimEnd()
        val combined = buildString {
            if (stdout.isNotBlank()) append(stdout)
            if (stderr.isNotBlank()) {
                if (isNotEmpty()) append("\n[stderr]\n")
                append(stderr)
            }
            if (isEmpty()) append("(exit $exitCode, no output)")
        }.take(16_000)
        return AgentToolResult(
            ok = exitCode == 0,
            toolType = "shell",
            verb = "Ran bash",
            target = command.take(80),
            output = combined,
            durationMs = elapsed(),
            exitCode = exitCode
        )
    }

    private fun execFetchUrl(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val url = args?.get("url")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return failResult("web", "Fetched URL", url.ifBlank { "url" }, "URL must start with http:// or https://", elapsed())
        }
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", "Echoo-Agent/2.0")
            .get()
            .build()
        httpClient.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            val cleaned = body
                .replace(Regex("<script[^>]*>[\\s\\S]*?</script>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<style[^>]*>[\\s\\S]*?</style>", RegexOption.IGNORE_CASE), " ")
                .replace(Regex("<[^>]+>"), " ")
                .replace(Regex("\\s+"), " ")
                .trim()
                .take(14_000)
            return AgentToolResult(
                ok = response.isSuccessful,
                toolType = "web",
                verb = "Fetched URL",
                target = url.take(80),
                output = "HTTP ${response.code}\n$cleaned",
                durationMs = elapsed()
            )
        }
    }

    private fun execEnvStatus(wsRoot: File, elapsed: () -> Long): AgentToolResult {
        val perms = JSONObject(AndroidSystemHelper.getPermissionsStatusJson(appContext))
        val storageInfo = JSONObject(AndroidSystemHelper.getStorageInfoJson(appContext))
        val tools = JSONArray(AndroidSystemHelper.probeDeviceToolsJson(appContext))
        val availableTools = buildList {
            for (i in 0 until tools.length()) {
                val t = tools.getJSONObject(i)
                if (t.optBoolean("available")) add(t.optString("name"))
            }
        }
        val summary = JSONObject()
            .put("activeWorkspace", wsRoot.absolutePath)
            .put("usingPublicEchooFolder", perms.optBoolean("usingPublicFolder"))
            .put("permissions", perms)
            .put("storage", storageInfo)
            .put("availableCliTools", JSONArray(availableTools))
            .toString(2)
        return AgentToolResult(true, "env", "Checked environment", wsRoot.absolutePath, summary, elapsed())
    }

    private fun execRequestPermission(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val kind = args?.get("kind")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "storage" }
        val reason = args?.get("reason")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val perms = JSONObject(AndroidSystemHelper.getPermissionsStatusJson(appContext))
        val uiAction = JSONObject()
            .put("type", "permission_checklist")
            .put("focus", kind)
            .put("reason", reason)
            .put("status", perms)
        return AgentToolResult(
            ok = true,
            toolType = "perm",
            verb = "Checked permissions",
            target = kind,
            output = "Displayed interactive permissions checklist in chat ($kind). Current status: $perms",
            durationMs = elapsed(),
            uiAction = uiAction
        )
    }

    private fun execPresentFile(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val label = args?.get("label")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rel.isBlank()) return failResult("file_card", "Attached file", "file", "Missing 'path'", elapsed())
        val target = resolveAccessiblePath(wsRoot, rel)
            ?: AndroidSystemHelper.resolveExistingFile(appContext, rel)
            ?: return failResult("file_card", "Attached file", rel, "File not found: $rel", elapsed())
        if (!target.exists() || !target.isFile) {
            return failResult("file_card", "Attached file", rel, "File does not exist: ${target.absolutePath}", elapsed())
        }
        val action = buildFileCardAction(target, label)
        return AgentToolResult(
            ok = true,
            toolType = "file_card",
            verb = "Attached output",
            target = target.name,
            output = "Presented clickable file card for ${target.absolutePath} (${target.length()} bytes)",
            durationMs = elapsed(),
            uiAction = action
        )
    }

    private fun execOpenPreview(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val raw = args?.get("target")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val title = args?.get("title")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (raw.isBlank()) return failResult("preview", "Opened preview", "", "Missing 'target'", elapsed())
        val isUrl = raw.startsWith("http://", true) || raw.startsWith("https://", true)
        val resolvedTarget = if (isUrl) {
            raw
        } else {
            val file = resolveAccessiblePath(wsRoot, raw) ?: AndroidSystemHelper.resolveExistingFile(appContext, raw)
            if (file == null || !file.exists()) {
                return failResult("preview", "Opened preview", raw, "HTML/file not found: $raw", elapsed())
            }
            file.absolutePath
        }
        val uiAction = JSONObject()
            .put("type", "open_preview")
            .put("target", resolvedTarget)
            .put("isUrl", isUrl)
            .put("title", title.ifBlank { File(resolvedTarget).name.ifBlank { "Live Preview" } })
        return AgentToolResult(
            ok = true,
            toolType = "preview",
            verb = "Live Preview",
            target = resolvedTarget.take(80),
            output = "Launched in-app WebView Preview for $resolvedTarget",
            durationMs = elapsed(),
            uiAction = uiAction
        )
    }

    private fun execUpdateSetting(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val key = args?.get("key")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val value = args?.get("value")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (key.isBlank()) return failResult("setting", "Updated setting", "", "Missing 'key'", elapsed())
        val uiAction = JSONObject()
            .put("type", "update_setting")
            .put("key", key)
            .put("value", value)
        return AgentToolResult(
            ok = true,
            toolType = "setting",
            verb = "Updated setting",
            target = "$key = $value",
            output = "Applied setting update: $key -> $value",
            durationMs = elapsed(),
            uiAction = uiAction
        )
    }

    private fun execRememberMemory(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val fact = args?.get("fact")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (fact.isBlank()) return failResult("env", "Saving memory", "", "Missing 'fact'", elapsed())
        val memFile = File(wsRoot, ".echoo/MEMORY.md")
        memFile.parentFile?.mkdirs()
        val existing = if (memFile.exists()) runCatching { memFile.readText(Charsets.UTF_8) }.getOrDefault("") else "# Echoo Agent Memory\n"
        val updated = existing.trimEnd() + "\n- $fact\n"
        memFile.writeText(updated, Charsets.UTF_8)
        val uiAction = JSONObject().put("type", "memory_added").put("fact", fact)
        return AgentToolResult(
            ok = true,
            toolType = "env",
            verb = "Saved memory",
            target = fact.take(60),
            output = "Saved to persistent Agent Memory: $fact",
            durationMs = elapsed(),
            uiAction = uiAction
        )
    }

    private fun execManageNotes(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val action = args?.get("action")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val title = args?.get("title")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val content = args?.get("content")?.jsonPrimitive?.contentOrNull ?: ""
        val notesDir = File(wsRoot, ".echoo/notes").apply { mkdirs() }
        val safeName = title.replace(Regex("[^a-zA-Z0-9._ -]"), "_").trim().ifBlank { "note_${System.currentTimeMillis()}" }
            .let { if (it.endsWith(".md", true)) it else "$it.md" }

        return when (action) {
            "list" -> {
                val files = notesDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() }.orEmpty()
                val out = if (files.isEmpty()) "(no notes saved in .echoo/notes)"
                else files.joinToString("\n") { "- ${it.name} (${it.length()} bytes)" }
                AgentToolResult(true, "list", "Listed notes", "${files.size} note(s)", out, elapsed())
            }
            "read" -> {
                if (title.isBlank()) return failResult("read", "Read note", "", "Missing note title", elapsed())
                val f = File(notesDir, safeName)
                if (!f.exists()) return failResult("read", "Read note", title, "Note not found: $safeName", elapsed())
                AgentToolResult(true, "read", "Read note", f.name, f.readText(Charsets.UTF_8), elapsed())
            }
            "write" -> {
                if (title.isBlank()) return failResult("write", "Saved note", "", "Missing note title", elapsed())
                val f = File(notesDir, safeName)
                f.writeText(content, Charsets.UTF_8)
                val uiAction = JSONObject().put("type", "note_saved").put("title", title).put("content", content)
                AgentToolResult(true, "write", "Saved note", f.name, "Saved note ${f.absolutePath}", elapsed(), uiAction = uiAction)
            }
            "delete" -> {
                if (title.isBlank()) return failResult("write", "Deleted note", "", "Missing note title", elapsed())
                val f = File(notesDir, safeName)
                val ok = f.delete()
                AgentToolResult(ok, "write", "Deleted note", f.name, if (ok) "Deleted $safeName" else "Note not found", elapsed())
            }
            else -> failResult("write", "Notes", action, "Invalid action '$action' (use list|read|write|delete)", elapsed())
        }
    }

    private fun execManageServer(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val action = args?.get("action")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        return when (action) {
            "start" -> {
                val name = args?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Dev Server" }
                val cmd = args?.get("command")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (cmd.isBlank()) return failResult("shell", "Start server", name, "Missing 'command'", elapsed())
                val res = shellRunner.startBackgroundServer(name, cmd, "1")
                AgentToolResult(res.optBoolean("ok"), "shell", "Started server", res.optString("id", name), res.toString(2), elapsed())
            }
            "stop" -> {
                val id = args?.get("id")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val res = shellRunner.stopBackgroundServer(id)
                AgentToolResult(res.optBoolean("ok"), "shell", "Stopped server", id, res.toString(2), elapsed())
            }
            "list" -> {
                val raw = shellRunner.listBackgroundServersJson()
                AgentToolResult(true, "shell", "Listed servers", "E-Shell servers", raw, elapsed())
            }
            else -> failResult("shell", "Server", action, "Invalid action '$action' (use start|stop|list)", elapsed())
        }
    }

    private fun execBrowserAction(wsRoot: File, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val action = args?.get("action")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val browser = inAppBrowser
        return when (action) {
            "open" -> {
                val rawTarget = args?.get("target")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                if (rawTarget.isBlank()) return failResult("web", "Echoo Browser", "", "Missing 'target'", elapsed())
                val resolved = if (rawTarget.startsWith("http://", true) || rawTarget.startsWith("https://", true) || !rawTarget.contains('/')) {
                    rawTarget
                } else {
                    resolveAccessiblePath(wsRoot, rawTarget)?.absolutePath ?: rawTarget
                }
                if (browser != null) {
                    browser.open(resolved, "Echoo Browser")
                    AgentToolResult(true, "web", "Opened in Browser", resolved.take(70), "Opened $resolved inside Echoo In-App Browser", elapsed())
                } else {
                    val uiAction = JSONObject().put("type", "open_preview").put("target", resolved).put("isUrl", true).put("title", "Echoo Browser")
                    AgentToolResult(true, "web", "Opened in Browser", resolved.take(70), "Opened $resolved", elapsed(), uiAction = uiAction)
                }
            }
            "read_page" -> {
                if (browser == null) return failResult("web", "Read page", "", "Browser controller unavailable", elapsed())
                val summary = browser.readActivePageSummary()
                AgentToolResult(summary.optBoolean("ok", true), "web", "Read browser page", browser.currentUrl.take(60), summary.toString(2), elapsed())
            }
            "eval_js" -> {
                val script = args?.get("script")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (browser == null || script.isBlank()) return failResult("web", "Eval JS", "", "Browser unavailable or empty script", elapsed())
                val out = browser.evaluateScript(script)
                AgentToolResult(true, "web", "Evaluated JS", browser.currentUrl.take(60), out, elapsed())
            }
            else -> failResult("web", "Echoo Browser", action, "Invalid action '$action' (use open|read_page|eval_js)", elapsed())
        }
    }

    private fun execGitHubSync(
        wsRoot: File,
        projectId: String?,
        projectName: String?,
        cfg: ComputeConfig,
        args: JsonObject?,
        elapsed: () -> Long
    ): AgentToolResult {
        val action = args?.get("action")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val repo = args?.get("repo")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { cfg.githubRepo }
        val branch = args?.get("branch")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { cfg.githubBranch }
        if (repo.isBlank() && action != "status") {
            return failResult("web", "GitHub Sync", action, "Missing GitHub repo (configure in Compute Power or pass 'repo').", elapsed())
        }
        return when (action) {
            "status" -> {
                val info = JSONObject()
                    .put("repo", repo)
                    .put("branch", branch)
                    .put("hasToken", cfg.githubToken.isNotBlank())
                    .put("workspaceDir", wsRoot.absolutePath)
                AgentToolResult(true, "web", "GitHub status", repo.ifBlank { "unconfigured" }, info.toString(2), elapsed())
            }
            "pull" -> {
                val res = GitHubRepoSyncService.pullRepoToWorkspace(
                    context = appContext,
                    repoInput = repo,
                    branchInput = branch,
                    tokenInput = cfg.githubToken,
                    projectId = projectId.orEmpty(),
                    projectName = projectName.orEmpty()
                )
                val ok = res.optBoolean("ok", false)
                val uiAction = if (ok) {
                    JSONObject()
                        .put("type", "github_synced")
                        .put("projectId", projectId ?: "default")
                        .put("repoUrl", res.optString("repoUrl"))
                        .put("branch", res.optString("branch"))
                        .put("workspacePath", res.optString("workspacePath"))
                        .put("files", res.optJSONArray("files") ?: JSONArray())
                } else null
                val summary = if (ok) {
                    res.optString("message") + "\nWorkspace: " + res.optString("workspacePath")
                } else {
                    res.optString("message")
                }
                AgentToolResult(ok, "web", "Pulled GitHub repo", repo, summary, elapsed(), uiAction = uiAction)
            }
            "push" -> {
                val relPath = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
                val msg = args?.get("commit_message")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Update via Echoo Agent" }
                if (relPath.isBlank()) {
                    return failResult("web", "GitHub Push", repo, "Pass 'path' (relative file path in repo/workspace) to commit & push.", elapsed())
                }
                val content = args?.get("content")?.jsonPrimitive?.contentOrNull
                val fileObj = JSONObject().put("path", relPath)
                if (content != null) fileObj.put("content", content)
                val res = GitHubRepoSyncService.commitAndPushFiles(
                    context = appContext,
                    repoInput = repo,
                    branchInput = branch,
                    tokenInput = cfg.githubToken,
                    commitMessage = msg,
                    filesArray = JSONArray().put(fileObj),
                    wsRoot = wsRoot
                )
                AgentToolResult(res.optBoolean("ok", false), "web", "Pushed to GitHub", "$repo:$relPath", res.toString(2), elapsed())
            }
            else -> failResult("web", "GitHub Sync", action, "Invalid action '$action' (use pull|push|status)", elapsed())
        }
    }

    private fun execGitHubTriggerApk(
        cfg: ComputeConfig,
        args: JsonObject?,
        elapsed: () -> Long
    ): AgentToolResult {
        val action = args?.get("action")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty()
        val repo = args?.get("repo")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { cfg.githubRepo }
        val workflow = args?.get("workflow")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { cfg.githubWorkflow }
        val branch = args?.get("branch")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { cfg.githubBranch }
        if (repo.isBlank()) {
            return failResult("shell", "GitHub Actions", action, "Missing GitHub repository.", elapsed())
        }
        return when (action) {
            "trigger" -> {
                val res = GitHubRepoSyncService.triggerWorkflowDispatch(
                    context = appContext,
                    repoInput = repo,
                    workflowInput = workflow,
                    branchInput = branch,
                    tokenInput = cfg.githubToken
                )
                AgentToolResult(res.optBoolean("ok", false), "shell", "Dispatched workflow", "$repo/$workflow", res.toString(2), elapsed())
            }
            "status", "download_apk" -> {
                val runId = args?.get("run_id")?.jsonPrimitive?.contentOrNull?.trim()?.toLongOrNull() ?: 0L
                val autoInstall = args?.get("auto_install")?.jsonPrimitive?.contentOrNull?.equals("true", true) == true
                val res = GitHubRepoSyncService.fetchWorkflowStatusAndApk(
                    context = appContext,
                    repoInput = repo,
                    tokenInput = cfg.githubToken,
                    runIdInput = runId,
                    autoInstall = autoInstall
                )
                val apkPath = res.optString("apkPath")
                val uiAction = if (apkPath.isNotBlank() && File(apkPath).exists()) {
                    buildFileCardAction(File(apkPath), "CI Built APK")
                } else null
                AgentToolResult(res.optBoolean("ok", false), "shell", "Checked CI / APK", repo, res.toString(2), elapsed(), uiAction = uiAction)
            }
            else -> failResult("shell", "GitHub Actions", action, "Invalid action '$action' (use trigger|status|download_apk)", elapsed())
        }
    }

    private fun execScheduleTask(
        projectId: String?,
        projectName: String?,
        cfg: ComputeConfig,
        args: JsonObject?,
        elapsed: () -> Long
    ): AgentToolResult {
        val name = args?.get("name")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "Scheduled Task" }
        val prompt = args?.get("prompt")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (prompt.isBlank()) return failResult("env", "Schedule task", name, "Missing 'prompt'", elapsed())

        val scheduleType = args?.get("schedule_type")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifBlank { "daily" }
        val dailyTime = args?.get("daily_time")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "09:00" }
        val intervalMinutes = args?.get("interval_minutes")?.jsonPrimitive?.intOrNull ?: 60
        val delaySeconds = args?.get("delay_seconds")?.jsonPrimitive?.intOrNull ?: 30
        val targetMode = args?.get("target_mode")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifBlank { cfg.normalizedMode }

        val jobReq = JSONObject()
            .put("name", name)
            .put("prompt", prompt)
            .put("scheduleType", scheduleType)
            .put("dailyTime", dailyTime)
            .put("intervalMinutes", intervalMinutes)
            .put("delaySeconds", delaySeconds)
            .put("targetMode", targetMode)
            .put("projectId", projectId ?: "default")
            .put("projectName", projectName ?: "Default")
            .put("ntfyUrl", cfg.ntfyUrl)
            .put("ntfyTopic", cfg.ntfyTopic)
            .put("enabled", true)

        val res = EchooBackgroundScheduler.scheduleJob(appContext, jobReq.toString())
        val ok = res.optBoolean("ok", false)
        val uiAction = if (ok) JSONObject().put("type", "scheduled_job_added").put("job", res.optJSONObject("job")) else null
        return AgentToolResult(ok, "env", "Scheduled task", name, res.toString(2), elapsed(), uiAction = uiAction)
    }

    private fun execSyncCheckpoint(
        cfg: ComputeConfig,
        args: JsonObject?,
        elapsed: () -> Long
    ): AgentToolResult {
        val action = args?.get("action")?.jsonPrimitive?.contentOrNull?.trim()?.lowercase().orEmpty().ifBlank { "save" }
        val note = args?.get("note")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        return when (action) {
            "load" -> {
                val cp = EchooCheckpointManager.loadCheckpoint(appContext)
                AgentToolResult(true, "env", "Loaded checkpoint", cp.optString("checkpointPath"), cp.toString(2), elapsed())
            }
            "pull_oracle" -> {
                val res = RemoteMcpClient.fetchStateFromOracle(cfg.mcpUrl, cfg.mcpToken)
                AgentToolResult(res.optBoolean("ok", false), "env", "Pulled Oracle state", cfg.mcpUrl.ifBlank { "oracle" }, res.toString(2), elapsed())
            }
            "push_oracle", "save" -> {
                val payload = JSONObject()
                if (note.isNotBlank()) payload.put("activeTask", note)
                val syncRemote = action == "push_oracle" || (cfg.isRemote && cfg.mcpUrl.isNotBlank())
                val res = EchooCheckpointManager.saveCheckpoint(appContext, payload.toString(), syncToOracle = syncRemote)
                AgentToolResult(res.optBoolean("ok", false), "env", "Saved checkpoint", res.optString("checkpointPath"), res.toString(2), elapsed())
            }
            else -> failResult("env", "Checkpoint", action, "Invalid action '$action' (use save|load|push_oracle|pull_oracle)", elapsed())
        }
    }

    private fun buildFileCardAction(file: File, label: String): JSONObject {
        val name = file.name
        val lower = name.lowercase()
        return JSONObject()
            .put("type", "file_card")
            .put("name", name)
            .put("path", file.absolutePath)
            .put("size", file.length())
            .put("label", label)
            .put("isApk", lower.endsWith(".apk"))
            .put("isHtml", lower.endsWith(".html") || lower.endsWith(".htm"))
    }

    private fun resolveAccessiblePath(wsRoot: File, rawRel: String): File? {
        val clean = rawRel.trim().removePrefix("file://").replace('\\', '/')
        val wsCanon = wsRoot.canonicalFile
        if (!clean.startsWith("/")) {
            val candidate = File(wsRoot, clean.ifBlank { "." }).canonicalFile
            return if (isInsideDir(candidate, wsCanon)) candidate else null
        }
        val candidate = File(clean).canonicalFile
        if (isInsideDir(candidate, wsCanon)) return candidate
        val appWs = File(appContext.filesDir, "workspace").canonicalFile
        if (isInsideDir(candidate, appWs)) return candidate
        if (AndroidSystemHelper.hasAllFilesAccess(appContext)) {
            val sdcard = AndroidSystemHelper.getPublicEchooDir().parentFile?.canonicalFile
            val emulated = File("/storage/emulated/0").canonicalFile
            if ((sdcard != null && isInsideDir(candidate, sdcard)) || isInsideDir(candidate, emulated)) {
                return candidate
            }
        }
        return null
    }

    private fun storageAccessError(toolType: String, verb: String, target: String, elapsed: Long): AgentToolResult {
        val needsStorage = (target.startsWith("/sdcard", true) || target.startsWith("/storage", true)) &&
            !AndroidSystemHelper.hasAllFilesAccess(appContext)
        val msg = if (needsStorage) {
            "Storage permission denied for '$target'. Call request_permission(kind='storage') so the user can grant All-Files Access for /sdcard/Echoo."
        } else {
            "Path escapes allowed workspace sandbox: $target"
        }
        val uiAction = if (needsStorage) {
            JSONObject()
                .put("type", "permission_checklist")
                .put("focus", "storage")
                .put("reason", "Needed to read & write files in /sdcard/Echoo and shared phone storage.")
                .put("status", JSONObject(AndroidSystemHelper.getPermissionsStatusJson(appContext)))
        } else null
        return AgentToolResult(false, toolType, verb, target, msg, elapsed, uiAction = uiAction)
    }

    private fun isInsideDir(targetCanon: File, rootCanon: File): Boolean {
        val rootPath = rootCanon.path
        val targetPath = targetCanon.path
        return targetPath == rootPath || targetPath.startsWith("$rootPath${File.separator}")
    }

    private fun displayRelPath(wsRoot: File, file: File): String {
        val rootPath = wsRoot.canonicalFile.path
        val filePath = file.canonicalFile.path
        return if (filePath == rootPath) "."
        else if (filePath.startsWith("$rootPath${File.separator}")) filePath.removePrefix("$rootPath${File.separator}").replace(File.separatorChar, '/')
        else filePath
    }

    private fun matchesPermissionRule(rule: String, actionTag: String, target: String): Boolean {
        val clean = rule.trim()
        if (clean.isEmpty()) return false
        val open = clean.indexOf('(')
        val close = clean.lastIndexOf(')')
        if (open <= 0 || close <= open) {
            return target.contains(clean, ignoreCase = true)
        }
        val ruleAction = clean.substring(0, open).trim().lowercase()
        if (ruleAction != "*" && ruleAction != actionTag.lowercase()) return false
        val pattern = clean.substring(open + 1, close).trim()
        if (pattern.isEmpty() || pattern == "*") return true
        val regexStr = buildString {
            append(".*")
            for (ch in pattern) {
                when (ch) {
                    '*' -> append(".*")
                    '?' -> append('.')
                    else -> append(Regex.escape(ch.toString()))
                }
            }
            append(".*")
        }
        return runCatching { Regex(regexStr, setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)).matches(target) }
            .getOrDefault(target.contains(pattern, ignoreCase = true))
    }

    private fun failResult(toolType: String, verb: String, target: String, msg: String, durationMs: Long) =
        AgentToolResult(false, toolType, verb, target, msg, durationMs)

    private fun toolDecl(
        name: String,
        description: String,
        properties: JsonObject,
        required: List<String> = emptyList()
    ): JsonObject = buildJsonObject {
        put("name", JsonPrimitive(name))
        put("description", JsonPrimitive(description))
        put("parameters", buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", properties)
            if (required.isNotEmpty()) {
                put("required", buildJsonArray { required.forEach { add(JsonPrimitive(it)) } })
            }
        })
    }

    private fun prop(type: String, description: String): JsonObject = buildJsonObject {
        put("type", JsonPrimitive(type))
        put("description", JsonPrimitive(description))
    }
}
