package com.echoo.app.nativefeatures

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Sandboxed local Android shell runner inside Echoo's own app storage (`filesDir/workspace`).
 * Zero Termux conflict or root requirement.
 */
class LocalShellRunner(context: Context) {

    private val appContext = context.applicationContext
    private val workspaceRoot = File(appContext.filesDir, "workspace").apply { mkdirs() }
    private val sessionCwds = ConcurrentHashMap<String, File>()

    fun getWorkingDir(sessionId: String): File {
        val dir = sessionCwds[sessionId]
        return if (dir != null && dir.exists() && dir.isDirectory) dir else workspaceRoot
    }

    suspend fun exec(sessionId: String, rawCommand: String, timeoutSec: Long = 30L): JSONObject = withContext(Dispatchers.IO) {
        val cmd = rawCommand.trim()
        val currentDir = getWorkingDir(sessionId)

        if (cmd.isEmpty()) {
            return@withContext resultJson(0, "", "", currentDir)
        }

        // Handle pure `cd` or `pwd` cleanly with persistent session directory
        if (cmd == "cd" || cmd.startsWith("cd ")) {
            val targetArg = cmd.removePrefix("cd").trim()
            val targetDir = when {
                targetArg.isEmpty() || targetArg == "~" -> workspaceRoot
                targetArg.startsWith("~/") -> File(workspaceRoot, targetArg.removePrefix("~/"))
                targetArg.startsWith("/") -> File(targetArg)
                else -> File(currentDir, targetArg)
            }.canonicalFile

            return@withContext if (targetDir.exists() && targetDir.isDirectory && targetDir.canRead()) {
                sessionCwds[sessionId] = targetDir
                resultJson(0, "", "", targetDir)
            } else {
                resultJson(1, "", "cd: $targetArg: No such readable directory", currentDir)
            }
        }

        val shellBin = if (File("/system/bin/sh").exists()) "/system/bin/sh" else "sh"
        try {
            val pb = ProcessBuilder(shellBin, "-c", cmd).directory(currentDir)
            val env = pb.environment()
            env["HOME"] = workspaceRoot.absolutePath
            env["PWD"] = currentDir.absolutePath
            env["TMPDIR"] = appContext.cacheDir.absolutePath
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
                return@withContext resultJson(124, stdoutFuture.toString(), "Command timed out after ${timeoutSec}s", currentDir)
            }
            outThread.join(1000)
            errThread.join(1000)
            resultJson(process.exitValue(), stdoutFuture.toString(), stderrFuture.toString(), currentDir)
        } catch (e: Exception) {
            resultJson(1, "", e.message ?: "Failed to execute shell command", currentDir)
        }
    }

    private fun resultJson(exitCode: Int, stdout: String, stderr: String, cwd: File): JSONObject {
        val relCwd = if (cwd.absolutePath == workspaceRoot.absolutePath) "~"
        else if (cwd.absolutePath.startsWith(workspaceRoot.absolutePath + "/")) "~/" + cwd.absolutePath.removePrefix(workspaceRoot.absolutePath + "/")
        else cwd.absolutePath

        return JSONObject()
            .put("exit_code", exitCode)
            .put("stdout", stdout.trimEnd('\n'))
            .put("stderr", stderr.trimEnd('\n'))
            .put("cwd", relCwd)
            .put("abs_cwd", cwd.absolutePath)
    }
}
