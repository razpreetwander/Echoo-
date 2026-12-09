package com.echoo.app.nativefeatures

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import android.provider.Settings
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.echoo.app.MainActivity
import com.echoo.app.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

object AndroidSystemHelper {

    private const val CHANNEL_ID = "echoo_updates"
    private const val CHANNEL_NAME = "Echoo Assistant"

    fun hasAllFilesAccess(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun hasInstallPackages(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { context.packageManager.canRequestPackageInstalls() }.getOrDefault(false)
        } else {
            true
        }
    }

    fun isAccessibilityEnabled(context: Context): Boolean {
        return runCatching {
            Settings.Secure.getInt(context.contentResolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
                !Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).isNullOrBlank()
        }.getOrDefault(false)
    }

    fun getPublicEchooDir(): File = File(Environment.getExternalStorageDirectory(), "Echoo")

    /**
     * Returns `/sdcard/Echoo` when All-Files Storage access is granted and writable,
     * falling back cleanly to `filesDir/workspace/Echoo` until storage access is enabled.
     */
    fun getDefaultWorkspaceDir(context: Context): File {
        if (hasAllFilesAccess(context)) {
            val publicDir = getPublicEchooDir()
            runCatching {
                if (!publicDir.exists()) publicDir.mkdirs()
                File(publicDir, "projects").mkdirs()
                File(publicDir, "github").mkdirs()
            }
            if (publicDir.exists() && publicDir.isDirectory && publicDir.canWrite()) {
                return publicDir
            }
        }
        return File(context.filesDir, "workspace/Echoo").apply { mkdirs() }
    }

    fun resolveWorkspaceDir(
        context: Context,
        projectId: String? = null,
        projectName: String? = null,
        isGitHub: Boolean = false
    ): File {
        val base = getDefaultWorkspaceDir(context)
        if (projectId.isNullOrBlank() || projectId == "default") {
            return base
        }
        val safe = (projectName ?: projectId)
            .replace(Regex("[^a-zA-Z0-9._-]+"), "-")
            .trim('-')
            .take(48)
            .ifBlank { "project" }
        val sub = if (isGitHub) "github/$safe" else "projects/$safe"
        return File(base, sub).apply { mkdirs() }
    }

