package com.kb.redpacket

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 联通自测：选择单聊/群聊、向微信发测试消息、实时查看通知读取结果（仅本机）。 */
class ConnectivityTestActivity : Activity() {

    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    private val prefs by lazy { getSharedPreferences("red_packet_test_sessions", Context.MODE_PRIVATE) }
    private var unobserve: (() -> Unit)? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private val statusTicker = object : Runnable {
        override fun run() {
            refreshConnStatus()
            tvDiag.text = diagText()
            uiHandler.postDelayed(this, 1000L)
        }
    }

    private lateinit var tvStatus: TextView
    private lateinit var tvDiag: TextView
    private lateinit var tvSingle: TextView
    private lateinit var tvGroup: TextView
    private lateinit var tvRecent: TextView
    private lateinit var tvLog: TextView
    private lateinit var etSession: EditText
    private lateinit var etMessage: EditText
    private lateinit var swLog: Switch

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_connect_test)

        tvStatus = findViewById(R.id.tvConnStatus)
        tvDiag = findViewById(R.id.tvDiag)
        val swReadHint = findViewById<Switch>(R.id.swReadHint)
        swReadHint.isChecked = Prefs.readHint(this)
        swReadHint.setOnCheckedChangeListener { _, checked -> Prefs.set(this, Prefs.KEY_READ_HINT, checked) }
        val swCmd = findViewById<Switch>(R.id.swCmd)
        swCmd.isChecked = Prefs.cmdEnabled(this)
        swCmd.setOnCheckedChangeListener { _, checked -> Prefs.set(this, Prefs.KEY_CMD, checked) }
        findViewById<Button>(R.id.btnConnDiag).setOnClickListener { tvDiag.text = Diag.status(this) }
        tvSingle = findViewById(R.id.tvSingle)
        tvGroup = findViewById(R.id.tvGroup)
        tvRecent = findViewById(R.id.tvRecent)
        tvLog = findViewById(R.id.tvConnLog)
        etSession = findViewById(R.id.etSession)
        etMessage = findViewById(R.id.etMessage)
        swLog = findViewById(R.id.swConnLog)

        swLog.isChecked = Prefs.liveLog(this)
        swLog.setOnCheckedChangeListener { _, checked -> Prefs.set(this, Prefs.KEY_LIVE_LOG, checked) }

        etMessage.setText(defaultMessage())

        findViewById<Button>(R.id.btnConnPermission).setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        findViewById<Button>(R.id.btnAddSingle).setOnClickListener { addSession("single") }
        findViewById<Button>(R.id.btnAddGroup).setOnClickListener { addSession("group") }
        findViewById<Button>(R.id.btnSendWechat).setOnClickListener { sendToWechat() }
        findViewById<Button>(R.id.btnOpenWechat).setOnClickListener { openWechat() }
        findViewById<Button>(R.id.btnCopyMsg).setOnClickListener { copyMessage() }
        findViewById<Button>(R.id.btnConnClear).setOnClickListener {
            LiveLog.clear(this)
            Toast.makeText(this, "消息记录已清空", Toast.LENGTH_SHORT).show()
        }

        tvLog.movementMethod = android.text.method.ScrollingMovementMethod.getInstance()
        unobserve = LiveLog.observe { list ->
            tvLog.post { renderLog(list); renderSessions(); refreshConnStatus() }
        }
        renderSessions()
        renderLog(LiveLog.items(this))
        refreshDiag()
    }

    override fun onResume() {
        super.onResume()
        RedPacketListenerService.tryRebind(this)
        renderSessions()
        renderLog(LiveLog.items(this))
        refreshDiag()
        uiHandler.removeCallbacks(statusTicker)
        uiHandler.postDelayed(statusTicker, 1000L)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(statusTicker)
        super.onPause()
    }

    private fun refreshDiag() {
        tvDiag.text = diagText()
        refreshConnStatus()
    }

    private fun diagText(): String = Diag.status(this) + "\n\n自动领取动作轨迹：\n" + Trace.dump()

    private fun refreshConnStatus() {
        tvStatus.text = when {
            !AlertSender.isListenerEnabled(this) -> "通知使用权：❌ 未开启（下方自检显示精确包名）"
            !RedPacketListenerService.connected -> "通知监听：❌ 未连接（正在自动重绑，也可完全划掉 App 重开）"
            else -> "通知监听：✅ 已连接，已读到 ${RedPacketListenerService.receivedWechat} 条微信通知"
        }
    }

    override fun onDestroy() {
        uiHandler.removeCallbacks(statusTicker)
        unobserve?.invoke()
        super.onDestroy()
    }

    private fun defaultMessage(): String = "[联通测试 ${fmt.format(Date())}]"

    private fun sessions(): Map<String, String> {
        val raw = prefs.getString("items", "{}") ?: "{}"
        return try {
            val o = JSONObject(raw)
            (0 until o.length()).associate { val k = o.names()!!.getString(it); k to o.getString(k) }
        } catch (_: Exception) { emptyMap() }
    }

    private fun saveSessions(map: Map<String, String>) {
        val o = JSONObject()
        map.forEach { (k, v) -> o.put(k, v) }
        prefs.edit().putString("items", o.toString()).apply()
    }

    private fun addSession(kind: String) {
        val name = etSession.text.toString().trim()
        if (name.isEmpty()) {
            Toast.makeText(this, "先输入会话名（好友昵称或群名）", Toast.LENGTH_SHORT).show()
            return
        }
        saveSessions(sessions() + (name to kind))
        etMessage.setText(defaultMessage())
        renderSessions()
        Toast.makeText(this, "已加入${if (kind == "single") "单聊" else "群聊"}：$name", Toast.LENGTH_SHORT).show()
    }

    private fun renderSessions() {
        val map = sessions()
        val singles = map.filter { it.value == "single" }.keys.toList()
        val groups = map.filter { it.value == "group" }.keys.toList()
        tvSingle.text = if (singles.isEmpty()) "（暂无，可在下方添加）" else singles.joinToString("   ·   ")
        tvGroup.text = if (groups.isEmpty()) "（暂无，可在下方添加）" else groups.joinToString("   ·   ")

        val all = LiveLog.items(this).map { it.from }.distinct().takeLast(8)
        val unknown = all.filter { !map.containsKey(it) }
        tvRecent.text = if (unknown.isEmpty()) {
            "自动识别到的最近会话：${all.joinToString("、").ifEmpty { "暂无" }}"
        } else {
            "点此归类最近会话：${unknown.joinToString("   ·   ")}"
        }
        tvSingle.setOnClickListener { pickSession(singles, "single") }
        tvGroup.setOnClickListener { pickSession(groups, "group") }
        tvRecent.setOnClickListener { pickSession(unknown, "unknown") }
    }

    private fun pickSession(names: List<String>, kind: String) {
        if (names.isEmpty()) {
            Toast.makeText(this, "暂无会话，请先在输入框添加", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle(if (kind == "unknown") "归类最近会话" else "选择${if (kind == "single") "单聊" else "群聊"}")
            .setItems(names.toTypedArray()) { _, which ->
                val name = names[which]
                etSession.setText(name)
                etMessage.setText(defaultMessage())
                if (kind == "unknown") {
                    AlertDialog.Builder(this)
                        .setTitle("「$name」属于？")
                        .setItems(arrayOf("单聊", "群聊", "仅选中，不归类")) { _, i ->
                            if (i < 2) saveSessions(sessions() + (name to if (i == 0) "single" else "group"))
                            renderSessions()
                        }
                        .show()
                }
            }
            .show()
    }

    private fun sendToWechat() {
        val msg = etMessage.text.toString().trim().ifEmpty { defaultMessage().also { etMessage.setText(it) } }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, msg)
            setPackage("com.tencent.mm")
        }
        val target = etSession.text.toString().trim()
        if (intent.resolveActivity(packageManager) != null) {
            startActivity(intent)
            Toast.makeText(
                this,
                "已调起微信，选择${if (target.isEmpty()) "会话" else "「$target」"}发送；发完可到微信确认，本页下方实时显示收到的通知",
                Toast.LENGTH_LONG
            ).show()
        } else {
            startActivity(Intent.createChooser(intent.apply { setPackage(null) }, "分享到微信"))
            Toast.makeText(this, "请选择微信并发送测试消息", Toast.LENGTH_LONG).show()
        }
    }

    private fun openWechat() {
        val intent = packageManager.getLaunchIntentForPackage("com.tencent.mm")
        if (intent == null) Toast.makeText(this, "未安装微信", Toast.LENGTH_SHORT).show()
        else startActivity(intent)
    }

    private fun copyMessage() {
        val msg = etMessage.text.toString().trim().ifEmpty { defaultMessage() }
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("联通测试消息", msg))
        Toast.makeText(this, "已复制：$msg", Toast.LENGTH_SHORT).show()
    }

    private fun renderLog(items: List<LiveLog.Item>) {
        tvLog.text = if (items.isEmpty()) {
            "暂无消息，发一条微信试试…"
        } else {
            items.takeLast(20).asReversed().joinToString("\n") {
                "${if (it.red) "[红包] " else ""}${it.time}  ${it.from}｜${it.body.take(70)}"
            }
        }
    }
}
