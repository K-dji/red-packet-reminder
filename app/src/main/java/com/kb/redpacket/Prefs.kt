package com.kb.redpacket

import android.content.Context

object Prefs {
    private const val NAME = "red_packet_prefs"
    const val KEY_AUTO_GRAB = "auto_grab"
    const val KEY_AUTO_OPEN = "auto_open"
    const val KEY_ALERT = "alert"
    const val KEY_LIVE_LOG = "live_log"
    const val KEY_READ_HINT = "read_hint"
    const val KEY_AUTO_RETURN = "auto_return"
    const val KEY_CMD = "cmd_enabled"
    const val KEY_DELAY = "click_delay_ms"
    const val KEY_COUNT = "grab_count"
    private const val KEY_LATENCY = "click_latencies_ms"
    private const val KEY_TOTAL_CENTS = "total_amount_cents"
    private const val KEY_LAST_LATENCY = "last_click_latency_ms"

    private fun sp(context: Context) =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun autoGrab(context: Context): Boolean = sp(context).getBoolean(KEY_AUTO_GRAB, false)
    fun autoOpen(context: Context): Boolean = sp(context).getBoolean(KEY_AUTO_OPEN, true)
    fun alert(context: Context): Boolean = sp(context).getBoolean(KEY_ALERT, true)
    fun liveLog(context: Context): Boolean = sp(context).getBoolean(KEY_LIVE_LOG, true)
    fun readHint(context: Context): Boolean = sp(context).getBoolean(KEY_READ_HINT, true)
    fun autoReturn(context: Context): Boolean = sp(context).getBoolean(KEY_AUTO_RETURN, true)
    /** 电脑端 ADB 命令通道：默认开启，可在「测试联通」页关闭。 */
    fun cmdEnabled(context: Context): Boolean = sp(context).getBoolean(KEY_CMD, true)
    fun clickDelayMs(context: Context): Int = sp(context).getInt(KEY_DELAY, 0)
    fun grabCount(context: Context): Int = sp(context).getInt(KEY_COUNT, 0)
    fun totalAmountCents(context: Context): Long = sp(context).getLong(KEY_TOTAL_CENTS, 0L)
    fun lastLatencyMs(context: Context): Int = sp(context).getInt(KEY_LAST_LATENCY, -1)
    fun setLastLatencyMs(context: Context, ms: Int) {
        sp(context).edit().putInt(KEY_LAST_LATENCY, ms).apply()
    }

    fun addAmountCents(context: Context, cents: Int): Long {
        val next = totalAmountCents(context) + cents.coerceAtLeast(0)
        sp(context).edit().putLong(KEY_TOTAL_CENTS, next).apply()
        return next
    }

    fun set(context: Context, key: String, value: Boolean) {
        sp(context).edit().putBoolean(key, value).apply()
    }

    fun setClickDelayMs(context: Context, value: Int) {
        sp(context).edit().putInt(KEY_DELAY, value).apply()
    }

    fun incrementGrab(context: Context): Int {
        val next = grabCount(context) + 1
        sp(context).edit().putInt(KEY_COUNT, next).apply()
        return next
    }

    private fun latencies(context: Context): List<Int> =
        (sp(context).getString(KEY_LATENCY, "") ?: "")
            .split(",").mapNotNull { it.trim().toIntOrNull() }.filter { it in 0..5000 }

    fun recordLatency(context: Context, ms: Int) {
        val next = (latencies(context) + ms).takeLast(20)
        sp(context).edit().putString(KEY_LATENCY, next.joinToString(",")).apply()
    }

    fun latencySummary(context: Context): String? {
        val arr = latencies(context)
        return if (arr.isEmpty()) null else "最快 ${arr.min()} ms · 最近 ${arr.last()} ms"
    }
}

/** 跨服务去重：通知秒跳只执行一次，避免监听服务与无障碍服务重复发送。 */
object FastState {
    @Volatile var lastJumpAt = 0L
    @Volatile var lastSuccessAt = 0L
    @Volatile var lastFailAt = 0L
    private const val JUMP_GUARD_MS = 600L

    fun tryClaimJump(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastJumpAt < JUMP_GUARD_MS) return false
        lastJumpAt = now
        return true
    }
}