    fun showNotification(context: Context, title: String, body: String, id: Int = 1001): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Echoo replies, tasks, and scheduled automations"
            }
            nm.createNotificationChannel(channel)
        }
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pi = PendingIntent.getActivity(
            context,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title.ifBlank { "Echoo" })
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()
        nm.notify(id, notification)
        return true
    }

    fun shareText(context: Context, title: String, text: String) {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, title.ifBlank { "Echoo" })
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(sendIntent, "Share via").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(chooser)
    }

    fun guessMimeType(name: String): String {
        val lower = name.lowercase(Locale.US)
        return when {
            lower.endsWith(".apk") -> "application/vnd.android.package-archive"
            lower.endsWith(".html") || lower.endsWith(".htm") -> "text/html"
            lower.endsWith(".json") -> "application/json"
            lower.endsWith(".svg") -> "image/svg+xml"
            lower.endsWith(".pdf") -> "application/pdf"
            lower.endsWith(".zip") -> "application/zip"
            lower.endsWith(".png") -> "image/png"
            lower.endsWith(".jpg") || lower.endsWith(".jpeg") -> "image/jpeg"
            lower.endsWith(".webp") -> "image/webp"
            lower.endsWith(".mp3") -> "audio/mpeg"
            lower.endsWith(".mp4") -> "video/mp4"
            lower.endsWith(".js") || lower.endsWith(".mjs") || lower.endsWith(".ts") ||
                lower.endsWith(".css") || lower.endsWith(".kt") || lower.endsWith(".java") ||
                lower.endsWith(".py") || lower.endsWith(".sh") || lower.endsWith(".md") ||
                lower.endsWith(".txt") || lower.endsWith(".xml") || lower.endsWith(".log") ||
                lower.endsWith(".yaml") || lower.endsWith(".yml") -> "text/plain"
            else -> {
                val ext = lower.substringAfterLast('.', "")
                MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "*/*"
            }
        }
    }

    fun uriForFile(context: Context, file: File): Uri? {
        val authority = "${context.packageName}.fileprovider"
        return runCatching {
            FileProvider.getUriForFile(context, authority, file)
        }.getOrElse {
            runCatching {
                val mirrorDir = File(context.cacheDir, "shared_open").apply { mkdirs() }
                val mirror = File(mirrorDir, file.name)
                file.copyTo(mirror, overwrite = true)
                FileProvider.getUriForFile(context, authority, mirror)
            }.getOrNull()
        }
    }

    fun openFileWithSystem(context: Context, path: String): JSONObject {
        val file = resolveExistingFile(context, path)
            ?: return JSONObject().put("ok", false).put("message", "File not found: $path")
        if (file.isDirectory) {
            return JSONObject().put("ok", false).put("message", "Path is a folder, not a file")
        }
        val uri = uriForFile(context, file)
            ?: return JSONObject().put("ok", false).put("message", "Could not create shareable URI for ${file.name}")

        if (file.name.endsWith(".apk", ignoreCase = true)) {
            if (!hasInstallPackages(context)) {
                return JSONObject()
                    .put("ok", false)
                    .put("needsPermission", "install_apk")
                    .put("message", "Allow 'Install unknown apps' permission for Echoo to install ${file.name}")
            }
            return runCatching {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(uri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
                JSONObject().put("ok", true).put("message", "Opening APK installer for ${file.name}")
            }.getOrElse { e ->
                JSONObject().put("ok", false).put("message", e.message ?: "Failed to launch installer")
            }
        }

        val mime = guessMimeType(file.name)
        return runCatching {
            val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(uri, mime)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val chooser = Intent.createChooser(viewIntent, "Open ${file.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            JSONObject().put("ok", true).put("message", "Opened ${file.name}")
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("message", e.message ?: "No compatible app found to open ${file.name}")
        }
    }

    fun shareFile(context: Context, path: String): JSONObject {
        val file = resolveExistingFile(context, path)
            ?: return JSONObject().put("ok", false).put("message", "File not found: $path")
        val uri = uriForFile(context, file)
            ?: return JSONObject().put("ok", false).put("message", "Failed creating FileProvider URI")
        return runCatching {
            val mime = guessMimeType(file.name)
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = mime
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, file.name)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(intent, "Share ${file.name}").apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
            JSONObject().put("ok", true).put("message", "Sharing ${file.name}")
        }.getOrElse { e ->
            JSONObject().put("ok", false).put("message", e.message ?: "Share failed")
        }
    }

    fun copyFileToDownloads(context: Context, path: String): JSONObject {
        val file = resolveExistingFile(context, path)
            ?: return JSONObject().put("ok", false).put("message", "File not found: $path")
        if (file.isDirectory) return JSONObject().put("ok", false).put("message", "Cannot copy folder directly")
        if (file.length() > 80_000_000L) return JSONObject().put("ok", false).put("message", "File too large (>80 MB)")
        val saved = runCatching {
            saveBytesToDownloads(context, file.name, guessMimeType(file.name), file.readBytes())
        }.getOrNull()
        return if (!saved.isNullOrBlank()) {
            JSONObject().put("ok", true).put("path", saved).put("message", "Saved to $saved")
        } else {
            JSONObject().put("ok", false).put("message", "Failed copying ${file.name} to Downloads")
        }
    }

    fun resolveExistingFile(context: Context, rawPath: String): File? {
        val cleaned = rawPath.trim().removePrefix("file://")
        if (cleaned.isBlank()) return null
        val direct = File(cleaned)
        if (direct.isAbsolute && direct.exists()) return direct
        val inDefault = File(getDefaultWorkspaceDir(context), cleaned.trimStart('/'))
        if (inDefault.exists()) return inDefault
        val inPrivate = File(File(context.filesDir, "workspace"), cleaned.trimStart('/'))
        if (inPrivate.exists()) return inPrivate
        val inDownloads = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), cleaned.trimStart('/'))
        if (inDownloads.exists()) return inDownloads
        return null
    }

    fun listDirectoryJson(context: Context, rawPath: String?): String {
        val base = getDefaultWorkspaceDir(context)
        val dir = if (rawPath.isNullOrBlank() || rawPath == "~") {
            base
        } else {
            val cleaned = rawPath.trim().removePrefix("file://")
            val f = if (cleaned.startsWith("/")) File(cleaned) else File(base, cleaned)
            f
        }
        val obj = JSONObject()
            .put("path", dir.absolutePath)
            .put("defaultPath", base.absolutePath)
            .put("publicEchooPath", getPublicEchooDir().absolutePath)
            .put("usingPublicFolder", hasAllFilesAccess(context))
            .put("exists", dir.exists() && dir.isDirectory)
        val items = JSONArray()
        if (dir.exists() && dir.isDirectory && dir.canRead()) {
            val children = (dir.listFiles()?.toList() ?: emptyList())
                .sortedWith(compareBy<File> { !it.isDirectory }.thenBy { it.name.lowercase(Locale.US) })
                .take(250)
            for (child in children) {
                items.put(
                    JSONObject()
                        .put("name", child.name)
                        .put("path", child.absolutePath)
                        .put("isDir", child.isDirectory)
                        .put("size", if (child.isFile) child.length() else 0L)
                        .put("modifiedMs", child.lastModified())
                )
            }
        }
        obj.put("entries", items)
        return obj.toString()
    }

    fun readFileSnippet(context: Context, rawPath: String, maxBytes: Int = 250_000): JSONObject {
        val file = resolveExistingFile(context, rawPath)
            ?: return JSONObject().put("ok", false).put("message", "File not found: $rawPath")
        if (file.isDirectory) return JSONObject().put("ok", false).put("message", "Path is a directory")
        val isText = guessMimeType(file.name).startsWith("text/") ||
            guessMimeType(file.name) == "application/json" ||
            file.name.endsWith(".md", true) ||
            file.name.endsWith(".kt", true) ||
            file.name.endsWith(".py", true) ||
            file.name.endsWith(".js", true) ||
            file.name.endsWith(".html", true) ||
            file.name.endsWith(".css", true) ||
            file.name.endsWith(".xml", true) ||
            file.name.endsWith(".sh", true) ||
            file.name.endsWith(".gradle", true) ||
            file.name.endsWith(".kts", true)
        return JSONObject()
            .put("ok", true)
            .put("name", file.name)
            .put("path", file.absolutePath)
            .put("size", file.length())
            .put("mime", guessMimeType(file.name))
            .put("isText", isText)
            .put("content", if (isText && file.length() <= maxBytes) runCatching { file.readText(Charsets.UTF_8) }.getOrDefault("") else "")
    }

    fun openAllFilesAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = runCatching {
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }.getOrElse {
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }.onFailure {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    fun openInstallPackagesSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    fun openNotificationSettings(context: Context) {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        runCatching { context.startActivity(intent) }
    }

    fun probeDeviceToolsJson(context: Context): String {
        val candidates = listOf(
            "sh" to "POSIX shell interpreter",
            "toybox" to "Android core CLI suite (ls, cp, mv, rm, grep, sed, tar)",
            "busybox" to "Extended Unix CLI utilities",
            "curl" to "HTTP/HTTPS transfer & REST testing",
            "git" to "Git version control",
            "python3" to "Python 3 runtime",
            "node" to "Node.js JavaScript runtime",
            "sqlite3" to "SQLite database CLI",
            "am" to "Android Activity Manager CLI",
            "pm" to "Android Package Manager CLI",
            "getprop" to "Android device properties reader",
            "unzip" to "ZIP archive extractor"
        )
        val searchDirs = (System.getenv("PATH")?.split(':') ?: emptyList()) +
            listOf("/system/bin", "/system/xbin", "/vendor/bin", File(context.filesDir, "bin").absolutePath)
        val arr = JSONArray()
        for ((bin, desc) in candidates) {
            var foundPath = ""
            for (dir in searchDirs) {
                if (dir.isBlank()) continue
                val f = File(dir, bin)
                if (f.exists() && f.canExecute()) {
                    foundPath = f.absolutePath
                    break
                }
            }
            arr.put(
                JSONObject()
                    .put("name", bin)
                    .put("available", foundPath.isNotEmpty())
                    .put("path", foundPath)
                    .put("desc", desc)
            )
        }
        return arr.toString()
    }

    fun saveBytesToDownloads(context: Context, filename: String, mimeType: String, bytes: ByteArray): String? {
        val safeName = filename.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "echoo-file.txt" }
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, safeName)
                    put(MediaStore.Downloads.MIME_TYPE, mimeType.ifBlank { "application/octet-stream" })
                    put(MediaStore.Downloads.RELATIVE_PATH, "${Environment.DIRECTORY_DOWNLOADS}/Echoo")
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
                resolver.openOutputStream(uri)?.use { it.write(bytes) }
                "Downloads/Echoo/$safeName"
            } else {
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "Echoo")
                dir.mkdirs()
                val out = File(dir, safeName)
                out.writeBytes(bytes)
                out.absolutePath
            }
        } catch (_: Exception) {
            null
        }
    }

    fun saveBase64ToDownloads(context: Context, filename: String, mimeType: String, base64: String): String? {
        val pure = base64.substringAfter("base64,", base64)
        val decoded = runCatching { Base64.decode(pure, Base64.DEFAULT) }.getOrNull() ?: return null
        return saveBytesToDownloads(context, filename, mimeType, decoded)
    }

    fun getStorageInfoJson(context: Context): String {
        val wsDir = getDefaultWorkspaceDir(context)
        val appUsedBytes = folderSize(context.filesDir) + folderSize(context.cacheDir)
        val echooBytes = folderSize(wsDir)
        val stat = runCatching { StatFs(wsDir.absolutePath) }.getOrNull()
        val availBytes = stat?.availableBytes ?: 0L
        val totalBytes = stat?.totalBytes ?: 0L
        return JSONObject()
            .put("appUsedMb", String.format(Locale.US, "%.2f", appUsedBytes / 1048576.0))
            .put("echooFolderMb", String.format(Locale.US, "%.2f", echooBytes / 1048576.0))
            .put("workspacePath", wsDir.absolutePath)
            .put("publicEchooPath", getPublicEchooDir().absolutePath)
            .put("usingPublicFolder", hasAllFilesAccess(context))
            .put("deviceAvailMb", (availBytes / 1048576L))
            .put("deviceTotalMb", (totalBytes / 1048576L))
            .toString()
    }

    fun getPermissionsStatusJson(context: Context): String {
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val cam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val storage = hasAllFilesAccess(context)
        val installApk = hasInstallPackages(context)
        val acc = isAccessibilityEnabled(context)
        val ws = getDefaultWorkspaceDir(context)
        return JSONObject()
            .put("mic", mic)
            .put("camera", cam)
            .put("notifications", notif)
            .put("storage", storage)
            .put("installApk", installApk)
            .put("accessibility", acc)
            .put("workspacePath", ws.absolutePath)
            .put("publicEchooPath", getPublicEchooDir().absolutePath)
            .put("usingPublicFolder", storage && ws.absolutePath == getPublicEchooDir().absolutePath)
            .toString()
    }

    fun vibrateAlert(context: Context, style: String = "needs_you") {
        runCatching {
            val timings = if (style == "done") {
                longArrayOf(0L, 45L)
            } else {
                // Two short buzzes like AntiGem 2.0.8 "needs you" haptic alert
                longArrayOf(0L, 65L, 70L, 65L)
            }
            val vib: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vib != null && vib.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vib.vibrate(VibrationEffect.createWaveform(timings, -1))
                } else {
                    @Suppress("DEPRECATION")
                    vib.vibrate(timings, -1)
                }
            }
        }
    }

    private fun folderSize(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { folderSize(it) } ?: 0L
    }
}
