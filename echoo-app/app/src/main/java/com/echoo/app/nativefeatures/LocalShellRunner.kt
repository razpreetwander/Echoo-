package com.echoo.app.nativefeatures

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Echoo Shell (E-Shell): sandboxed Android shell & background server runner operating in
 * `/sdcard/Echoo` when All-Files Storage is granted (or `filesDir/workspace/Echoo` until then).
 */
class LocalShellRunner(context: Context) {

    private val appContext = context.applicationContext
    private val sessionCwds = ConcurrentHashMap<String, File>()
    private val vaultEnv = ConcurrentHashMap<String, String>()
    private val serverCounter = AtomicInteger(1)
    private val servers = ConcurrentHashMap<String, BackgroundServer>()

    private data class BackgroundServer(
        val id: String,
        val name: String,
        val command: String,
        val cwd: String,
        val process: Process,
        val startedAtMs: Long,
        val logs: CopyOnWriteArrayList<String> = CopyOnWriteArrayList()
    ) {
        @Volatile
        var detectedPort: Int? = null
    }

    fun setVaultEnvJson(envJson: String) {
        vaultEnv.clear()
        runCatching {
            val obj = JSONObject(envJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val k = keys.next().trim()
                val v = obj.optString(k)
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    vaultEnv[k] = v
                }
            }
        }
    }

    fun currentWorkspaceRoot(): File = AndroidSystemHelper.getDefaultWorkspaceDir(appContext)

    fun setSessionWorkingDir(sessionId: String, dir: File) {
        if (dir.exists() && dir.isDirectory) {
            sessionCwds[sessionId] = dir
        }
    }

    fun getWorkingDir(sessionId: String): File {
        val defaultRoot = currentWorkspaceRoot()
        val privateFallback = File(appContext.filesDir, "workspace/Echoo").canonicalPath
        val existing = sessionCwds[sessionId]
        if (existing != null && existing.exists() && existing.isDirectory) {
            // Auto-promote to /sdcard/Echoo once storage permission becomes active if session sat at fallback root
            if (existing.canonicalPath == privateFallback && defaultRoot.canonicalPath != privateFallback) {
                sessionCwds[sessionId] = defaultRoot
                return defaultRoot
            }
            return existing
        }
        return defaultRoot
    }

    private fun configureEnv(env: MutableMap<String, String>, wsRoot: File, currentDir: File) {
        val localBin = File(appContext.filesDir, "bin").apply { mkdirs() }.absolutePath
        val sysPath = System.getenv("PATH") ?: "/system/bin:/system/xbin:/vendor/bin"
        env["HOME"] = wsRoot.absolutePath
        env["ECHOO_WORKSPACE"] = wsRoot.absolutePath
        env["ECHOO_PUBLIC_DIR"] = AndroidSystemHelper.getPublicEchooDir().absolutePath
        env["PWD"] = currentDir.absolutePath
        env["TMPDIR"] = appContext.cacheDir.absolutePath
        env["PATH"] = "$localBin:$sysPath"
        env["TERM"] = "xterm-256color"
        for ((k, v) in vaultEnv) {
            env[k] = v
        }
    }

    fun startBackgroundServer(name: String, rawCommand: String, sessionId: String = "1"): JSONObject {
        val cmd = rawCommand.trim()
        if (cmd.isEmpty()) return JSONObject().put("ok", false).put("message", "Empty server command")
        val wsRoot = currentWorkspaceRoot()
        val cwd = getWorkingDir(sessionId)
        val shellBin = if (File("/system/bin/sh").exists()) "/system/bin/sh" else "sh"
        val id = "srv_" + serverCounter.getAndIncrement()
        val cleanName = name.trim().ifBlank { cmd.take(28) }
        return try {
            val pb = ProcessBuilder(shellBin, "-c", cmd).directory(cwd).redirectErrorStream(true)
            configureEnv(pb.environment(), wsRoot, cwd)
            val proc = pb.start()
            val entry = BackgroundServer(id, cleanName, cmd, cwd.absolutePath, proc, System.currentTimeMillis())
            Regex("(?:127\\.0\\.0\\.1|localhost|0\\.0\\.0\\.0):(\\d{2,5})|--port[= ](\\d{2,5})|\\s-p\\s+(\\d{2,5})|http\\.server\\s+(\\d{2,5})")
                .find(cmd)?.groupValues?.drop(1)?.firstOrNull { it.isNotBlank() }?.toIntOrNull()?.let {
                    entry.detectedPort = it
                }
            servers[id] = entry
            Thread {
                runCatching {
                    proc.inputStream.bufferedReader().use { r ->
                        var line: String?
                        while (r.readLine().also { line = it } != null) {
                            val ln = line ?: continue
                            entry.logs.add(ln)
                            while (entry.logs.size > 100) entry.logs.removeAt(0)
                            if (entry.detectedPort == null) {
                                Regex("(?:127\\.0\\.0\\.1|localhost|0\\.0\\.0\\.0|port\\s+):?(\\d{2,5})")
                                    .find(ln)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { p ->
                                        if (p in 80..65535) entry.detectedPort = p
                                    }
                            }
                        }
                    }
                }
            }.apply {
                name = "EchooServerLog-$id"
                isDaemon = true
                start()
            }
            JSONObject()
                .put("ok", true)
                .put("id", id)
                .put("name", cleanName)
                .put("port", entry.detectedPort ?: 0)
                .put("url", entry.detectedPort?.let { "http://127.0.0.1:$it" } ?: "")
                .put("message", "Started background server $cleanName ($id)")
        } catch (e: Exception) {
            JSONObject().put("ok", false).put("message", e.message ?: "Failed to start server")
        }
    }

    fun stopBackgroundServer(id: String): JSONObject {
        val srv = servers.remove(id)
            ?: return JSONObject().put("ok", false).put("message", "Server not found: $id")
        runCatching { srv.process.destroyForcibly() }
        return JSONObject().put("ok", true).put("message", "Stopped ${srv.name}")
    }

    fun listBackgroundServersJson(): String {
        val arr = JSONArray()
        for ((_, srv) in servers.entries.sortedByDescending { it.value.startedAtMs }) {
            val alive = runCatching { srv.process.isAlive }.getOrDefault(false)
            arr.put(
                JSONObject()
                    .put("id", srv.id)
                    .put("name", srv.name)
                    .put("command", srv.command)
                    .put("cwd", srv.cwd)
                    .put("running", alive)
                    .put("port", srv.detectedPort ?: 0)
                    .put("url", srv.detectedPort?.let { "http://127.0.0.1:$it" } ?: "")
                    .put("logTail", srv.logs.takeLast(12).joinToString("\n"))
            )
        }
        return arr.toString()
    }

    fun stopAllServers() {
        servers.values.forEach { runCatching { it.process.destroyForcibly() } }
        servers.clear()
    }

    suspend fun exec(sessionId: String, rawCommand: String, timeoutSec: Long = 30L): JSONObject = withContext(Dispatchers.IO) {
        val cmd = rawCommand.trim()
        val wsRoot = currentWorkspaceRoot()
        val currentDir = getWorkingDir(sessionId)

        if (cmd.isEmpty()) {
            return@withContext resultJson(0, "", "", currentDir, wsRoot)
        }

        if (cmd == "cd" || cmd.startsWith("cd ")) {
            val targetArg = cmd.removePrefix("cd").trim()
            val targetDir = when {
                targetArg.isEmpty() || targetArg == "~" -> wsRoot
                targetArg.startsWith("~/") -> File(wsRoot, targetArg.removePrefix("~/"))
                targetArg.startsWith("/") -> File(targetArg)
                else -> File(currentDir, targetArg)
            }.canonicalFile

            return@withContext if (targetDir.exists() && targetDir.isDirectory && targetDir.canRead()) {
                sessionCwds[sessionId] = targetDir
                resultJson(0, "", "", targetDir, wsRoot)
            } else {
                resultJson(1, "", "cd: $targetArg: No such readable directory", currentDir, wsRoot)
            }
        }

        val shellBin = if (File("/system/bin/sh").exists()) "/system/bin/sh" else "sh"
        try {
            val pb = ProcessBuilder(shellBin, "-c", cmd).directory(currentDir)
            configureEnv(pb.environment(), wsRoot, currentDir)

            val process = pb.start()
            val stdoutFuture = StringBuilder()
            val stderrFuture = StringBuilder()

            val outThread = Thread {
                process.inputStream.bufferedReader().use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (stdoutFuture.length < 128_000) stdoutFuture.append(line).append('\n')
                    }
                }
            }
            val errThread = Thread {
                process.errorStream.bufferedReader().use { reader ->
                    var line: String?
                    while (reader.readLine().also { line = it } != null) {
                        if (stderrFuture.length < 64_000) stderrFuture.append(line).append('\n')
                    }
                }
            }
            outThread.start()
            errThread.start()

            val finished = process.waitFor(timeoutSec, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                outThread.join(500)
                errThread.join(500)
                return@withContext resultJson(124, stdoutFuture.toString(), "Command timed out after ${timeoutSec}s", currentDir, wsRoot)
            }
            outThread.join(1000)
            errThread.join(1000)
            resultJson(process.exitValue(), stdoutFuture.toString(), stderrFuture.toString(), currentDir, wsRoot)
        } catch (e: Exception) {
            resultJson(1, "", e.message ?: "Failed to execute shell command", currentDir, wsRoot)
        }
    }

    private fun resultJson(exitCode: Int, stdout: String, stderr: String, cwd: File, wsRoot: File): JSONObject {
        val relCwd = if (cwd.absolutePath == wsRoot.absolutePath) "~"
        else if (cwd.absolutePath.startsWith(wsRoot.absolutePath + "/")) "~/" + cwd.absolutePath.removePrefix(wsRoot.absolutePath + "/")
        else cwd.absolutePath

        return JSONObject()
            .put("exit_code", exitCode)
            .put("stdout", stdout.trimEnd('\n'))
            .put("stderr", stderr.trimEnd('\n'))
            .put("cwd", relCwd)
            .put("abs_cwd", cwd.absolutePath)
            .put("workspace_root", wsRoot.absolutePath)
            .put("using_public_storage", AndroidSystemHelper.hasAllFilesAccess(appContext))
    }
}
