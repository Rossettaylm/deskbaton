package org.deskbaton.irprobe

import org.deskbaton.irprobe.ReturnPlan.Stage

internal fun ReturnPlan.submitted() = stage == Stage.HANDOFF || stage == Stage.VERIFYING

/** 一次渲染共享同一时刻，避免跨越报告有效期时各卡片判断不一致。 */
internal class HomeProjection(
    private val scenes: Scenes,
    private val computers: Connections,
    private val irError: String?,
    private val now: Long,
    private val plan: ReturnPlan?,
) {
    private val holder = scenes.holder(now)
    private val busy = scenes.busy(now)
    private val infrared = irError == null

    fun enabled(platform: String): Boolean {
        val id = scenes.id(platform)
        if (plan != null) return plan.target == id
        if (busy != null) return false
        if (id == null) return true
        if (holder == null) {
            return computers.size == 2 && (scenes.get(id, now)?.control ?: computers.canWake(id))
        }
        return if (holder.id == id) infrared else scenes.canSwitch(holder, id, now)
    }

    fun state(operation: String?, missedTarget: String?, wakeSent: Boolean, speaker: SpeakerState?): HomeState {
        val mac = holder != null && holder.id == scenes.id("macos")
        val ready = holder != null && holder.following && scenes.key(holder.peer) != null && infrared
        val missed = holder != null && holder.id == missedTarget && infrared
        val pending = operation?.let { Feedback.sceneNotice(it) }.orEmpty()
        val available = pending.isEmpty() && busy == null && plan == null
        val canGame = plan == null && pending.isEmpty() && scenes.canGame(holder, now)
        val requested = scenes.hdmiRequested(now) && pending.isEmpty()
        val gameInfo = when {
            plan != null -> if (plan.onlyWake()) "正在唤醒电脑" else "等待返回电脑"
            canGame -> "先用手柄唤醒"
            requested -> "已请求 HDMI 1"
            !available -> "请稍候"
            computers.size < 2 -> "请先配对电脑"
            holder == null -> "等待画面确认"
            else -> "需授权 HDMI 1"
        }
        var badge = when {
            missed -> "音箱待同步"
            ready -> "联动就绪"
            else -> "独立控制"
        }
        var route = when {
            !available -> "等待画面确认"
            holder == null -> if (infrared) "离线红外遥控" else "红外不可用"
            mac -> "Mac 对应蓝牙"
            else -> "Windows 对应 LINE 1"
        }
        var message = when {
            busy != null -> progress(busy.phase)
            pending.isNotEmpty() -> pending
            missed -> "当前为 " + (if (mac) "Mac" else "Windows") + "，音源指令尚未发送。"
            else -> ""
        }
        when {
            plan != null -> {
                val name = if (plan.target == scenes.id("macos")) "Mac" else "Windows"
                badge = when {
                    plan.onlyWake() || plan.stage == Stage.CONNECTING -> "正在唤醒"
                    plan.submitted() -> "正在交棒"
                    else -> "等待画面"
                }
                route = if (plan.onlyWake()) "保留当前音源" else "等待 $name 接管"
                message = returnMessage(plan.stage, name, wakeSent)
            }
            requested -> {
                route = "已请求 HDMI 1"
                badge = "已请求切换"
            }
            holder == null && busy == null && computers.size == 2 -> {
                val ids = listOf(scenes.id("macos"), scenes.id("windows"))
                val online = ids.any { scenes.get(it, now) != null }
                badge = when {
                    online -> "画面待确认"
                    ids.any(computers::canWake) -> "可唤醒电脑"
                    else -> "独立控制"
                }
                route = if (online) "尚未确认当前电脑" else "电脑未连接"
            }
        }
        return HomeState(
            irError = irError,
            mac = card("macos", "USB-C · 蓝牙", available),
            win = card("windows", "DP · LINE 1", available),
            holder = holder?.let { if (mac) "macos" else "windows" },
            canGame = canGame, gameInfo = gameInfo, badge = badge, target = route,
            canSync = holder != null && infrared && operation == null && available,
            checking = operation == "check" && holder != null, message = message, speaker = speaker,
        )
    }

    private fun card(platform: String, path: String, available: Boolean): CardState {
        val enabled = (available || plan != null) && enabled(platform)
        val id = scenes.id(platform) ?: return CardState(enabled, path)
        val pc = scenes.get(id, now)
        val current = pc != null && pc === holder
        val requested = computers.requestedSleep(id)
        val pending = plan?.takeIf { it.target == id }
        var detail = path
        var status: String
        var tone: Tone
        val icon: Int
        val label: String
        if (pc == null) {
            val wake = computers.canWake(id)
            detail = Scenes.offlinePower(wake, requested)
            status = when {
                !enabled || pending != null -> if (wake) "可单独唤醒" else "唤醒地址未保存"
                wake -> "唤醒并切换"
                platform == "windows" -> "直切 DP"
                else -> "尝试唤醒并切换"
            }
            tone = if (enabled) Tone.ACCENT else Tone.SUB
            icon = if (wake) R.drawable.wake else R.drawable.guide
            label = if (wake) "仅唤醒" else "设备详情"
        } else {
            val locked = pc.locked == true
            status = if (current) "当前画面" else if (locked) "已锁屏" else "在线"
            if (current && locked) detail = "已锁屏"
            if (pc.battery != null) status += " · ${pc.battery}%"
            else if (!current && enabled && pending == null) status += " · 点击切换"
            tone = if (current) Tone.ACCENT else Tone.GREEN
            val sleep = pc.sleepState(now)
            icon = if (sleep == Scenes.SleepState.READY && !requested) R.drawable.sleep else R.drawable.guide
            label = if (requested) "已请求睡眠" else sleep.label
        }
        if (pending != null) {
            val seconds = ((pending.expires - now + 999) / 1000).coerceAtLeast(0)
            status = "$seconds 秒 · " + if (pending.submitted()) "停止跟随" else "点此取消"
            tone = Tone.ACCENT
        }
        return CardState(enabled, detail, status, current, tone, PowerState(icon, label, available && !(requested && pc != null)))
    }

    private fun progress(phase: String) = when (phase) {
        "waking" -> "正在唤醒目标电脑…"
        "reconnecting" -> "等待目标电脑重新连接…"
        "preparing" -> "正在准备交接键鼠…"
        "switching" -> "正在切换显示器…"
        "selecting_hdmi1" -> "正在请求 HDMI 1…"
        "confirming", "receiving" -> "等待目标电脑确认画面…"
        else -> "正在确认当前电脑…"
    }

    private fun returnMessage(stage: Stage, name: String, sent: Boolean) = when (stage) {
        Stage.CONNECTING -> if (sent) "已发唤醒信号，等待 $name 上线…" else "正在唤醒 $name…"
        Stage.PREPARING -> "正在准备 $name 的显示输出…"
        Stage.HANDOFF -> "已找到另一台电脑，正在交给 $name…"
        Stage.VERIFYING -> "正在确认 $name 的画面…"
        else -> if (holder != null) "$name 已在线，正在核对显示器输入…"
            else "$name 已在线，请让 Switch 休眠。未自动切回时，按显示器按键选 " +
                (if (name == "Mac") "USB-C" else "DP") + "。"
    }
}
