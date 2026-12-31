package com.kb.redpacket

import android.app.ActivityOptions
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 秒跳微信的唯一入口：
 * - Android 14+ 发送 PendingIntent 必须显式选择启用后台启动（否则静默 "Background activity launch blocked!"）
 * - 配合「后台弹出界面 / 显示在其他应用上层」权限，让本应用满足 BAL 豁免（国产 ROM 尤其需要）
 */
object Launcher {

    fun jump(context: Context, intent: PendingIntent): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                val options = ActivityOptions.makeBasic().apply {
                    pendingIntentBackgroundActivityStartMode =
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                }.toBundle()
                intent.send(context, 0, null, null, null, null, options)
            } else {
                intent.send()
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun canOverlay(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(context) else true

    /** 优先打开小米「后台弹出界面」权限编辑页，其余机型退回「显示在其他应用上层」。 */
    fun openOverlaySettings(context: Context) {
        val miui = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity"
            )
            putExtra("extra_pkgname", context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (runCatching { context.startActivity(miui) }.isSuccess) return
        val miui2 = Intent("miui.intent.action.APP_PERM_EDITOR").apply {
            setClassName(
                "com.miui.securitycenter",
                "com.miui.permcenter.permissions.PermissionsEditorActivity"
            )
            putExtra("extra_pkgname", context.packageName)
        }
        if (Build.MANUFACTURER.equals("xiaomi", ignoreCase = true) &&
            runCatching { context.startActivity(miui2) }.isSuccess
        ) return
        val overlay = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:${context.packageName}")
        ).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        runCatching { context.startActivity(overlay) }.onFailure {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }
}
