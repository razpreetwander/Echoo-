package com.echoo.app.nativefeatures

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

object EchooCheckpointManager {
    private const val PREFS_NAME = "echoo_checkpoint_state"

    private fun checkpointFile(context: Context): File {
        val ws = AndroidSystemHelper.getDefaultWorkspaceDir(context)
        val dir = File(ws, ".echoo/checkpoints").apply { mkdirs() }
        return File(dir, "latest_checkpoint.json")
    }

    private fun toolLogFile(context: Context): File {
        val ws = AndroidSystemHelper.getDefaultWorkspaceDir(context)
        val dir = File(ws, ".echoo/checkpoints").apply { mkdirs() }
        return File(dir, "tool_logs.json")
    }

    fun recordToolExecution(
        context: Context,
        sessionId: String,
        computeMode: String,
        toolName: String,
        target: String,
        ok: Boolean,
        summary: String,
        durationMs: Long
    ) {
        runCatching {
            val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val existing = runCatching { JSONArray(sp.getString("toolLogs", "[]")) }.getOrNull() ?: JSONArray()
            val next = JSONArray()
            next.put(
                JSONObject()
                    .put("ts", System.currentTimeMillis())
                    .put("sessionId", sessionId)
                    .put("computeMode", computeMode)
                    .put("tool", toolName)
                    .put("target", target.take(120))
                    .put("ok", ok)
                    .put("durationMs", durationMs)
                    .put("summary", summary.take(280))
            )
            for (i in 0 until minOf(existing.length(), 49)) {
                next.put(existing.optJSONObject(i))
            }
            val raw = next.toString()
            sp.edit().putString("toolLogs", raw).apply()
            toolLogFile(context).writeText(next.toString(2))
        }
    }

    fun saveCheckpoint(
        context: Context,
        snapshotJson: String,
        syncToOracle: Boolean = false
    ): JSONObject {
        val incoming = runCatching { JSONObject(snapshotJson) }.getOrNull() ?: JSONObject()
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val prev = runCatching { JSONObject(sp.getString("checkpoint", "{}")) }.getOrNull() ?: JSONObject()

        val merged = JSONObject(prev.toString())
        val keys = incoming.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            merged.put(k, incoming.opt(k))
        }
        val cfg = RemoteMcpClient.loadConfig(context)
        merged.put("updatedAt", System.currentTimeMillis())
        merged.put("computeMode", cfg.normalizedMode)
        merged.put("workspacePath", AndroidSystemHelper.getDefaultWorkspaceDir(context).absolutePath)
        merged.put("recentToolLogs", runCatching { JSONArray(sp.getString("toolLogs", "[]")) }.getOrElse { JSONArray() })

        sp.edit().putString("checkpoint", merged.toString()).apply()
        runCatching { checkpointFile(context).writeText(merged.toString(2)) }

        var remoteResult: JSONObject? = null
        if (syncToOracle && cfg.mcpUrl.isNotBlank()) {
            remoteResult = RemoteMcpClient.syncStateToOracle(cfg.mcpUrl, cfg.mcpToken, merged)
        }
        return JSONObject()
            .put("ok", true)
            .put("updatedAt", merged.optLong("updatedAt"))
            .put("checkpointPath", checkpointFile(context).absolutePath)
            .put("remoteSynced", remoteResult?.optBoolean("ok", false) == true)
            .put("remoteMessage", remoteResult?.optString("message", "") ?: "")
            .put("checkpoint", merged)
    }

    fun loadCheckpoint(context: Context): JSONObject {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val fromSp = runCatching { JSONObject(sp.getString("checkpoint", "{}")) }.getOrNull()
        val fromDisk = runCatching {
            val f = checkpointFile(context)
            if (f.exists()) JSONObject(f.readText()) else null
        }.getOrNull()
        val base = when {
            fromDisk != null && fromDisk.optLong("updatedAt", 0L) > (fromSp?.optLong("updatedAt", 0L) ?: 0L) -> fromDisk
            fromSp != null -> fromSp
            else -> JSONObject()
        }
        val logs = runCatching { JSONArray(sp.getString("toolLogs", "[]")) }.getOrElse { JSONArray() }
        base.put("recentToolLogs", logs)
        base.put("checkpointPath", checkpointFile(context).absolutePath)
        return base
    }
}
