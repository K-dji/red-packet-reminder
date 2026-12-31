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
    private var claimPending = false
    private var claimToken = 0
    private var claimLatencyMs = -1
    @Volatile private var forceUntil = 0L
    private val amountRegex = Regex("""(?:[¥￥]\s*|)(\d{1,6}(?:\.\d{1,2})?)\s*元?""")
    private val plainAmountRegex = Regex("""\d{1,3}\.\d{2}""")
    private val SUCCESS_TEXT = listOf("已存入零钱", "存入零钱", "领取成功", "抢到了", "已收下")
    private val FAIL_TEXT = listOf("手慢了", "已被领完", "已领完", "红包派完了", "已过期", "领取失败", "被抢光", "来晚了", "没抢到")

    private class Target(
        val key: String,
        val label: String,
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
            val cur = best
            // 同优先级取屏幕更靠下（聊天中最新）的气泡：群聊里多条红包时不会点到上方旧红包
            if (cur == null || t.priority > cur.priority ||
                (t.priority == cur.priority && t.y > cur.y)
            ) {
                best = t
            }
        }

        fun release(keep: AccessibilityNodeInfo?) {
            extras.forEach { if (it !== keep) runCatching { it.recycle() } }
            extras.clear()
        }
    }

    companion object {
        const val WECHAT_PACKAGE = "com.tencent.mm"
        @Volatile var isRunning = false
        @Volatile private var instance: RedPacketGrabService? = null

        /** ADB 命令 claim 调用：立即扫描当前微信窗口并点击「开 / 领取 / 红包气泡」。 */
        fun scanNow(): String = try {
            instance?.scanNowInternal() ?: "hit=0 error=a11y_not_running"
        } catch (e: Exception) {
            "hit=0 error=${e.javaClass.simpleName}"
        }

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
        instance = this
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
        if (instance === this) instance = null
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
        if (event == null) return
        val forced = System.currentTimeMillis() < forceUntil
        if (!forced && !Prefs.autoGrab(applicationContext)) return
        val pkg = event.packageName?.toString() ?: return
        if (pkg != WECHAT_PACKAGE) return

        //  fastest path: 通知到达瞬间直接跳进聊天，不等 Window 事件
        //  TYPE_NOTIFICATION_STATE_CHANGED 的 parcelableData 是 android.app.Notification（非 StatusBarNotification）
        if (event.eventType == AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED) {
            if (!Prefs.autoGrab(applicationContext)) return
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
                val ok = Launcher.jump(this, intent)
                Trace.add("无障碍通知事件：秒跳${if (ok) "已发送" else "发送失败"}")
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

        if (claimPending && inspectResult(root)) {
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
            execute(target, startNs)
            recycle(target.node)
            recycle(root)
        } else {
            mainHandler.postDelayed({
                try {
                    execute(target, startNs)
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
                val actionNode: AccessibilityNodeInfo =
                    (if (node.isClickable) node else findClickableParent(node)) ?: node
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
                        label = label,
                        priority = priority,
                        node = actionNode,
                        x = tb.centerX().toFloat(),
                        y = tb.centerY().toFloat()
                    )
                )
                c.extras.add(actionNode)
            }
        }

        for (i in 0 until node.childCount) {
            collect(node.getChild(i), depth + 1, c)
        }
    }

    private fun execute(target: Target, startNs: Long): Int {
        val costMs = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceIn(0, 9999)
        Prefs.recordLatency(applicationContext, costMs)
        Prefs.setLastLatencyMs(applicationContext, costMs)
        if (target.priority >= 90) startResultWatch(costMs)
        val ok = target.node?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
        if (!ok) tap(target.x, target.y)
        else Prefs.incrementGrab(applicationContext)
        Trace.add("命中「${target.label}」(优先级${target.priority}) 点击耗时 ${costMs}ms，动作=${if (ok) "node" else "手势"}")
        return costMs
    }

    /**
     * ADB 命令 claim：立刻扫描当前微信窗口并点击。
     * 命中红包气泡会打开红包页，随后 8 秒内无障碍窗口事件继续点击「开」，无需打开自动领取开关。
     */
    private fun scanNowInternal(): String {
        if (!isRunning) return "hit=0 error=a11y_not_running"
        val root = rootInActiveWindow ?: return "hit=0 error=no_active_window"
        if (root.packageName?.toString() != WECHAT_PACKAGE) {
            val p = root.packageName?.toString() ?: "-"
            recycle(root)
            return "hit=0 error=not_wechat pkg=$p"
        }
        val startNs = System.nanoTime()
        if (claimPending && inspectResult(root)) {
            recycle(root)
            return "hit=0 result=inspected"
        }
        val dm = resources.displayMetrics
        val collector = Collector(dm.widthPixels, dm.heightPixels)
        collect(root, 0, collector)
        val target = collector.best
        if (target == null) {
            collector.release(null)
            recycle(root)
            return "hit=0 reason=no_red_packet_on_screen"
        }
        val now = System.currentTimeMillis()
        val debounce = if (target.priority >= 90) 350L else 900L
        if (target.key == lastClickKey && now - lastClickAt < debounce) {
            collector.release(null)
            recycle(root)
            return "hit=0 reason=debounced label=${target.label}"
        }
        collector.release(target.node)
        lastClickKey = target.key
        lastClickAt = now
        forceUntil = now + 8000L
        val costMs = execute(target, startNs)
        recycle(target.node)
        recycle(root)
        Trace.add("ADB 命令 claim：点击「${target.label}」耗时 ${costMs}ms")
        return "hit=1 label=${target.label} priority=${target.priority} ms=$costMs"
    }

    /** 领取结果确认后自动返回原界面：连按返回直到离开微信（仅当用户开启自动返回）。 */
    private fun returnToPrevious() {
        if (!Prefs.autoReturn(applicationContext)) return
        mainHandler.postDelayed({ goBack(0) }, 80L)
    }

    private fun goBack(tries: Int) {
        if (tries > 5) return
        val pkg = rootInActiveWindow?.packageName?.toString()
        if (pkg != WECHAT_PACKAGE) {
            if (tries > 0) Trace.add("已返回原界面")
            return
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
        mainHandler.postDelayed({ goBack(tries + 1) }, 230L)
    }

    /** 点击「开/领取」后轮询结果页，识别金额与成功/失败文案，超时即报领取失败。 */
    private fun startResultWatch(latencyMs: Int) {
        claimPending = true
        claimLatencyMs = latencyMs
        val token = ++claimToken
        val delays = longArrayOf(120L, 350L, 800L, 1600L, 2800L)
        delays.forEachIndexed { index, ms ->
            mainHandler.postDelayed({
                if (!claimPending || token != claimToken) return@postDelayed
                val root = rootInActiveWindow
                val done = if (root != null && root.packageName?.toString() == WECHAT_PACKAGE) {
                    try { inspectResult(root) } finally { recycle(root) }
                } else false
                if (!done && index == delays.lastIndex) {
                    claimPending = false
                    Trace.add("2.8s 未识别到领取成功 → 提示领取失败")
                    GrabReporter.fail(applicationContext, "未检测到领取成功", claimLatencyMs)
                    returnToPrevious()
                }
            }, ms)
        }
    }

    private fun inspectResult(root: AccessibilityNodeInfo): Boolean {
        val texts = ArrayList<String>(48)
        collectTexts(root, 0, texts)
        if (texts.isEmpty()) return false
        val joined = texts.joinToString(" ")

        if (FAIL_TEXT.any { joined.contains(it) }) {
            claimPending = false
            Trace.add("结果页：手慢了/已被领完")
            GrabReporter.fail(applicationContext, "手慢了或红包已被领完", claimLatencyMs)
            returnToPrevious()
            return true
        }
        val amountCents = parseAmount(texts)
        val success = SUCCESS_TEXT.any { joined.contains(it) } || amountCents != null
        if (!success) return false
        claimPending = false
        Trace.add("结果页：领取成功，金额=${amountCents?.let { GrabReporter.yuan(it.toLong()) } ?: "未识别"}")
        GrabReporter.success(applicationContext, amountCents, claimLatencyMs)
        returnToPrevious()
        return true
    }

    private fun collectTexts(node: AccessibilityNodeInfo?, depth: Int, out: MutableList<String>) {
        if (node == null || depth > 12 || out.size >= 48) return
        val t = (node.text?.toString() ?: "").trim()
        val d = (node.contentDescription?.toString() ?: "").trim()
        if (t.isNotEmpty()) out.add(t)
        if (d.isNotEmpty()) out.add(d)
        for (i in 0 until node.childCount) collectTexts(node.getChild(i), depth + 1, out)
    }

    private fun parseAmount(texts: List<String>): Int? {
        var marked: Int? = null
        var plain: Int? = null
        for (raw in texts) {
            val t = raw.replace(",", "").trim()
            if (t.length > 24) continue
            val symbol = t.contains("¥") || t.contains("￥") || t.contains("元")
            val num = (if (symbol) {
                amountRegex.find(t)?.groupValues?.get(1)
            } else {
                // 无货币符号时要求整段就是「0.88」这种金额，避免把版本号/聊天数字误当金额
                if (plainAmountRegex.matches(t)) t else null
            }) ?: continue
            val cents = ((num.toDoubleOrNull() ?: continue) * 100).toInt()
            if (cents !in 1..10_000_000) continue
            if (symbol) marked = cents else if (plain == null) plain = cents
        }
        return marked ?: plain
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
