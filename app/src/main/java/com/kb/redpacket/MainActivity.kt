package com.kb.redpacket

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.TextView
import android.widget.Toast

class MainActivity : android.app.Activity() {

    private lateinit var statusText: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        findViewById<Button>(R.id.btnOpenSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnRequestNotif).setOnClickListener { requestNotifPermission() }
        findViewById<Button>(R.id.btnTest).setOnClickListener {
            AlertSender.alert(this, "这是一条测试提醒，说明响铃/震动/全屏都正常 ✅")
            Toast.makeText(this, "测试提醒已发出，点击通知即可停止响铃", Toast.LENGTH_LONG).show()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 点击提醒通知进入本页面时，停止循环响铃
        if (intent.getBooleanExtra("stop_alert", false)) {
            AlertSender.stopAlert(this)
        }
    }

    private fun refreshStatus() {
        val listenerOn = AlertSender.isListenerEnabled(this)
        val notifOn = if (Build.VERSION.SDK_INT >= 33) {
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        } else true

        statusText.text = when {
            !listenerOn -> "❌ 还没开启通知使用权，请点下方「①」"
            !notifOn -> "⚠️ 已监听通知，但 Android 13+ 还需要允许弹出通知（点「②」）"
            else -> "✅ 一切就绪！微信红包通知到达时会立刻提醒你"
        }
    }

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        } else {
            Toast.makeText(this, "你的系统版本低于 Android 13，无需此权限", Toast.LENGTH_SHORT).show()
        }
    }
}
