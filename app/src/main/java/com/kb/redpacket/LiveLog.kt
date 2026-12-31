package com.kb.redpacket

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList

/** 本机实时消息日志：仅用于联通测试，不上传任何数据。 */
object LiveLog {

    data class Item(val time: String, val from: String, val body: String, val red: Boolean)

    private const val PREFS = "red_packet_live_log"
    private const val KEY_ITEMS = "items"
    private const val MAX = 40
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
    private val listeners = CopyOnWriteArrayList<(List<Item>) -> Unit>()

    @Synchronized
    fun add(context: Context, from: String, body: String, red: Boolean) {
        val item = Item(fmt.format(Date()), from, body, red)
        val next = (items(context) + item).takeLast(MAX)
        save(context, next)
        listeners.forEach { runCatching { it(next) } }
    }

    @Synchronized
    fun items(context: Context): List<Item> {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Item(
                    o.optString("t"),
                    o.optString("f"),
                    o.optString("b"),
                    o.optBoolean("r")
                )
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    @Synchronized
    fun clear(context: Context) {
        save(context, emptyList())
        listeners.forEach { runCatching { it(emptyList()) } }
    }

    fun observe(cb: (List<Item>) -> Unit): () -> Unit {
        listeners.add(cb)
        return { listeners.remove(cb) }
    }

    private fun save(context: Context, list: List<Item>) {
        val arr = JSONArray()
        list.forEach {
            arr.put(JSONObject().apply {
                put("t", it.time)
                put("f", it.from)
                put("b", it.body)
                put("r", it.red)
            })
        }
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_ITEMS, arr.toString()).apply()
    }
}
