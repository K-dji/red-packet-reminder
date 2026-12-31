package com.kb.redpacket

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Base64
import android.util.Log

/**
 * 电脑端 ADB 命令通道（显式广播，需 adb 调试）：
 *
 *   adb shell am broadcast -n com.kb.redpacket/com.kb.redpacket.CmdReceiver \
 *       -a com.kb.redpacket.CMD.STATUS
 *
 * 命令：
 *   STATUS  环境与统计：listener/connected/a11y/overlay/auto/received/reds/grab/total/result
 *   LAST    最近一条微信通知：at red from text
 *   RED     最近一条红包通知：redAt from text
 *   AUTO    开关自动领取：--ez on true|false
 *   CLAIM   立即扫描当前微信窗口并点击（红包气泡→开），触发结果提示
 *   OPEN    尝试拉起微信
 *   FAKE    模拟一条微信通知（--es from / --es text，或 from64/text64 传 Base64 UTF-8；--ez alert true 触发响铃）
 *   TRACE   最近自动领取动作轨迹
 *   CLEAR   清空轨迹与实时日志
 *
 * 结果通过 setResultData 返回，am broadcast 会直接打印 data="..."；同步写入 logcat 标签 KbCmd。
 */
class CmdReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "KbCmd"
        const val PREFIX = "com.kb.redpacket.CMD."
        const val WECHAT_PACKAGE = "com.tencent.mm"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val ctx = context.applicationContext
        val raw = intent.action ?: ""
        val cmd = if (raw.startsWith(PREFIX)) raw.removePrefix(PREFIX).lowercase() else raw.lowercase()
        val reply = try {
            if (!Prefs.cmdEnabled(ctx)) {
                "error=cmd_disabled（App → 测试联通 → 打开「允许电脑 ADB 命令通道」）"
            } else {
                handle(ctx, cmd, intent)
            }
        } catch (e: Exception) {
            "error=${e.javaClass.simpleName}:${e.message ?: ""}"
        }
        Log.i(TAG, reply)
        setResultCode(0)
        setResultData(clean(reply))
        runCatching { setResultExtras(Bundle().apply { putString("reply", reply) }) }
    }

    private fun handle(ctx: Context, cmd: String, intent: Intent): String = when (cmd) {
        "status", "st" -> status(ctx)
        "last" -> last(ctx)
        "red" -> lastRed(ctx)
        "auto" -> auto(ctx, intent)
        "claim", "grab" -> claim(ctx)
        "open" -> openWechat(ctx)
        "fake", "sim", "simulate" -> fake(ctx, intent)
        "trace" -> "trace=" + Trace.dump().lines().takeLast(12).joinToString(" | ")
        "clear" -> {
            Trace.clear()
            LiveLog.clear(ctx)
            "ok=1 cleared=trace,livelog"
        }
        else -> "error=unknown_cmd use=status|last|red|auto on/off|claim|open|fake|trace|clear"
    }

    private fun status(ctx: Context): String {
        val sb = StringBuilder(320)
        sb.append("pkg=").append(ctx.packageName)
        sb.append(" flavor=").append(BuildConfig.FLAVOR)
        sb.append(" ver=").append(BuildConfig.VERSION_NAME)
        sb.append(" cmd=").append(flag(Prefs.cmdEnabled(ctx)))
        sb.append(" listener=").append(flag(AlertSender.isListenerEnabled(ctx)))
        sb.append(" connected=").append(flag(RedPacketListenerService.connected))
        sb.append(" a11y=").append(flag(RedPacketGrabService.isRunning))
        sb.append(" overlay=").append(flag(Launcher.canOverlay(ctx)))
        sb.append(" auto=").append(flag(Prefs.autoGrab(ctx)))
        sb.append(" autoOpen=").append(flag(Prefs.autoOpen(ctx)))
        sb.append(" autoReturn=").append(flag(Prefs.autoReturn(ctx)))
        sb.append(" alert=").append(flag(Prefs.alert(ctx)))
        sb.append(" wechat=").append(flag(wechatInstalled(ctx)))
        sb.append(" received=").append(RedPacketListenerService.receivedWechat)
        sb.append(" reds=").append(RedPacketListenerService.redCount)
        sb.append(" lastAt=").append(RedPacketListenerService.lastTime.ifEmpty { "-" })
        sb.append(" lastRed=").append(flag(RedPacketListenerService.lastIsRed))
        sb.append(" lastFrom=").append(RedPacketListenerService.lastFrom.ifEmpty { "-" })
        sb.append(" lastText=").append(RedPacketListenerService.lastText.ifEmpty { "-" })
        sb.append(" redAt=").append(RedPacketListenerService.lastRedAt.ifEmpty { "-" })
        sb.append(" grab=").append(Prefs.grabCount(ctx))
        sb.append(" total=").append(GrabReporter.yuan(Prefs.totalAmountCents(ctx)))
        val lastMs = Prefs.lastLatencyMs(ctx)
        sb.append(" lastMs=").append(if (lastMs >= 0) lastMs.toString() else "-")
        sb.append(" latency=").append(Prefs.latencySummary(ctx)?.replace(" · ", ",") ?: "-")
        sb.append(" result=").append(GrabReporter.lastResultText.ifEmpty { "-" })
        return sb.toString()
    }

    private fun last(ctx: Context): String {
        val sb = StringBuilder(160)
        sb.append("received=").append(RedPacketListenerService.receivedWechat)
        sb.append(" reds=").append(RedPacketListenerService.redCount)
        sb.append(" at=").append(RedPacketListenerService.lastTime.ifEmpty { "-" })
        sb.append(" red=").append(flag(RedPacketListenerService.lastIsRed))
        sb.append(" from=").append(RedPacketListenerService.lastFrom.ifEmpty { "-" })
        sb.append(" text=").append(RedPacketListenerService.lastText.ifEmpty { "-" })
        return sb.toString()
    }

    private fun lastRed(ctx: Context): String {
        val count = RedPacketListenerService.redCount
        if (count <= 0) return "reds=0 redAt=-"
        return "reds=$count redAt=${RedPacketListenerService.lastRedAt.ifEmpty { "-" }} " +
            "from=${RedPacketListenerService.lastFrom.ifEmpty { "-" }} " +
            "text=${RedPacketListenerService.lastText.ifEmpty { "-" }}"
    }

    private fun auto(ctx: Context, intent: Intent): String {
        val on = intent.getBooleanExtra("on", true)
        Prefs.set(ctx, Prefs.KEY_AUTO_GRAB, on)
        Trace.add("ADB 命令 auto：${if (on) "开启" else "关闭"}自动领取")
        val ready = on && AlertSender.isListenerEnabled(ctx) && RedPacketListenerService.connected &&
            RedPacketGrabService.isRunning && Launcher.canOverlay(ctx) && Prefs.autoOpen(ctx) &&
            wechatInstalled(ctx)
        return "auto=${flag(on)} ready=${flag(ready)} listener=${flag(AlertSender.isListenerEnabled(ctx))} " +
            "connected=${flag(RedPacketListenerService.connected)} a11y=${flag(RedPacketGrabService.isRunning)} " +
            "overlay=${flag(Launcher.canOverlay(ctx))} autoOpen=${flag(Prefs.autoOpen(ctx))}"
    }

    private fun claim(ctx: Context): String {
        if (!RedPacketGrabService.isRunning) {
            return "hit=0 error=a11y_not_running（请先开启无障碍自动领取）"
        }
        val res = RedPacketGrabService.scanNow()
        Trace.add("ADB 命令 claim：$res")
        return res
    }

    private fun openWechat(ctx: Context): String {
        if (!wechatInstalled(ctx)) return "ok=0 error=wechat_not_installed"
        val launch = ctx.packageManager.getLaunchIntentForPackage(WECHAT_PACKAGE)
            ?: return "ok=0 error=no_launcher"
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(launch)
            "ok=1 launched=$WECHAT_PACKAGE overlay=${flag(Launcher.canOverlay(ctx))}"
        } catch (e: Exception) {
            "ok=0 error=${e.javaClass.simpleName}"
        }
    }

    private fun fake(ctx: Context, intent: Intent): String {
        val from = str(intent, "from").ifEmpty { "命令测试" }
        val text = str(intent, "text").ifEmpty { "[微信红包] 恭喜发财，大吉大利" }
        val alert = intent.getBooleanExtra("alert", false)
        return RedPacketListenerService.simulate(ctx, from, text, alert)
    }

    /** 读取字符串参数：优先 ${key}64（Base64 UTF-8，规避 Windows 命令行中文乱码）。 */
    private fun str(intent: Intent, key: String): String {
        val b64 = intent.getStringExtra("${key}64")
        if (!b64.isNullOrEmpty()) {
            return try {
                String(Base64.decode(b64, Base64.DEFAULT), Charsets.UTF_8)
            } catch (_: Exception) {
                ""
            }
        }
        return intent.getStringExtra(key) ?: ""
    }

    private fun wechatInstalled(ctx: Context): Boolean = try {
        ctx.packageManager.getPackageInfo(WECHAT_PACKAGE, 0) != null
    } catch (_: Exception) {
        false
    }

    private fun flag(v: Boolean): Int = if (v) 1 else 0

    private fun clean(s: String): String =
        s.replace('\n', ' ').replace('\r', ' ').replace('"', '\'')
}
