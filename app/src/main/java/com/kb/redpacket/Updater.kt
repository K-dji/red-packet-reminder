package com.kb.redpacket

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 新版本自动更新：独立后台线程异步检查，超时即放弃，绝不参与通知/点击链路。
 * 版本清单托管在 https://k-dji.github.io/packet/version.json
 */
object Updater {

    private val MANIFEST_URL = when (BuildConfig.FLAVOR) {
        "legacy" -> "https://k-dji.github.io/packet/version-legacy.json"
        "sound" -> "https://k-dji.github.io/packet/version-sound.json"
        else -> "https://k-dji.github.io/packet/version.json"
    }
    private const val PREFS_NAME = "red_packet_updater"
    private const val KEY_LAST_CHECK = "last_check_ms"
    private const val CHECK_INTERVAL_MS = 6 * 60 * 60 * 1000L
    private const val CONNECT_TIMEOUT_MS = 1500
    private const val READ_TIMEOUT_MS = 3000
    private val checking = AtomicBoolean(false)
    private val mainHandler = Handler(Looper.getMainLooper())

    private data class Release(val code: Int, val name: String, val apk: String, val notes: String)

    fun checkAsync(context: Context, manual: Boolean = false, activity: Activity? = null) {
        if (!checking.compareAndSet(false, true)) return
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!manual && now - sp.getLong(KEY_LAST_CHECK, 0L) < CHECK_INTERVAL_MS) {
            checking.set(false)
            return
        }
        sp.edit().putLong(KEY_LAST_CHECK, now).apply()

        Thread({
            try {
                val release = fetchRelease() ?: return@Thread
                if (release.code <= BuildConfig.VERSION_CODE) return@Thread
                val apk = download(context, release.apk) ?: return@Thread
                mainHandler.post { prompt(activity ?: context, release, apk) }
            } catch (_: Exception) {
                // 离线/弱网静默忽略，不影响抢红包
            } finally {
                checking.set(false)
            }
        }, "kb-updater").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
    }

    private fun fetchRelease(): Release? {
        val conn = URL(MANIFEST_URL).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.requestMethod = "GET"
        conn.setRequestProperty("Accept", "application/json")
        conn.inputStream.use { stream ->
            val text = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
            val j = JSONObject(text)
            return Release(
                code = j.optInt("versionCode", 0),
                name = j.optString("versionName", ""),
                apk = j.optString("apk", ""),
                notes = j.optString("notes", "")
            )
        }
    }

    private fun download(context: Context, url: String): File? {
        if (!url.startsWith("https://")) return null
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.instanceFollowRedirects = true
        val out = File(context.cacheDir, "update.apk")
        conn.inputStream.use { input ->
            out.outputStream().use { output -> input.copyTo(output) }
        }
        return if (out.length() > 100_000L) out else null
    }

    private fun prompt(context: Context, release: Release, apk: File) {
        if (context !is Activity) {
            android.widget.Toast.makeText(
                context.applicationContext,
                "发现新版本 ${release.name}，打开应用即可更新",
                android.widget.Toast.LENGTH_LONG
            ).show()
            return
        }
        if (context.isFinishing) return
        AlertDialog.Builder(context)
            .setTitle("发现新版本 ${release.name}")
            .setMessage(release.notes.ifEmpty { "已下载完成，是否立即安装？" })
            .setPositiveButton("立即安装") { _, _ -> install(context, apk) }
            .setNegativeButton("稍后", null)
            .show()
    }

    private fun install(context: Context, apk: File) {
        if (Build.VERSION.SDK_INT >= 26 &&
            !context.applicationContext.packageManager.canRequestPackageInstalls()
        ) {
            context.startActivity(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                android.net.Uri.parse("package:${context.packageName}")))
            return
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apk
        )
        val intent = Intent(Intent.ACTION_VIEW, uri).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }
}
