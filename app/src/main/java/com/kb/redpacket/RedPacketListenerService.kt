package com.kb.redpacket

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.app.Notification

/**
 * 监听本机通知（系统正规 API：NotificationListenerService），
 * 当微信的通知内容里出现「红包」关键词时，立即全屏+响铃+震动提醒。
 *
 * 注意：本服务只做提醒，绝不模拟点击、绝不操作微信界面。
 */
class RedPacketListenerService : NotificationListenerService() {

    companion object {
        private const val WECHAT_PACKAGE = "com.tencent.mm"
        // 命中任意一个关键词即触发提醒
        private val KEYWORDS = listOf("微信红包", "[微信红包]", "红包")
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.packageName != WECHAT_PACKAGE) return

        val extras = sbn.notification.extras
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: ""
        val combined = "$title $text $bigText"

        val hit = KEYWORDS.any { combined.contains(it, ignoreCase = true) }
        if (!hit) return

        AlertSender.alert(this, "$title：$text")
    }
}
