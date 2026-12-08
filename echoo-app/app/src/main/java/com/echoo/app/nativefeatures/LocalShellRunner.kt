package com.echoo.app.nativefeatures

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Sandboxed local Android shell runner operating in `/sdcard/Echoo` when All-Files Storage
 * is granted (or `filesDir/workspace/Echoo` until then). Zero Termux conflict or root required.
 */
class LocalShellRunner(context: Context) {

    private val appContext = context.applicationContext
    private val sessionCwds = ConcurrentHashMap<String, File>()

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
            val env = pb.environment()
            val localBin = File(appContext.filesDir, "bin").apply { mkdirs() }.absolutePath
            val sysPath = System.getenv("PATH") ?: "/system/bin:/system/xbin:/vendor/bin"
            env["HOME"] = wsRoot.absolutePath
            env["ECHOO_WORKSPACE"] = wsRoot.absolutePath
            env["ECHOO_PUBLIC_DIR"] = AndroidSystemHelper.getPublicEchooDir().absolutePath
            env["PWD"] = currentDir.absolutePath
            env["TMPDIR"] = appContext.cacheDir.absolutePath
            env["PATH"] = "$localBin:$sysPath"
            env["TERM"] = "xterm-256color"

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
