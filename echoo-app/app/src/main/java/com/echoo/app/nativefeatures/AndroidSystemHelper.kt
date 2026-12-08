package com.echoo.app.nativefeatures

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.echoo.app.MainActivity
import com.echoo.app.R
import org.json.JSONObject
import java.io.File

object AndroidSystemHelper {

    private const val CHANNEL_ID = "echoo_updates"
    private const val CHANNEL_NAME = "Echoo Assistant"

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
        val appUsedBytes = folderSize(context.filesDir) + folderSize(context.cacheDir)
        val stat = runCatching { StatFs(context.filesDir.absolutePath) }.getOrNull()
        val availBytes = stat?.availableBytes ?: 0L
        val totalBytes = stat?.totalBytes ?: 0L
        return JSONObject()
            .put("appUsedMb", String.format(java.util.Locale.US, "%.2f", appUsedBytes / 1048576.0))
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
        return JSONObject()
            .put("mic", mic)
            .put("camera", cam)
            .put("notifications", notif)
            .put("workspacePath", File(context.filesDir, "workspace").absolutePath)
            .toString()
    }

    private fun folderSize(file: File?): Long {
        if (file == null || !file.exists()) return 0L
        if (file.isFile) return file.length()
        return file.listFiles()?.sumOf { folderSize(it) } ?: 0L
    }
}
