package org.deskbaton.irprobe

import org.deskbaton.irprobe.Remote.Key
import org.deskbaton.irprobe.Remote.Key.BLUETOOTH
import org.deskbaton.irprobe.Remote.Key.LINE1
import org.deskbaton.irprobe.Remote.Key.LINE2

internal class Scenes {
    companion object {
        const val FRESH = 3700L

        fun offlinePower(canWake: Boolean, requested: Boolean): String = when {
            requested -> "已请求睡眠"
            canWake -> "离线"
            else -> "未连接"
        }
    }

    enum class SleepState(val label: String, val hint: String) {
        READY("睡眠", "电脑状态已变化，请重新确认"),
        PERMISSION("需授权", "请在电脑的设备管理中开启「允许交棒」和「允许手机让本机睡眠」。"),
        HANDOFF("交棒中", "请等画面和键鼠交接完成后再试。"),
        TRANSFER("传输中", "请等文件传输结束后再让电脑睡眠。"),
        UPDATE("更新中", "请等更新安装完成后再让电脑睡眠。"),
        PROTECTED("保持唤醒", "准备接棒或网络唤醒时默认保护 60 秒。保护结束后可点「睡眠」。"),
        RECENT("已请求", "已请求睡眠，请等待电脑响应。"),
        CONFLICT("画面冲突", "两台电脑都报告正在显示，请在「设备与联动」刷新画面归属。"),
        UNKNOWN("待确认", "正在确认电脑能否睡眠，请稍候。"),
    }

    class Report(val id: String, val peer: String, val revision: Long, val received: Long) {
        var phase = ""
        var output = ""
        var run = ""
        var request = 0L
        var holding = false
        var conflict = false
        var busy = false
        var control = false
        var following = false
        var own = false
        var game = false
        var wake = false
        var peerOnline = false
        var sleep = false
        var sleepReady = false
        var sleepFailed = false
        var sleepBlock = ""
        var shareStatus = false
        var locked: Boolean? = null
        var ac: Boolean? = null
        var charging: Boolean? = null
        var battery: Int? = null

        fun fresh(now: Long): Boolean = now >= received && now - received < FRESH

        fun sleepState(now: Long): SleepState = when {
            !fresh(now) -> SleepState.UNKNOWN
            !control || !sleep -> SleepState.PERMISSION
            busy -> SleepState.HANDOFF
            conflict -> SleepState.CONFLICT
            sleepBlock == "handoff" -> SleepState.HANDOFF
            sleepBlock == "transfer" -> SleepState.TRANSFER
            sleepBlock == "update" -> SleepState.UPDATE
            sleepBlock == "protected" -> SleepState.PROTECTED
            sleepBlock == "recent" -> SleepState.RECENT
            sleepBlock.isEmpty() && sleepReady -> SleepState.READY
            else -> SleepState.UNKNOWN
        }

        fun canSleep(now: Long): Boolean = sleepState(now) == SleepState.READY

        fun mayConfirmSleep(initial: Report, now: Long): Boolean =
            canSleep(now) && id == initial.id && run == initial.run && peer == initial.peer &&
                revision == initial.revision && holding == initial.holding && wake == initial.wake

        fun powerDetails(): String {
            if (!shareStatus) return "未共享锁屏和电源状态"
            return buildList {
                locked?.let { add(if (it) "已锁屏" else "已解锁") }
                ac?.let { add(if (it) "接电" else "电池供电") }
                battery?.let { add("$it%") }
                if (charging == true) add("充电中")
            }.joinToString(" · ").ifEmpty { "电源状态未知" }
        }
    }

    private val slots = mutableMapOf<String, String>()
    private val bindings = mutableMapOf<String, Key>()
    private val reports = mutableMapOf<String, Report>()
    private val consumed = mutableMapOf<String, Long>()
    private var lastManual = -1L
    private var gameFrom = ""
    private var gameRun = ""
    private var gameSeq = 0L
    private var gameStarted = 0L

    fun bind(id: String, platform: String, key: Key) {
        require(key == LINE1 || key == LINE2 || key == BLUETOOTH)
        require(platform == "macos" || platform == "windows")
        val old = slots.put(platform, id)
        if (old != null && old != id) {
            disconnected(old)
            bindings.remove(old)
        }
        bindings[id] = key
    }

    fun unbind(id: String) {
        disconnected(id)
        slots.values.remove(id)
        bindings.remove(id)
    }

    fun id(platform: String): String? = slots[platform]
    fun key(id: String?): Key? = bindings[id]

    fun manual(now: Long) {
        lastManual = now
    }

    fun received(report: Report) {
        if (report.id in bindings) reports[report.id] = report
    }

    fun disconnected(id: String) {
        reports.remove(id)
        consumed.remove(id)
        if (id == gameFrom) gameSeq = 0
    }

    fun clear() {
        reports.clear()
        consumed.clear()
        gameSeq = 0
    }

    fun get(id: String?, now: Long): Report? = reports[id]?.takeIf { it.fresh(now) }

    fun busy(now: Long): Report? =
        reports.values.firstOrNull { it.fresh(now) && it.busy && it.phase != "receiving" }
            ?: reports.values.firstOrNull { it.fresh(now) && it.busy }

    fun holder(now: Long): Report? {
        var active: Report? = null
        for (report in reports.values) {
            if (!report.fresh(now)) continue
            if (report.conflict || report.busy || (active != null && report.holding)) return null
            if (report.holding) active = report
        }
        return active
    }

    fun canSwitch(from: Report?, target: String?, now: Long): Boolean =
        from != null && target != null && from === holder(now) && from.control &&
            target != from.id && target == from.peer && target in bindings

    fun canGame(from: Report?, now: Long): Boolean = from != null && from.game && canSwitch(from, from.peer, now)

    fun armGame(from: Report, seq: Long, now: Long) {
        gameFrom = from.id
        gameRun = from.run
        gameSeq = seq
        gameStarted = now
    }

    fun gameResult(reply: Report, seq: Long, result: String, now: Long): Key? {
        if (seq <= 0 || gameSeq != seq || gameFrom != reply.id || gameRun != reply.run) return null
        gameSeq = 0
        if (result != "hdmi1_requested" || result != reply.phase || !reply.game || !reply.control ||
            get(reply.id, now) !== reply || now < gameStarted || now - gameStarted >= 4000 ||
            lastManual >= gameStarted
        ) return null
        if (reports.values.any { it.fresh(now) && (it.busy || it.holding || it.conflict) }) return null
        return LINE2
    }

    fun hdmiRequested(now: Long): Boolean {
        var requested = false
        for (report in reports.values) {
            if (!report.fresh(now)) continue
            if (report.busy || report.holding || report.conflict) return false
            if (report.phase == "hdmi1_requested") requested = true
        }
        return requested
    }

    fun auto(from: Report, target: String, request: Long, now: Long, sentAt: Long, startedAt: Long): Key? {
        if (get(from.id, now) !== from || (!from.following && !from.own) || target != from.peer ||
            target !in bindings || from.id == target || request <= (consumed[from.id] ?: 0L)
        ) return null
        consumed[from.id] = request
        if (now - sentAt > 2000 || sentAt > now || lastManual >= startedAt) return null
        return key(target)
    }
}
