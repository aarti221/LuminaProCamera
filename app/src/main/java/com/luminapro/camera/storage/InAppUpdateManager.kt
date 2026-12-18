package com.luminapro.camera.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.luminapro.camera.model.AppUpdateReleaseInfo
import com.luminapro.camera.model.ReleaseKind
import com.luminapro.camera.model.UpdateChannel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

class InAppUpdateManager(private val context: Context) {

    /**
     * Checks an optional JSON release manifest URL for the active channel (stable / beta).
     * Expected JSON shape:
     * {
     *   "stable": { "versionName": "21.0.0", "versionCode": 21, "title": "...", "notes": "...", "apkUrl": "https://...", "size": "18.4 MB" },
     *   "beta":   { "versionName": "21.1.0-beta1", "versionCode": 22, "title": "...", "notes": "...", "apkUrl": "https://...", "size": "18.6 MB" }
     * }
     * If feedUrl is blank or unreachable, returns null cleanly with no crash.
     */
    suspend fun checkForUpdate(
        feedUrl: String,
        channel: UpdateChannel,
        currentVersionCode: Int
    ): AppUpdateReleaseInfo? = withContext(Dispatchers.IO) {
        val cleanUrl = feedUrl.trim()
        if (cleanUrl.isEmpty() || (!cleanUrl.startsWith("https://") && !cleanUrl.startsWith("http://"))) {
            return@withContext null
        }

        var conn: HttpURLConnection? = null
        try {
            conn = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 6000
                requestMethod = "GET"
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return@withContext null
            val raw = conn.inputStream.bufferedReader().use { it.readText() }
            val root = JSONObject(raw)

            val key = if (channel == UpdateChannel.BETA) "beta" else "stable"
            val obj = root.optJSONObject(key)
                ?: if (channel == UpdateChannel.BETA) root.optJSONObject("stable") else null
                ?: return@withContext null

            val remoteCode = obj.optInt("versionCode", 0)
            val apkUrl = obj.optString("apkUrl", "").trim()
            if (remoteCode <= currentVersionCode || apkUrl.isEmpty()) return@withContext null

            val kind = when (obj.optString("type", "").lowercase()) {
                "beta" -> ReleaseKind.BETA
                "stable" -> ReleaseKind.STABLE
                else -> if (channel == UpdateChannel.BETA) ReleaseKind.BETA else ReleaseKind.STABLE
            }

            AppUpdateReleaseInfo(
                versionName = obj.optString("versionName", "Next Release").trim(),
                versionCode = remoteCode,
                releaseKind = kind,
                channel = channel,
                title = obj.optString("title", "Lumina Pro Camera Update").trim(),
                changelog = obj.optString("notes", "Performance improvements and bug fixes.").trim(),
                apkUrl = apkUrl,
                sizeLabel = obj.optString("size", "").trim()
            )
        } catch (_: Exception) {
            null
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }

    /**
     * Downloads APK directly inside the app cache and triggers Android package installer.
     */
    suspend fun downloadAndInstallApk(
        release: AppUpdateReleaseInfo,
        onProgress: (Float) -> Unit,
        onStatus: (String) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            withContext(Dispatchers.Main) {
                onStatus("Allow 'Install unknown apps' for Lumina Pro, then tap Update again.")
                try {
                    val intent = Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}")
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(intent)
                } catch (_: Exception) {
                }
            }
            return@withContext false
        }

        val dir = File(context.cacheDir, "ota_updates").apply { mkdirs() }
        val apkFile = File(dir, "LuminaPro_${release.versionName.replace("[^A-Za-z0-9._-]".toRegex(), "_")}.apk")
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(release.apkUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 8000
                readTimeout = 20000
                instanceFollowRedirects = true
            }
            if (conn.responseCode !in 200..299) {
                withContext(Dispatchers.Main) { onStatus("Download failed (HTTP ${conn.responseCode})") }
                return@withContext false
            }

            val totalBytes = conn.contentLengthLong
            var downloaded = 0L
            conn.inputStream.use { input ->
                FileOutputStream(apkFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        downloaded += n
                        if (totalBytes > 0L) {
                            val frac = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            withContext(Dispatchers.Main) { onProgress(frac) }
                        }
                    }
                    output.flush()
                }
            }

            if (!apkFile.exists() || apkFile.length() < 10_000L) {
                withContext(Dispatchers.Main) { onStatus("Downloaded package invalid") }
                return@withContext false
            }

            val authority = "${context.packageName}.fileprovider"
            val apkUri: Uri = try {
                FileProvider.getUriForFile(context, authority, apkFile)
            } catch (_: Exception) {
                Uri.fromFile(apkFile)
            }

            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            withContext(Dispatchers.Main) {
                onProgress(1f)
                context.startActivity(installIntent)
            }
            true
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { onStatus("Update error: ${e.message ?: "failed"}") }
            false
        } finally {
            try { conn?.disconnect() } catch (_: Exception) {}
        }
    }
}
