package org.deskbaton.irprobe

import org.deskbaton.irprobe.Remote.Key.BLUETOOTH
import org.deskbaton.irprobe.Remote.Key.LINE1
import org.deskbaton.irprobe.ReturnPlan.Stage.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReturnTest {
    private val desk = Scenes()
    private val plan = ReturnPlan("mac", "win", true, 100)
    private val mac = Scenes.Report("mac", "win", 1, 100).apply {
        control = true
        wake = true
        peerOnline = true
        run = "a"
    }
    private val win = Scenes.Report("win", "mac", 5, 100).apply {
        control = true
        wake = true
        peerOnline = true
        run = "b"
        phase = "hdmi1_requested"
    }
    private var serial = 0L
    private var activate = 0L
    private var returned = 0L
    private var checkMac = 0L
    private var checkWin = 0L
    private var handoffs = 0

    init {
        desk.bind("mac", "macos", BLUETOOTH)
        desk.bind("win", "windows", LINE1)
        desk.received(win)
    }

    private val calls = ReturnPlan.Commands { pc, action, target ->
        val next = ++serial
        when (action) {
            "activate" -> {
                assertTrue("只准备一次选中的主机", pc === mac && activate == 0L && target == null)
                activate = next
            }
            "check" -> if (pc.id == "mac") checkMac = next else checkWin = next
            "return" -> {
                assertTrue("只从持棒端交棒一次", pc.id == "win" && target == "mac" && ++handoffs == 1)
                returned = next
            }
            else -> throw AssertionError(action)
        }
        next
    }

    private fun tick(now: Long) = plan.advance(desk, now, calls)

    private fun data(report: Scenes.Report, seq: Long, result: String, now: Long) {
        desk.received(report)
        plan.reply(report, seq, result, now)
        tick(now)
    }

    private fun search() {
        tick(110)
        assertTrue("不能靠另一台电脑猜测唤醒成功", plan.stage == CONNECTING && serial == 0L)
        desk.received(mac)
        tick(120)
        assertTrue("等待同一目标点亮输出", activate > 0 && plan.stage == PREPARING)
        data(mac, activate, "queued", 180)
        tick(1200)
        assertTrue("两端只读检查", checkMac > 0 && checkWin > 0 && returned == 0L && plan.stage == SEARCHING)
    }

    private fun wrongFirst() {
        search()
        win.holding = true
        data(win, 0, "ok", 1220)
        assertEquals("旧持棒快照不会产生切屏", 0L, returned)
        data(win, checkWin, "ok", 1250)
        assertEquals("目标也要完成新鲜复核", 0L, returned)
        data(mac, checkMac, "ok", 1290)
        assertTrue("先到另一台再请求交棒", returned > 0 && plan.stage == HANDOFF)
    }

    @Test
    fun independentWake() {
        val solo = Scenes()
        solo.bind("mac", "macos", BLUETOOTH)
        val only = ReturnPlan.wakeOnly("mac", 0)
        val computer = Scenes.Report("mac", "peer-not-connected", 42, 600).apply {
            control = true
            wake = true
        }
        var sent = 0L
        val one = ReturnPlan.Commands { pc, action, target ->
            assertTrue("只点亮授权的这台电脑", pc === computer && target == null && action == "activate")
            ++sent
        }
        only.advance(solo, 150, one)
        assertTrue("只唤醒仍需等目标通过身份验证", sent == 0L && only.stage == CONNECTING)
        solo.received(computer)
        only.advance(solo, 640, one)
        only.reply(computer, 1, "queued", 670)
        only.advance(solo, 700, one)
        only.advance(solo, 45000, one)
        assertTrue("不查画面、不交棒、不发音源", only.stage == PREPARED && only.finished() && sent == 1L)
        val revoked = ReturnPlan.wakeOnly("mac", 700)
        revoked.advance(solo, 800, one)
        computer.wake = false
        revoked.reply(computer, 2, "queued", 880)
        assertEquals("撤权时不接受迟到的回执", FAILED, revoked.stage)
        val blocked = ReturnPlan.wakeOnly("mac", 900)
        blocked.advance(solo, 950, one)
        assertTrue("只唤醒也需要单独授权", blocked.stage == FAILED && sent == 2L)
    }

    @Test
    fun onlyWindowsOnline() {
        val reversed = Scenes()
        reversed.bind("win", "windows", LINE1)
        reversed.bind("mac", "macos", BLUETOOTH)
        val windows = ReturnPlan("win", "mac", true, 0)
        val onlyWin = Scenes.Report("win", "mac", 1, 100).apply {
            run = "win-only"
            wake = true
            control = true
        }
        reversed.received(onlyWin)
        val commands = ReturnPlan.Commands { pc, action, dest ->
            assertTrue("Mac 离线时只找 Windows", pc === onlyWin && dest == null)
            if (action == "activate") 1L else 2L
        }
        windows.advance(reversed, 110, commands)
        windows.reply(onlyWin, 1, "recent", 120)
        windows.advance(reversed, 1300, commands)
        onlyWin.holding = true
        windows.reply(onlyWin, 2, "ok", 1450)
        windows.advance(reversed, 1450, commands)
        assertTrue("仅 Windows 在线也能返回 LINE 1", windows.stage == DONE && reversed.key(windows.target) == LINE1)
    }

    @Test
    fun targetHoldsDisplayWithoutAnotherHandoff() {
        search()
        mac.holding = true
        data(mac, 0, "ok", 1220)
        assertEquals("普通在线快照不足以同步", SEARCHING, plan.stage)
        data(mac, checkMac, "ok", 1240)
        assertTrue("直接到达，不重复交棒", plan.stage == DONE && handoffs == 0)
        tick(47000)
        assertTrue("完成状态不可重放", plan.stage == DONE && handoffs == 0)
    }

    @Test
    fun waitForBothSidesThenVerifyDestination() {
        wrongFirst()
        win.own = true
        win.request = 3
        win.phase = "confirming"
        win.holding = false
        win.busy = true
        data(win, returned, "accepted", 1370)
        val previous = checkMac
        mac.holding = true
        data(mac, 0, "ok", 1400)
        assertEquals("写入成功和目标心跳都不能提前发音源", HANDOFF, plan.stage)
        win.busy = false
        win.phase = "completed"
        data(win, 0, "ok", 1700)
        assertEquals("源端先确认，必须等目标上报本轮接棒", HANDOFF, plan.stage)
        val arrived = Scenes.Report("mac", "win", 3, 1800).apply {
            phase = "received"
            run = "a"
            wake = true
            control = true
            holding = true
        }
        data(arrived, 0, "ok", 1800)
        tick(3300)
        assertTrue("交棒完成后单独复核目标", plan.stage == VERIFYING && checkMac != previous)
        data(arrived, previous, "ok", 3340)
        assertTrue("过期回执不能驱动红外", plan.stage != DONE)
        data(arrived, checkMac, "ok", 3400)
        assertTrue("确认目标一次", plan.stage == DONE && handoffs == 1)
    }

    @Test
    fun rejectedHandoff() {
        wrongFirst()
        data(win, returned, "changed", 1360)
        assertEquals("不重试未受理的交棒", FAILED, plan.stage)
    }

    @Test
    fun permissionRevoked() {
        search()
        mac.wake = false
        tick(1350)
        assertEquals("撤权中止", FAILED, plan.stage)
    }

    @Test
    fun canceledBeforeReply() {
        search()
        plan.cancel()
        mac.holding = true
        data(mac, checkMac, "ok", 1520)
        assertEquals("取消后不再联动", CANCELED, plan.stage)
    }

    @Test
    fun unrelatedHandoff() {
        search()
        win.busy = true
        tick(1250)
        assertEquals("不能认领别人的交棒", FAILED, plan.stage)
    }

    @Test
    fun conflictingHolders() {
        search()
        mac.holding = true
        win.holding = true
        data(mac, checkMac, "ok", 1500)
        data(win, checkWin, "ok", 1520)
        assertTrue("双持棒不操作", plan.stage != DONE && handoffs == 0)
    }

    @Test
    fun timeout() {
        search()
        mac.holding = true
        data(mac, checkMac, "ok", 45100)
        assertTrue("过期不响", plan.stage == TIMEOUT && handoffs == 0)
    }

    @Test
    fun disconnection() {
        search()
        plan.disconnected("mac")
        tick(1400)
        assertEquals("已建立的会话丢失时停止", FAILED, plan.stage)
    }

    @Test
    fun revisionChangedDuringSearch() {
        search()
        val changed = Scenes.Report(mac.id, mac.peer, mac.revision + 1, 1350).apply {
            run = mac.run
            control = true
            wake = true
            holding = true
        }
        data(changed, checkMac, "ok", 1360)
        assertEquals("画面版本变化后旧请求失效", FAILED, plan.stage)
        assertEquals("不发起新的交棒", 0, handoffs)
    }

    @Test
    fun disconnectedPeers() {
        search()
        win.peerOnline = false
        win.holding = true
        data(win, checkWin, "ok", 1250)
        data(mac, checkMac, "ok", 1290)
        assertEquals("不能在电脑间连接断开时离线直切", 0, handoffs)
    }
}
