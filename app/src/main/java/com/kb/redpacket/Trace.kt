package com.kb.redpacket

import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

/** 自动领取动作轨迹（仅内存，最近 40 条）：定位「识别到红包却没秒跳/没点击」断在哪一步。 */
object Trace {

    private const val MAX = 40
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
    private val items = ArrayDeque<String>()

    @Synchronized
    fun add(msg: String) {
        if (items.size >= MAX) items.removeFirst()
        items.addLast("${fmt.format(Date())} $msg")
    }

    @Synchronized
    fun dump(): String =
        if (items.isEmpty()) "（暂无自动领取动作）" else items.joinToString("\n")

    @Synchronized
    fun clear() {
        items.clear()
    }
}
