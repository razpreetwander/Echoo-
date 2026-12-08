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
    val fileOp: JSONObject? = null
)

/**
 * Sandboxed real tool executor for Echoo's Antigravity agent loop.
 * Operates inside [filesDir/workspace], sharing the exact same working root as [LocalShellRunner].
 */
class AgentToolExecutor(
    context: Context,
    private val shellRunner: LocalShellRunner
) {
    private val appContext = context.applicationContext
    private val workspaceRoot = File(appContext.filesDir, "workspace").apply { mkdirs() }
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getWorkspaceRoot(): File = workspaceRoot

    fun hydrateProjectFiles(projectFiles: JSONArray?) {
        if (projectFiles == null || projectFiles.length() == 0) return
        val rootCanon = workspaceRoot.canonicalFile
        for (i in 0 until projectFiles.length()) {
            val item = projectFiles.optJSONObject(i) ?: continue
            val rawName = item.optString("name").trim().replace('\\', '/')
            if (rawName.isBlank()) continue
            val content = item.optString("content", "")
            // Skip large binary data URLs when seeding workspace text files
            if (content.startsWith("data:") && content.length > 4096) continue
            val cleanRel = rawName.trimStart('/')
            val target = File(workspaceRoot, cleanRel).canonicalFile
            if (!isInsideWorkspace(target, rootCanon)) continue
            runCatching {
                target.parentFile?.mkdirs()
                target.writeText(content, Charsets.UTF_8)
            }
        }
    }

    fun functionDeclarations(): JsonArray = buildJsonArray {
        add(toolDecl(
            name = "list_files",
            description = "List files and subdirectories inside the Echoo agent workspace.",
            properties = buildJsonObject {
                put("path", prop("string", "Relative path inside the workspace (default: '.')"))
            }
        ))
        add(toolDecl(
            name = "read_file",
            description = "Read UTF-8 text lines from a file in the workspace.",
            properties = buildJsonObject {
                put("path", prop("string", "Relative path of the file to read"))
                put("start_line", prop("integer", "Optional 1-indexed start line"))
                put("end_line", prop("integer", "Optional 1-indexed end line (max 300 lines per call)"))
            },
            required = listOf("path")
        ))
        add(toolDecl(
            name = "write_file",
            description = "Create or overwrite a text file in the workspace (and update open project files).",
            properties = buildJsonObject {
                put("path", prop("string", "Relative file path inside the workspace"))
                put("content", prop("string", "Full file content to write"))
            },
            required = listOf("path", "content")
        ))
        add(toolDecl(
            name = "edit_file",
            description = "Replace an exact substring in an existing workspace file.",
            properties = buildJsonObject {
                put("path", prop("string", "Relative file path inside the workspace"))
                put("old_text", prop("string", "Exact existing text to replace"))
                put("new_text", prop("string", "Replacement text"))
            },
            required = listOf("path", "old_text", "new_text")
        ))
        add(toolDecl(
            name = "search_files",
            description = "Search for matching filenames or text occurrences inside the workspace.",
            properties = buildJsonObject {
                put("query", prop("string", "Search query text (case-insensitive substring)"))
                put("path", prop("string", "Optional relative subdirectory to search (default: '.')"))
            },
            required = listOf("query")
        ))
        add(toolDecl(
            name = "run_shell",
            description = "Execute a sandboxed Android shell command inside the workspace directory.",
            properties = buildJsonObject {
                put("command", prop("string", "Shell command to run via /system/bin/sh"))
            },
            required = listOf("command")
        ))
        add(toolDecl(
            name = "fetch_url",
            description = "Fetch text or HTML content from an HTTP/HTTPS URL.",
            properties = buildJsonObject {
                put("url", prop("string", "HTTP or HTTPS URL to fetch"))
            },
            required = listOf("url")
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
            "run_shell" -> Triple("shell", "Running command", args?.get("command")?.jsonPrimitive?.contentOrNull?.trim()?.take(80).orEmpty().ifBlank { "sh" })
            "fetch_url" -> Triple("web", "Fetching URL", args?.get("url")?.jsonPrimitive?.contentOrNull?.trim()?.take(80).orEmpty().ifBlank { "https://" })
            else -> Triple("shell", "Running tool", name)
        }
    }

    suspend fun execute(
        sessionId: String,
        name: String,
        args: JsonObject?
    ): AgentToolResult = withContext(Dispatchers.IO) {
        val started = System.currentTimeMillis()
        fun elapsed() = (System.currentTimeMillis() - started).coerceAtLeast(1L)

        try {
            when (name) {
                "list_files" -> execListFiles(args, ::elapsed)
                "read_file" -> execReadFile(args, ::elapsed)
                "write_file" -> execWriteFile(args, ::elapsed)
                "edit_file" -> execEditFile(args, ::elapsed)
                "search_files" -> execSearchFiles(args, ::elapsed)
                "run_shell" -> execShell(sessionId, args, ::elapsed)
                "fetch_url" -> execFetchUrl(args, ::elapsed)
                else -> AgentToolResult(
                    ok = false,
                    toolType = "shell",
                    verb = "Unknown tool",
                    target = name,
                    output = "Unsupported tool: $name",
                    durationMs = elapsed()
                )
            }
        } catch (e: Exception) {
            val (_, verb, target) = previewMeta(name, args)
            AgentToolResult(
                ok = false,
                toolType = "shell",
                verb = verb,
                target = target,
                output = e.message ?: "Tool execution failed",
                durationMs = elapsed()
            )
        }
    }

    private fun execListFiles(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "." }
        val target = resolveWorkspacePath(rel)
            ?: return failResult("list", "Listed files", rel, "Path escapes workspace sandbox", elapsed())
        if (!target.exists()) {
            return failResult("list", "Listed files", rel, "Directory not found: $rel", elapsed())
        }
        val entries = (target.listFiles()?.toList() ?: emptyList())
            .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase() })
            .take(150)
        val out = if (entries.isEmpty()) {
            "(empty directory)"
        } else {
            entries.joinToString("\n") { f ->
                if (f.isDirectory) "${f.name}/" else "${f.name} (${f.length()} bytes)"
            }
        }
        return AgentToolResult(true, "list", "Listed files", rel, out, elapsed())
    }

    private fun execReadFile(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (rel.isBlank()) return failResult("read", "Read file", "", "Missing required parameter 'path'", elapsed())
        val target = resolveWorkspacePath(rel)
            ?: return failResult("read", "Read file", rel, "Path escapes workspace sandbox", elapsed())
        if (!target.exists() || !target.isFile) {
            return failResult("read", "Read file", rel, "File not found: $rel", elapsed())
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

    private fun execWriteFile(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val content = args?.get("content")?.jsonPrimitive?.contentOrNull
        if (rel.isBlank() || content == null) {
            return failResult("write", "Wrote file", rel.ifBlank { "file" }, "Missing 'path' or 'content'", elapsed())
        }
        val target = resolveWorkspacePath(rel)
            ?: return failResult("write", "Wrote file", rel, "Path escapes workspace sandbox", elapsed())
        target.parentFile?.mkdirs()
        target.writeText(content, Charsets.UTF_8)
        val cleanRel = relativeWorkspacePath(target)
        val lines = content.lines().size
        val fileOp = JSONObject()
            .put("action", "write")
            .put("path", cleanRel)
            .put("content", content)
        return AgentToolResult(
            ok = true,
            toolType = "write",
            verb = "Wrote file",
            target = cleanRel,
            output = "Wrote ${content.length} chars ($lines lines) to $cleanRel",
            durationMs = elapsed(),
            fileOp = fileOp
        )
    }

    private fun execEditFile(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val oldText = args?.get("old_text")?.jsonPrimitive?.contentOrNull
        val newText = args?.get("new_text")?.jsonPrimitive?.contentOrNull
        if (rel.isBlank() || oldText == null || newText == null) {
            return failResult("edit", "Edited file", rel.ifBlank { "file" }, "Missing 'path', 'old_text', or 'new_text'", elapsed())
        }
        val target = resolveWorkspacePath(rel)
            ?: return failResult("edit", "Edited file", rel, "Path escapes workspace sandbox", elapsed())
        if (!target.exists() || !target.isFile) {
            return failResult("edit", "Edited file", rel, "File not found: $rel", elapsed())
        }
        val original = target.readText(Charsets.UTF_8)
        val firstIdx = original.indexOf(oldText)
        if (firstIdx < 0) {
            return failResult("edit", "Edited file", rel, "old_text not found in $rel", elapsed())
        }
        if (original.indexOf(oldText, firstIdx + oldText.length.coerceAtLeast(1)) >= 0) {
            return failResult("edit", "Edited file", rel, "old_text matched multiple places; provide more surrounding context", elapsed())
        }
        val updated = original.replaceFirst(oldText, newText)
        target.writeText(updated, Charsets.UTF_8)
        val cleanRel = relativeWorkspacePath(target)
        val fileOp = JSONObject()
            .put("action", "write")
            .put("path", cleanRel)
            .put("content", updated)
        return AgentToolResult(
            ok = true,
            toolType = "edit",
            verb = "Edited file",
            target = cleanRel,
            output = "Updated $cleanRel (${updated.lines().size} lines)",
            durationMs = elapsed(),
            fileOp = fileOp
        )
    }

    private fun execSearchFiles(args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val query = args?.get("query")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val rel = args?.get("path")?.jsonPrimitive?.contentOrNull?.trim().orEmpty().ifBlank { "." }
        if (query.isBlank()) return failResult("search", "Searched", rel, "Missing 'query'", elapsed())
        val base = resolveWorkspacePath(rel)
            ?: return failResult("search", "Searched", query, "Path escapes workspace sandbox", elapsed())
        if (!base.exists()) return failResult("search", "Searched", query, "Path not found: $rel", elapsed())

        val matches = mutableListOf<String>()
        val qLower = query.lowercase()
        val walkFiles = base.walkTopDown().maxDepth(6).filter { it.isFile && it.length() <= 256_000L }
        for (file in walkFiles) {
            val relPath = relativeWorkspacePath(file)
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

    private suspend fun execShell(sessionId: String, args: JsonObject?, elapsed: () -> Long): AgentToolResult {
        val command = args?.get("command")?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (command.isBlank()) return failResult("shell", "Ran command", "", "Missing 'command'", elapsed())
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
            verb = "Ran command",
            target = command.take(80),
            output = combined,
            durationMs = elapsed()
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

    private fun resolveWorkspacePath(rawRel: String): File? {
        val rootCanon = workspaceRoot.canonicalFile
        val clean = rawRel.trim().replace('\\', '/')
        val candidate = if (clean.startsWith("/")) {
            val f = File(clean).canonicalFile
            if (isInsideWorkspace(f, rootCanon)) f else null
        } else {
            val f = File(workspaceRoot, clean.ifBlank { "." }).canonicalFile
            if (isInsideWorkspace(f, rootCanon)) f else null
        }
        return candidate
    }

    private fun isInsideWorkspace(targetCanon: File, rootCanon: File): Boolean {
        val rootPath = rootCanon.path
        val targetPath = targetCanon.path
        return targetPath == rootPath || targetPath.startsWith("$rootPath${File.separator}")
    }

    private fun relativeWorkspacePath(file: File): String {
        val rootPath = workspaceRoot.canonicalFile.path
        val filePath = file.canonicalFile.path
        return if (filePath == rootPath) "."
        else filePath.removePrefix("$rootPath${File.separator}").replace(File.separatorChar, '/')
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
