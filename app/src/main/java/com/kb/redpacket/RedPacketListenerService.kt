package com.kb.redpacket

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/**
 * 监听本机通知（系统正规 API：NotificationListenerService）。
 * 命中微信红包通知后立即用 contentIntent 秒跳聊天页（与无障碍服务共享去重），
 * 未开启自动领取或跳转失败则发出全屏 + 循环响铃 + 震动提醒。
 */
class RedPacketListenerService : NotificationListenerService() {

    companion object {
        private const val WECHAT_PACKAGE = "com.tencent.mm"
        private val KEYWORDS = listOf("微信红包", "[微信红包]", "红包")
        @Volatile var connected = false
        @Volatile var receivedWechat = 0
        @Volatile var lastPostInfo = ""

        /** 授权后主动请求系统重绑监听服务，避免必须强杀重开 App 才 connected。 */
        fun tryRebind(context: Context) {
            if (connected) return
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return
            if (!AlertSender.isListenerEnabled(context)) return
            try {
                NotificationListenerService.requestRebind(
                    ComponentName(context.applicationContext, RedPacketListenerService::class.java)
                )
            } catch (_: Exception) { }
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected = true
        GrabReporter.ensureChannel(this)
        GrabReporter.hint(this, "通知监听已连接，可正常读取微信消息")
    }

    override fun onListenerDisconnected() {
        connected = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != WECHAT_PACKAGE) return

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: ""
        val combined = "$title $text $bigText"
        val isRed = KEYWORDS.any { combined.contains(it, ignoreCase = true) }
        receivedWechat++
        lastPostInfo = "${title.ifEmpty { "未知会话" }}｜${(text.ifEmpty { bigText }).take(30)}"
        if (Prefs.liveLog(this)) {
            LiveLog.add(this, title.ifEmpty { "未知会话" }, text.ifEmpty { bigText }, isRed)
        }
        if (Prefs.readHint(this)) {
            GrabReporter.hint(this, "已读到微信通知：$lastPostInfo")
        }

        if (!isRed) return

        if (BuildConfig.FLAVOR == "sound") {
            if (Prefs.alert(this)) {
                Prefs.incrementGrab(this)
                AlertSender.alert(this, "$title：$text")
            }
            return
        }

        val intent = sbn.notification.contentIntent
        if (Prefs.autoGrab(this) && Prefs.autoOpen(this) &&
            RedPacketGrabService.isRunning && intent != null
        ) {
            // 600ms 内已被无障碍通道秒跳，直接结束，不再重复跳转或响铃
            if (!FastState.tryClaimJump()) return
            try {
                intent.send()
                // 只有真正发起自动领取才挂失败兜底；3.2s 内无障碍未回报成功才提示领取失败
                val seenAt = System.currentTimeMillis()
                Handler(Looper.getMainLooper()).postDelayed({
                    if (FastState.lastSuccessAt < seenAt && FastState.lastFailAt < seenAt) {
                        GrabReporter.fail(this, "未检测到领取成功")
                    }
                }, 3200L)
                return
            } catch (_: Exception) {
                // 跳转受限时退回响铃提醒
            }
        }

        if (Prefs.alert(this)) AlertSender.alert(this, "$title：$text")
    }
}
