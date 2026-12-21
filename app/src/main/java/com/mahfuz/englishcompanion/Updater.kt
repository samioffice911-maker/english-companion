package com.mahfuz.englishcompanion

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * In-app updates: checks GitHub for a newer APK, downloads it, then asks Android to install it.
 * (Android always shows one "Install / Update" confirmation for apps that aren't from the Play Store.)
 */
object Updater {
    private const val LATEST = "https://api.github.com/repos/samioffice911-maker/english-companion/releases/latest"
    private val main = Handler(Looper.getMainLooper())

    var availableName by mutableStateOf("")       // e.g. "v0.4.12", empty = no update
        private set
    var downloading by mutableStateOf(false)
        private set
    var progress by mutableFloatStateOf(0f)
        private set
    var message by mutableStateOf("")
        private set

    private var apkUrl = ""
    private var lastCheck = 0L

    @Suppress("DEPRECATION")
    fun installedCode(ctx: Context): Long = try {
        val pi = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
        if (Build.VERSION.SDK_INT >= 28) pi.longVersionCode else pi.versionCode.toLong()
    } catch (e: Exception) { 0L }

    /** Check GitHub (at most every 3 hours unless [force]). Runs in the background. */
    fun check(ctx: Context, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastCheck < 3 * 3600_000L) return
        lastCheck = now
        val app = ctx.applicationContext
        if (force) main.post { message = "Checking…" }
        Thread {
            try {
                val conn = URL(LATEST).openConnection() as HttpURLConnection
                conn.connectTimeout = 10000; conn.readTimeout = 15000
                conn.setRequestProperty("Accept", "application/vnd.github+json")
                val text = conn.inputStream.bufferedReader().use { it.readText() }
                conn.disconnect()
                val j = JSONObject(text)
                val tag = j.optString("tag_name")                 // "v0.4.12"
                val code = tag.substringAfterLast('.').toLongOrNull() ?: 0L   // build number = versionCode
                var url = ""
                val assets = j.optJSONArray("assets")
                if (assets != null) for (i in 0 until assets.length()) {
                    val a = assets.getJSONObject(i)
                    if (a.optString("name").endsWith(".apk")) url = a.optString("browser_download_url")
                }
                val mine = installedCode(app)
                DebugLog.event("update_check", "latest" to tag, "installed" to mine)
                main.post {
                    if (code > mine && url.isNotEmpty()) {
                        apkUrl = url; availableName = tag
                        message = ""
                    } else {
                        availableName = ""
                        if (force) message = "You have the newest version."
                    }
                }
            } catch (e: Exception) {
                if (force) main.post { message = "Couldn't check for updates (no internet?)." }
            }
        }.start()
    }

    /** Download the new APK and open Android's installer. */
    fun downloadAndInstall(ctx: Context) {
        if (downloading || apkUrl.isEmpty()) return
        // Android needs a one-time permission: "Install unknown apps" for this app
        if (Build.VERSION.SDK_INT >= 26 && !ctx.packageManager.canRequestPackageInstalls()) {
            message = "Allow \"Install unknown apps\" for English Companion, then tap Update again."
            ctx.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        downloading = true; progress = 0f; message = "Downloading update…"
        val app = ctx.applicationContext
        Thread {
            try {
                val dir = File(app.cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, "EnglishCompanion-update.apk")
                var conn = URL(apkUrl).openConnection() as HttpURLConnection
                conn.instanceFollowRedirects = true
                conn.connectTimeout = 15000; conn.readTimeout = 30000
                // GitHub sends a redirect to its file server
                var hops = 0
                while (conn.responseCode in 300..399 && hops++ < 5) {
                    val next = conn.getHeaderField("Location"); conn.disconnect()
                    conn = URL(next).openConnection() as HttpURLConnection
                    conn.connectTimeout = 15000; conn.readTimeout = 30000
                }
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    FileOutputStream(file).use { out ->
                        val buf = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf); if (n < 0) break
                            out.write(buf, 0, n); done += n
                            if (total > 0) { val p = done.toFloat() / total; main.post { progress = p } }
                        }
                    }
                }
                conn.disconnect()
                DebugLog.event("update_downloaded", "bytes" to file.length())
                main.post {
                    downloading = false; message = ""
                    val uri = FileProvider.getUriForFile(app, app.packageName + ".files", file)
                    app.startActivity(
                        Intent(Intent.ACTION_VIEW)
                            .setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                }
            } catch (e: Exception) {
                DebugLog.event("error", "type" to "update_download", "msg" to e.message)
                main.post { downloading = false; message = "Download failed. Check your internet and try again." }
            }
        }.start()
    }
}
