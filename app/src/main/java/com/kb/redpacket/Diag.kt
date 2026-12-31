package com.kb.redpacket

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/** 自检诊断：精确显示通知使用权、监听服务连接、无障碍、应用通知开关与最近读取记录。 */
object Diag {

    fun status(context: Context): String {
        val flat = runCatching {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: ""
        }.getOrDefault("")
        val entries = flat.split(":").filter { it.isNotBlank() }
        val exactComponent = ComponentName(context, RedPacketListenerService::class.java).flattenToString()
        val granted = entries.any { it == exactComponent || it.substringBefore("/") == context.packageName }
        val a11yFlat = runCatching {
            Settings.Secure.getString(context.contentResolver, "enabled_accessibility_services") ?: ""
        }.getOrDefault("")
        val a11yExact = ComponentName(context, RedPacketGrabService::class.java).flattenToString()
        val a11yOn = RedPacketGrabService.isRunning || a11yFlat.split(":").any { it == a11yExact }
        val appNotif = NotificationManagerCompat.from(context).areNotificationsEnabled()
        val wechat = runCatching {
            context.packageManager.getApplicationInfo("com.tencent.mm", 0)
            true
        }.getOrDefault(false)
        val pm = context.getSystemService(Context.POWER_SERVICE) as android.os.PowerManager
        val battery = pm.isIgnoringBatteryOptimizations(context.packageName)

        return buildString {
            append("包名：${context.packageName} · ${BuildConfig.VERSION_NAME}\n")
            append("① 通知使用权：${if (granted) "✅ 已精确授予" else "❌ 未授予（当前授权：${entries.joinToString(", ").ifEmpty { "无" }}）"}\n")
            append("② 通知监听服务：${if (RedPacketListenerService.connected) "✅ 已连接" else "❌ 未连接（回到本页会自动重绑；仍失败请重开 App）"}\n")
            append("③ 本应用通知开关：${if (appNotif) "✅ 允许" else "❌ 被系统关闭，结果提示不会显示"}\n")
            if (BuildConfig.FLAVOR == "sound") {
                append("④ 无障碍自动领取：—（音效版不启用）\n")
            } else {
                append("④ 无障碍自动领取：${if (a11yOn) "✅ 已开启" else "❌ 未开启"}\n")
            }
            append("⑤ 微信是否安装：${if (wechat) "✅ 已安装" else "❌ 未安装"}\n")
            append("⑥ 后台白名单：${if (battery) "已加入" else "未加入"}\n")
            append("⑦ 已读到微信通知：${RedPacketListenerService.receivedWechat} 条")
            if (RedPacketListenerService.lastPostInfo.isNotEmpty()) {
                append(" · 最近 ${RedPacketListenerService.lastPostInfo}")
            }
            append("\n")
            if (BuildConfig.FLAVOR == "sound") {
                append("⑧ 后台弹出界面：—（音效版不需要）")
            } else {
                append("⑧ 后台弹出界面/悬浮窗：${if (Launcher.canOverlay(context)) "✅ 已允许" else "❌ 未允许（系统会拦截秒跳微信）"}")
            }
        }
    }
}
