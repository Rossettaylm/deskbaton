package org.deskbaton.irprobe

import org.deskbaton.irprobe.ReturnPlan.Stage.*
import org.deskbaton.irprobe.Scenes.Report

// 只在前台保留一次用户点选。心跳能更新可用性，不能代替本轮输入源回读。
internal class ReturnPlan(
    val target: String,
    val other: String?,
    private val needsWake: Boolean,
    now: Long,
) {
    enum class Stage {
        CONNECTING, PREPARING, SEARCHING, HANDOFF, VERIFYING, PREPARED, DONE, FAILED, TIMEOUT, CANCELED,
    }

    fun interface Commands {
        fun send(pc: Report, action: String, target: String?): Long
    }

    companion object {
        fun wakeOnly(target: String, now: Long) = ReturnPlan(target, null, true, now)
    }

    private class Probe {
        var run: String? = null
        var revision = 0L
        var pending = 0L
        var next = 0L
        var checked = -1L
        private var held = false

        fun matches(report: Report): Boolean {
            if (run == null) {
                run = report.run
                revision = report.revision
            }
            return run == report.run && revision == report.revision
        }

        fun poll(report: Report, now: Long, calls: Commands) {
            if (pending != 0L || now < next) return
            pending = calls.send(report, "check", null)
            next = now + 2100
        }

        fun observe(report: Report, seq: Long, result: String, now: Long) {
            if (pending != seq || seq == 0L) return
            pending = 0
            checked = if (result == "ok" && !report.busy && !report.conflict) now else -1
            held = report.holding
        }

        fun fresh(report: Report, now: Long): Boolean =
            checked >= 0 && now >= checked && now - checked < 2700 && held == report.holding
    }

    val expires = now + 45_000
    var stage = CONNECTING
        private set
    private val to = Probe()
    private val from = Probe()
    private var activation = 0L
    private var transfer = 0L
    private var request = 0L

    fun onlyWake(): Boolean = other == null

    fun finished(): Boolean = when (stage) {
        PREPARED, DONE, FAILED, TIMEOUT, CANCELED -> true
        else -> false
    }

    fun cancel() {
        if (!finished()) stage = CANCELED
    }

    fun disconnected(id: String) {
        if (!finished() && ((target == id && to.run != null) || (id == other && from.run != null))) {
            stage = FAILED
        }
    }

    fun reply(report: Report, seq: Long, result: String, now: Long) {
        if (finished() || now >= expires || seq == 0L) return
        when {
            stage == PREPARING && target == report.id && seq == activation -> {
                if ((result != "queued" && result != "recent") || !report.wake || !report.control ||
                    !to.matches(report)
                ) {
                    stage = FAILED
                    return
                }
                if (onlyWake()) {
                    stage = PREPARED
                    return
                }
                stage = SEARCHING
                to.next = now + 900
                from.next = to.next
            }
            stage == HANDOFF && other == report.id && seq == transfer -> {
                if (result != "accepted" || !report.own || report.request == 0L) stage = FAILED
                else request = report.request
            }
            stage == SEARCHING || stage == VERIFYING -> when (report.id) {
                target -> to.observe(report, seq, result, now)
                other -> from.observe(report, seq, result, now)
            }
        }
    }

    fun advance(scenes: Scenes, now: Long, calls: Commands) {
        if (finished()) return
        if (now >= expires) {
            stage = TIMEOUT
            return
        }
        val dest = scenes.get(target, now)
        if (onlyWake()) {
            if (dest == null) return
            if (!dest.wake || !dest.control || dest.busy || !to.matches(dest)) stage = FAILED
            else if (stage == CONNECTING) activate(dest, calls)
            return
        }
        val source = scenes.get(other, now)
        if ((dest != null && (!dest.control || other != dest.peer || (needsWake && !dest.wake))) ||
            (source != null && (!source.control || target != source.peer))
        ) {
            stage = FAILED
            return
        }
        if (stage == HANDOFF || stage == VERIFYING) {
            confirm(scenes, dest, source, now, calls)
            return
        }
        if (scenes.busy(now) != null || (source != null && !from.matches(source)) ||
            (dest != null && !to.matches(dest))
        ) {
            stage = FAILED
            return
        }
        if (dest == null || stage == PREPARING) return
        if (stage == CONNECTING) {
            if (dest.wake && !dest.holding) {
                activate(dest, calls)
                return
            }
            stage = SEARCHING
        }
        val holder = scenes.holder(now)
        if (to.fresh(dest, now) && holder === dest) {
            stage = DONE
            return
        }
        if (source != null && holder === source && from.fresh(source, now) && to.fresh(dest, now) &&
            dest.peerOnline && source.peerOnline && scenes.canSwitch(source, target, now)
        ) {
            transfer = calls.send(source, "return", target)
            stage = if (transfer == 0L) FAILED else HANDOFF
            return
        }
        to.poll(dest, now, calls)
        if (source != null) from.poll(source, now, calls)
    }

    private fun activate(dest: Report, calls: Commands) {
        activation = calls.send(dest, "activate", null)
        stage = if (activation == 0L) FAILED else PREPARING
    }

    private fun confirm(scenes: Scenes, dest: Report?, source: Report?, now: Long, calls: Commands) {
        if (request == 0L || source == null || dest == null) return
        if (!source.own || request != source.request || from.run != source.run || to.run != dest.run) {
            stage = FAILED
            return
        }
        if (source.busy || dest.busy) return
        if (source.phase != "completed") {
            stage = FAILED
            return
        }
        if (stage == HANDOFF) {
            // 两条 TLS 连接独立到达，源端完成时目标可能仍是交棒前的快照。
            if (dest.revision == to.revision) return
            if (dest.phase != "received") {
                stage = FAILED
                return
            }
            stage = VERIFYING
            to.checked = -1
            to.pending = 0
            to.revision = dest.revision
        }
        when {
            !to.matches(dest) -> stage = FAILED
            to.fresh(dest, now) && scenes.holder(now) === dest -> stage = DONE
            else -> to.poll(dest, now, calls)
        }
    }
}
