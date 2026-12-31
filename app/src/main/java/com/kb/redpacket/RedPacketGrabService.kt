package com.kb.redpacket

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.Notification
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Parcelable
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 毫秒级自动领取服务：
 * - TYPE_NOTIFICATION_STATE_CHANGED 到达即发送 contentIntent 秒跳微信聊天页
 * - 窗口/内容变化即在当前线程同步查找「开 / 领取」并点击（0 延迟无消息队列开销）
 */
class RedPacketGrabService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastClickKey = ""
    private var lastClickAt = 0L

    private class Target(
        val key: String,
        val priority: Int,
        val node: AccessibilityNodeInfo?,
        val x: Float,
        val y: Float
    )

    private class Collector(val displayWidth: Int, val displayHeight: Int) {
        var visited = 0
        var best: Target? = null
        val extras = mutableListOf<AccessibilityNodeInfo>()

        fun offer(t: Target) {
            if (best == null || t.priority > best!!.priority) best = t
        }

        fun release(keep: AccessibilityNodeInfo?) {
            extras.forEach { if (it !== keep) try { it.recycle() } catch (_: Exception) { } }
            extras.clear()
        }
    }

    companion object {
        const val WECHAT_PACKAGE = "com.tencent.mm"
        @Volatile var isRunning = false

        private val CLAIM_EXACT = listOf("开", "领取", "拆红包", "领取红包", "抢红包")
        private val BUBBLE_TEXT = listOf("[微信红包]", "微信红包", "领取红包")
        private val EXCLUDE = listOf(
            "已领取", "已被领完", "已过期", "领取成功", "已拆开", "已抢到",
            "发红包", "发个红包", "返回", "发送", "红包详情", "拼手气", "普通红包"
        )
        private const val MAX_NODES = 320
        private const val MAX_DEPTH = 20
        private const val TOP_PRIORITY = 100
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        isRunning = true
        KeepAliveService.start(applicationContext)
        serviceInfo = serviceInfo?.apply {
            flags = flags or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS
            notificationTimeout = 0
        }
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        releaseWakeLock()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "kb:redpacket_fast")
        }
        try { wakeLock?.acquire(1500L) } catch (_: Exception) { }
    }

    private fun releaseWakeLock() {
        try { if (wakeLock?.isHeld == true) wakeLock?.release() } catch (_: Exception) { }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        acquireWakeLock()
        try { handleEvent(event) } finally { releaseWakeLock() }
    }

    private fun handleEvent(event: AccessibilityEvent?) {
        val startNs = System.nanoTime()
        if (event == null || !Prefs.autoGrab(applicationContext)) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != WECHAT_PACKAGE) return

        //  fastest path: 通知到达瞬间直接跳进聊天，不等 Window 事件
        //  TYPE_NOTIFICATION_STATE_CHANGED 的 parcelableData 是 android.app.Notification（非 StatusBarNotification）
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            val data = @Suppress("DEPRECATION") event.parcelableData as? Parcelable
            val notification = data as? Notification ?: return
            val extras = notification.extras
            val combined = listOf(
                event.text?.joinToString(" ") ?: "",
                extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: "",
                extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: "",
                extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString() ?: ""
            ).joinToString(" ")
            if (!combined.contains("红包")) return
            val intent = notification.contentIntent
            if (intent != null && FastState.tryClaimJump()) {
                try { intent.send() } catch (_: Exception) { }
            }
            return
        }

        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
            event.eventType != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED
        ) return

        val root = rootInActiveWindow ?: return
        if (root.packageName?.toString() != WECHAT_PACKAGE) {
            recycle(root)
            return
        }

        val dm = resources.displayMetrics
        val collector = Collector(dm.widthPixels, dm.heightPixels)
        collect(root, 0, collector)
        val target = collector.best
        if (target == null) {
            collector.release(null)
            recycle(root)
            return
        }

        val now = System.currentTimeMillis()
        val debounce = if (target.priority >= 90) 350L else 900L
        if (target.key == lastClickKey && now - lastClickAt < debounce) {
            collector.release(null)
            recycle(target.node)
            recycle(root)
            return
        }
        collector.release(target.node)
        lastClickKey = target.key
        lastClickAt = now

        val delay = Prefs.clickDelayMs(applicationContext)
        if (delay <= 0) {
            // 0 毫秒：直接在回调线程点击，省一次 Handler 调度
            execute(target)
            Prefs.recordLatency(applicationContext, ((System.nanoTime() - startNs) / 1_000_000L).toInt())
            recycle(target.node)
            recycle(root)
        } else {
            mainHandler.postDelayed({
                try {
                    execute(target)
                } finally {
                    recycle(target.node)
                    recycle(root)
                }
            }, delay.toLong())
        }
    }

    private fun collect(node: AccessibilityNodeInfo?, depth: Int, c: Collector) {
        if (node == null || depth > MAX_DEPTH || c.visited >= MAX_NODES) return
        if (c.best?.priority == TOP_PRIORITY) return
        c.visited++

        val label = (node.text?.toString() ?: "").trim().ifEmpty {
            (node.contentDescription?.toString() ?: "").trim()
        }
        val bounds = Rect()
        node.getBoundsInScreen(bounds)
        val visible = !bounds.isEmpty &&
            bounds.width() > 8 && bounds.height() > 8 &&
            bounds.left >= 0 && bounds.top >= 0 &&
            bounds.right <= c.displayWidth && bounds.bottom <= c.displayHeight

        if (visible && label.isNotEmpty() && EXCLUDE.none { label.contains(it) }) {
            val exact = CLAIM_EXACT.any { label == it }
            val bubble = BUBBLE_TEXT.any { label.contains(it) }
            if (exact || bubble) {
                var actionNode: AccessibilityNodeInfo? = if (node.isClickable) node else findClickableParent(node)
                if (actionNode == null) actionNode = node
                val tb = Rect()
                actionNode.getBoundsInScreen(tb)
                val priority = when {
                    exact && label == "开" -> TOP_PRIORITY
                    exact -> 90
                    else -> 50
                }
                val key = "${if (exact) "C" else "B"}|$label|${tb.left},${tb.top}"
                c.offer(
                    Target(
                        key = key,
                        priority = priority,
                        node = actionNode,
                        x = tb.centerX().toFloat(),
                        y = tb.centerY().toFloat()
                    )
                )
                if (actionNode !== node) c.extras.add(actionNode)
            }
        }

        for (i in 0 until node.childCount) {
            collect(node.getChild(i), depth + 1, c)
        }
    }

    private fun execute(target: Target) {
        val ok = target.node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        if (!ok) tap(target.x, target.y)
        else Prefs.incrementGrab(applicationContext)
    }

    private fun findClickableParent(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var p: AccessibilityNodeInfo? = node.parent
        var depth = 0
        while (p != null && depth < 4) {
            if (p.isClickable) return p
            p = p.parent
            depth++
        }
        return null
    }

    private fun tap(x: Float, y: Float) {
        if (Build.VERSION.SDK_INT < 24) return
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, 16L)
        val desc = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(desc, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                Prefs.incrementGrab(applicationContext)
            }
        }, null)
    }

    private fun recycle(node: AccessibilityNodeInfo?) {
        try { node?.recycle() } catch (_: Exception) { }
    }

    override fun onInterrupt() {}
}
