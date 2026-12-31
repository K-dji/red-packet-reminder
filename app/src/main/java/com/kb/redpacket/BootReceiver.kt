package com.kb.redpacket

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 开机自启 / 应用更新后自动拉起后台守护；系统会自动重新绑定已授权的无障碍与通知监听服务。 */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED &&
            action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
            action != Intent.ACTION_MY_PACKAGE_REPLACED
        ) return

        AlertSender.ensureChannel(context)
        KeepAliveService.ensureChannel(context)
        KeepAliveService.start(context)
    }
}
