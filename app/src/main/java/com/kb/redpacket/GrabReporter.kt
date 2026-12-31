package com.kb.redpacket

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.Toast
import androidx.core.app.NotificationCompat
import java.util.Locale

/** 领取结果系统提示：成功显示本次与总钱数，失败明确提示领取失败（仅本机）。 */
object GrabReporter {

    private const val CHANNEL_ID = "red_packet_grab_result"
    private const val HINT_CHANNEL_ID = "red_packet_conn_hint"
    private const val NOTIFICATION_ID = 2003
    private const val DIAG_ID = 2004
    private const val GUARD_MS = 900L
    @Volatile private var lastReportAt = 0L
    /** 最近一次领取结果文案，供 ADB 命令 status 读取。 */
    @Volatile var lastResultText = ""

    fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_ID) == null) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "红包领取结果",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "提示有红包已领取及总钱数，或领取失败"
                enableVibration(true)
            }
            nm.createNotificationChannel(ch)
        }
        if (nm.getNotificationChannel(HINT_CHANNEL_ID) == null) {
            val hint = NotificationChannel(
                HINT_CHANNEL_ID,
                "联通自检",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "测试联通时实时显示读到的微信通知，静默不响铃"
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
            nm.createNotificationChannel(hint)
        }
    }

    fun success(context: Context, amountCents: Int?, latencyMs: Int = -1) {
        FastState.lastSuccessAt = System.currentTimeMillis()
        val total = Prefs.addAmountCents(context, amountCents ?: 0)
        val text = buildString {
            append("有红包已领取")
            if (amountCents != null && amountCents > 0) append("，本次 ${yuan(amountCents.toLong())}")
            append("，总钱数 ${yuan(total)}")
            if (latencyMs >= 0) append("，耗时 ${latencyMs} ms")
        }
        lastResultText = text
        emit(context, "有红包已领取", text, force = true)
    }

    fun fail(context: Context, reason: String = "未领取到", latencyMs: Int = -1) {
        FastState.lastFailAt = System.currentTimeMillis()
        val text = buildString {
            append("有红包但领取失败（$reason）")
            if (latencyMs >= 0) append("，耗时 ${latencyMs} ms")
        }
        lastResultText = "领取失败：$text"
        emit(context, "领取失败", text)
    }

    /** 轻量读取提示：证明通知监听确实收到微信消息，走静默低优先级渠道，不响铃不抢占。 */
    fun hint(context: Context, text: String) {
        ensureChannel(context)
        val notification = NotificationCompat.Builder(context, HINT_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("联通自检")
            .setContentText(text.take(120))
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .build()
        try {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(DIAG_ID, notification)
        } catch (_: Exception) { }
    }

    private fun emit(context: Context, title: String, text: String, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastReportAt < GUARD_MS) return
        lastReportAt = now
        ensureChannel(context)

        val pi = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .build()
        try {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .notify(NOTIFICATION_ID, notification)
        } catch (_: Exception) { }
        runCatching {
            Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show()
        }
    }

    fun yuan(cents: Long): String = String.format(Locale.CHINA, "¥%.2f", cents / 100.0)
}
