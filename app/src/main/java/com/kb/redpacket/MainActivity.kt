package com.kb.redpacket

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Button
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : android.app.Activity() {

    private lateinit var statusText: TextView
    private lateinit var statsText: TextView
    private lateinit var liveLogText: TextView
    private var unobserveLog: (() -> Unit)? = null
    private var delayLabel: TextView? = null
    private var swAutoGrab: Switch? = null
    private var swAutoOpen: Switch? = null
    private lateinit var swAlert: Switch
    private var seekDelay: SeekBar? = null
    private var updating = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        AlertSender.ensureChannel(this)
        KeepAliveService.ensureChannel(this)
        KeepAliveService.start(this)

        statusText = findViewById(R.id.statusText)
        statsText = findViewById(R.id.statsText)
        liveLogText = findViewById(R.id.liveLogText)
        liveLogText.movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        val swLiveLog = findViewById<Switch>(R.id.swLiveLog)
        swLiveLog.isChecked = Prefs.liveLog(this)
        swLiveLog.setOnCheckedChangeListener { _, checked ->
            Prefs.set(this, Prefs.KEY_LIVE_LOG, checked)
        }
        findViewById<Button>(R.id.btnClearLog).setOnClickListener {
            LiveLog.clear(this)
            Toast.makeText(this, "消息记录已清空", Toast.LENGTH_SHORT).show()
        }
        unobserveLog = LiveLog.observe { list -> liveLogText.post { renderLiveLog(list) } }
        delayLabel = findViewById(R.id.delayLabel)
        swAutoGrab = findViewById(R.id.swAutoGrab)
        swAutoOpen = findViewById(R.id.swAutoOpen)
        swAlert = findViewById(R.id.swAlert)
        seekDelay = findViewById(R.id.seekDelay)

        findViewById<Button>(R.id.btnOpenSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button?>(R.id.btnOpenAccessibility)?.setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        findViewById<Button?>(R.id.btnRequestNotif)?.apply {
            if (Build.VERSION.SDK_INT < 33) visibility = android.view.View.GONE
            setOnClickListener { requestNotifPermission() }
        }
        findViewById<Button>(R.id.btnTest).setOnClickListener {
            AlertSender.alert(this, "这是一条测试提醒，说明响铃/震动/全屏都正常 ✅")
            Toast.makeText(this, "测试提醒已发出，点击通知即可停止响铃", Toast.LENGTH_LONG).show()
        }
        findViewById<Button>(R.id.btnBattery).setOnClickListener { requestBatteryWhitelist() }
        findViewById<Button>(R.id.btnUpdate).setOnClickListener {
            Updater.checkAsync(this, manual = true, activity = this)
            Toast.makeText(this, "正在后台检查新版本…", Toast.LENGTH_SHORT).show()
        }
        Updater.checkAsync(this, manual = false, activity = this)

        swAutoGrab?.setOnCheckedChangeListener { _, checked ->
            if (updating) return@setOnCheckedChangeListener
            Prefs.set(this, Prefs.KEY_AUTO_GRAB, checked)
            if (checked && !isAccessibilityEnabled()) {
                Toast.makeText(this, "请先在系统无障碍设置中开启「红包手速领取器」", Toast.LENGTH_LONG).show()
            }
            refreshStatus()
        }
        swAutoOpen?.setOnCheckedChangeListener { _, checked ->
            if (updating) return@setOnCheckedChangeListener
            Prefs.set(this, Prefs.KEY_AUTO_OPEN, checked)
        }
        swAlert.setOnCheckedChangeListener { _, checked ->
            if (updating) return@setOnCheckedChangeListener
            Prefs.set(this, Prefs.KEY_ALERT, checked)
        }
        seekDelay?.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                Prefs.setClickDelayMs(this@MainActivity, progress)
                delayLabel?.text = "点击延迟：$progress ms（0 = 最快）"
            }
            override fun onStartTrackingTouch(bar: SeekBar?) {}
            override fun onStopTrackingTouch(bar: SeekBar?) {}
        })
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
        renderLiveLog(LiveLog.items(this))
    }

    override fun onDestroy() {
        unobserveLog?.invoke()
        super.onDestroy()
    }

    private fun renderLiveLog(items: List<LiveLog.Item>) {
        liveLogText.text = if (items.isEmpty()) {
            "暂无消息，发一条微信试试…"
        } else {
            items.takeLast(14).asReversed().joinToString("\n") {
                "${if (it.red) "[红包] " else ""}${it.time}  ${it.from}｜${it.body.take(70)}"
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("stop_alert", false)) {
            AlertSender.stopAlert(this)
        }
    }

    private fun refreshStatus() {
        updating = true
        try {
            swAutoGrab?.isChecked = Prefs.autoGrab(this)
            swAutoOpen?.isChecked = Prefs.autoOpen(this)
            swAlert.isChecked = Prefs.alert(this)
            val delay = Prefs.clickDelayMs(this)
            seekDelay?.progress = delay
            delayLabel?.text = "点击延迟：$delay ms（0 = 最快）"
        } finally {
            updating = false
        }

        val listenerOn = AlertSender.isListenerEnabled(this)
        val bgOn = isIgnoringBatteryOptimizations()
        val guard = "后台守护：${if (KeepAliveService.isRunning) "运行中" else "未运行"} · " +
            "电池优化白名单：${if (bgOn) "已加入" else "未加入"} · 开机自启：已启用"

        if (BuildConfig.FLAVOR == "sound") {
            statusText.text = when {
                !listenerOn -> "❌ 未开启通知使用权，请点「①」"
                !Prefs.alert(this) -> "⚠️ 响铃提醒已关闭"
                else -> "✅ 红包音效提醒已就绪（简短提示音 + 震动）"
            }
            statsText.text = "版本 ${BuildConfig.VERSION_NAME} · 已提醒：${Prefs.grabCount(this)} 次\n$guard"
            return
        }

        val a11yOn = isAccessibilityEnabled()
        statusText.text = when {
            !a11yOn -> "❌ 未开启无障碍自动领取，请点「②」"
            !listenerOn -> "❌ 未开启通知使用权，请点「①」"
            !Prefs.autoGrab(this) -> "⚠️ 权限就绪，请打开「极速自动领取」开关"
            else -> "✅ 毫秒级自动领取已就绪（延迟 ${delayText()}）"
        }
        val latency = Prefs.latencySummary(this)
        statsText.text = "版本 ${BuildConfig.VERSION_NAME} · 已触发领取：${Prefs.grabCount(this)} 次 · 无障碍：${if (a11yOn) "已开启" else "未开启"}\n" +
            guard + (if (latency == null) "" else "\n本地点击耗时：$latency")
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestBatteryWhitelist() {
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:$packageName"))
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun isAccessibilityEnabled(): Boolean {
        if (RedPacketGrabService.isRunning) return true
        return try {
            val flat = Settings.Secure.getString(contentResolver, "enabled_accessibility_services") ?: ""
            flat.split(":").any {
                it.contains(packageName) && it.contains(RedPacketGrabService::class.java.simpleName)
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun delayText(): String = "${Prefs.clickDelayMs(this)} ms"

    private fun requestNotifPermission() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        } else {
            Toast.makeText(this, "你的系统版本低于 Android 13，无需此权限", Toast.LENGTH_SHORT).show()
        }
    }
}
