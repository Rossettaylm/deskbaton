package org.deskbaton.irprobe

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import org.deskbaton.irprobe.Remote.Key.*
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SceneTest {
    @Test
    fun wakePacket() {
        val packet = requireNotNull(WakePacket.magic("02:11:22:33:44:55"))
        assertEquals("标准 WoL 长度", 102, packet.size)
        assertEquals("WoL 同步头", "ffffffffffff", Wire.hex(packet.copyOf(6)))
        for (i in 6 until packet.size step 6) {
            assertEquals("只唤醒目标网卡", "021122334455", Wire.hex(packet.copyOfRange(i, i + 6)))
        }
        for (bad in listOf(
            "", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "01:00:00:00:00:01",
            "0A:GG:0D:00:00:01", "00:11:22:33:44",
        )) {
            assertNull("拒绝无效、组播和广播的网卡地址", WakePacket.magic(bad))
        }
        val ip = byteArrayOf(10, 2, 3, 170.toByte())
        val broadcast = WakePacket.broadcast(ip, 26, "10.2.3.145")
        assertArrayEquals("按手机的掩码算广播地址", byteArrayOf(10, 2, 3, 191.toByte()), broadcast)
        for (bad in listOf(
            "8.8.8.8", "10.2.3.002", "10.2.3.70", "10.2.3.128", "10.2.3.191", "10.2.3.170", "example.org",
        )) {
            assertNull("拒绝非本网段主机 $bad", WakePacket.broadcast(ip, 26, bad))
        }
        assertNull("拒绝无效子网", WakePacket.broadcast(ip, 0, "10.2.3.145"))
        assertNull("拒绝点对点", WakePacket.broadcast(ip, 32, "10.2.3.145"))
        assertNull("只处理本地 IPv4", WakePacket.broadcast(ByteArray(16), 24, "10.2.3.145"))
    }

    @Test
    fun sleepAvailability() {
        val pc = Scenes.Report("win", "mac", 1, 0)
        pc.control = true
        assertEquals("缺权限", "需授权", pc.sleepState(1).label)
        pc.sleep = true
        for ((block, label) in mapOf(
            "handoff" to "交棒中", "transfer" to "传输中", "update" to "更新中", "protected" to "保持唤醒",
            "recent" to "已请求", "future" to "待确认", "" to "待确认",
        )) {
            pc.sleepBlock = block
            assertTrue("睡眠原因 $block", pc.sleepState(1).label == label && !pc.canSleep(1))
        }
        pc.sleepBlock = "protected"
        pc.sleepReady = true
        assertTrue("保护优先，不在手机计时解锁", !pc.canSleep(1) && "60 秒" in pc.sleepState(1).hint)
        pc.sleepBlock = ""
        pc.conflict = true
        assertTrue("持棒冲突", pc.sleepState(1).label == "画面冲突" && !pc.canSleep(1))
        pc.conflict = false
        pc.busy = true
        assertEquals("交棒时不显示可用", "交棒中", pc.sleepState(1).label)
        pc.busy = false
        assertTrue("电脑解除保护后可睡眠", pc.sleepState(1).label == "睡眠" && pc.canSleep(1))
        assertFalse("过期状态不可用", pc.canSleep(Scenes.FRESH))
    }

    @Test
    fun operationFeedback() {
        assertTrue("同步音箱复核画面时不新增场景提示行", Feedback.sceneNotice("check").isEmpty())
        for (command in listOf("switch", "game", "sleep")) {
            assertTrue("继续显示操作进度 $command", Feedback.sceneNotice(command).isNotEmpty())
        }
        val protection = Feedback.sleepBlocked("Windows", Scenes.SleepState.PROTECTED)
        assertTrue(
            "睡眠受限说明目标、保护期和下一步",
            "Windows" in protection.title && "保持唤醒" in protection.title && "默认" in protection.detail &&
                "60 秒" in protection.detail && "睡眠" in protection.detail,
        )
        assertEquals(
            "提交未被受理时不能显示已请求睡眠",
            Feedback.Kind.ERROR,
            Feedback.sleepBlocked("Mac", Scenes.SleepState.READY).kind,
        )
        for (key in listOf(DOWN, UP, MUTE)) {
            assertEquals("连续按键仅在音箱回显", Feedback.Kind.RECEIPT, Feedback.infrared(key, true, "").kind)
            assertEquals("红外失败仍需提示", Feedback.Kind.ERROR, Feedback.infrared(key, false, "").kind)
        }
        val manual = Feedback.infrared(LINE2, true, "")
        assertTrue(
            "单独选音源仅确认已发送",
            manual.kind == Feedback.Kind.SUCCESS && "已发送" in manual.title && "HDMI" !in manual.title,
        )
        assertTrue("长说明预留阅读时间", protection.duration() > manual.duration())
        val game = Feedback.infrared(LINE2, true, "game")
        assertTrue("同一条提示区分画面请求和音箱发送", "已请求 HDMI 1" in game.title && "已发送 LINE 2" in game.title)
        val failed = Feedback.infrared(LINE2, false, "game")
        assertTrue("联动失败可单独重试", failed.kind == Feedback.Kind.ERROR && "LINE 2" in failed.detail)
        val returned = Feedback.infrared(BLUETOOTH, false, "mac")
        assertTrue("回程画面已确认时仅提示补发音源", "Mac 已接管" in returned.title && "同步音箱" in returned.detail)
    }

    @Test
    fun manualAddress() {
        val pc = requireNotNull(Wire.manualAddress(" 10.0.2.2:65535 "))
        assertTrue("手动配对使用指定端口，无需 DNS", pc.isUnresolved && pc.hostString == "10.0.2.2" && pc.port == 65535)
        assertEquals("缺省端口", 47800, Wire.manualAddress("192.168.1.4")?.port)
        for (bad in listOf(
            "", "a", "1.1.1.1", "10.2.3.400", "10.0.2.2:", "10.0.2.2:0",
            "10.0.2.2:65536", "10.0.2.2:+8", "10.0.2.2:22:33", "10.0.2.2:99999999999",
        )) {
            assertNull("地址无效时留在输入框 $bad", Wire.manualAddress(bad))
        }
    }

    @Test
    fun sleepConfirmationAndPowerDetails() {
        val idle = Scenes.Report("mac", "win", 7, 100)
        idle.run = "a"
        idle.control = true
        assertFalse("切屏权限不能代替睡眠权限", idle.canSleep(101))
        idle.sleep = true
        idle.sleepReady = true
        assertTrue("只允许新鲜状态", idle.canSleep(101) && !idle.canSleep(4000))
        val refreshed = Scenes.Report("mac", "win", 7, 200).apply {
            run = "a"
            sleep = true
            sleepReady = true
            control = true
        }
        assertTrue("同一台电脑确认睡眠", refreshed.mayConfirmSleep(idle, 210))
        refreshed.holding = true
        assertFalse("画面归属改变取消", refreshed.mayConfirmSleep(idle, 210))
        refreshed.holding = false
        refreshed.busy = true
        assertFalse("交棒中拒绝", refreshed.mayConfirmSleep(idle, 210))
        refreshed.busy = false
        refreshed.sleepReady = false
        assertFalse("临时保护阻止睡眠", refreshed.mayConfirmSleep(idle, 210))
        refreshed.sleepReady = true
        refreshed.locked = true
        refreshed.battery = 82
        assertTrue("未授权隐藏详细状态", "82" !in refreshed.powerDetails())
        refreshed.shareStatus = true
        val details = refreshed.powerDetails()
        assertTrue("未知供电不能推断", "已锁屏" in details && "82%" in details && "接电" !in details)
        refreshed.run = "b"
        assertFalse("重启后不重放", refreshed.mayConfirmSleep(idle, 210))
        assertTrue("普通断线不推断睡眠", "睡眠" !in Scenes.offlinePower(true, false))
        assertTrue("保留请求线索", "已请求" in Scenes.offlinePower(true, true))
    }

    @Test
    fun wireFormat() {
        fun filled(b: Byte) = ByteArray(32) { b }
        assertEquals("配对协议", "956131", Wire.code(filled(1), filled(2), filled(3), filled(4)))
        assertEquals("手机睡眠协议版本", 12, Wire.VERSION)
        assertEquals("证书指纹", "00010aff", Wire.hex(byteArrayOf(0, 1, 10, -1)))
        val out = ByteArrayOutputStream()
        Wire.send(out, "一")
        assertEquals("帧头与长度", "000000050400e4b880", Wire.hex(out.toByteArray()))
        assertEquals("中文帧解码", "一", Wire.read(ByteArrayInputStream(out.toByteArray())))
        for (frame in listOf(
            byteArrayOf(0, 0, 0, 2, 0, 0), byteArrayOf(0, 0, 0, 2, 4, 1),
            byteArrayOf(0, 0, 0, 1), byteArrayOf(0, 1, 0, 0),
        )) {
            assertThrows("接受了非法帧", IOException::class.java) { Wire.read(ByteArrayInputStream(frame)) }
        }
        assertTrue(
            "仅允许局域网地址",
            Wire.local("192.168.0.2") && !Wire.local("8.8.8.8") && !Wire.local("127.0.0.1") &&
                !Wire.local("10.10.256.1") && !Wire.local("fake.local"),
        )
    }

    @Test
    fun wireLimitsUseUtf8ByteLength() {
        val limit = "一".repeat(1365) + "a"
        val out = ByteArrayOutputStream()
        Wire.send(out, limit)
        assertEquals(limit, Wire.read(ByteArrayInputStream(out.toByteArray())))
        assertThrows(IOException::class.java) { Wire.send(out, limit + "b") }
        val truncated = out.toByteArray().copyOf(out.size() - 1)
        assertThrows(IOException::class.java) { Wire.read(ByteArrayInputStream(truncated)) }
        val nonce = ByteArray(32) { (it * 13).toByte() }
        assertArrayEquals(nonce, Wire.bytes(Wire.hex(nonce)))
        for (invalid in listOf("ab".repeat(31), "aa".repeat(33), "FF".repeat(32), "zz".repeat(32))) {
            assertThrows(IOException::class.java) { Wire.bytes(invalid) }
        }
    }

    private fun paired() = Scenes().apply {
        bind("win", "windows", LINE1)
        bind("mac", "macos", BLUETOOTH)
    }

    @Test
    fun sceneControlAndAutomaticAudio() {
        val desk = paired()
        val a = Scenes.Report("win", "mac", 17, 5000).apply {
            holding = true
            following = true
            control = true
        }
        desk.received(a)
        assertTrue("持棒方可请求离线目标", desk.holder(5300) === a && desk.canSwitch(a, "mac", 5300))
        assertFalse("仅限授权目标", desk.canSwitch(a, "other", 5300))
        assertFalse("交棒权限不隐含 HDMI 权限", desk.canGame(a, 5300))
        a.game = true
        assertTrue("只有唯一持棒端允许固定 HDMI 1", desk.canGame(a, 5300))
        assertNull("过期不推断", desk.holder(12000))
        val b = Scenes.Report("mac", "win", 14, 5010)
        b.holding = true
        desk.received(b)
        assertNull("双持棒冲突", desk.holder(5300))
        assertFalse("冲突时禁止 HDMI 1", desk.canGame(a, 5300))
        b.holding = false
        a.busy = true
        assertNull("切换中不可同步", desk.holder(5300))
        a.busy = false
        assertEquals("首次发射", BLUETOOTH, desk.auto(a, "mac", 1, 5500, 5480, 5000))
        assertNull("去重", desk.auto(a, "mac", 1, 5510, 5490, 5000))
        desk.manual(5900)
        assertNull("手动选源优先", desk.auto(a, "mac", 2, 6100, 6070, 5700))
        assertNull("旧包不重放", desk.auto(a, "mac", 3, 8100, 6010, 6000))
        assertEquals("下一轮自动恢复", BLUETOOTH, desk.auto(a, "mac", 4, 8200, 8190, 8010))
        assertNull("不能给错误目标发码", desk.auto(a, "win", 5, 8250, 8210, 8010))
        assertNull("未配对拒绝", desk.auto(a, "other", 6, 8300, 8240, 8010))
        desk.disconnected("win")
        assertTrue("退后台或断线", desk.holder(8510) == null && desk.auto(a, "mac", 7, 8510, 8500, 8300) == null)
        assertFalse("不接受旧会话", desk.canSwitch(a, "mac", 8510))
        assertTrue("本地映射", desk.key("win") == LINE1 && desk.key("mac") == BLUETOOTH)
        assertThrows("音量不允许自动联动", IllegalArgumentException::class.java) { desk.bind("x", "macos", UP) }
    }

    @Test
    fun staleReportsAndOverriddenCommandsStayInvalid() {
        val desk = paired()
        fun report() = Scenes.Report("win", "mac", 1, 500).apply {
            control = true
            holding = true
            following = true
        }
        val old = report()
        val current = report()
        desk.received(old)
        desk.received(current)
        assertFalse("只有当前快照能发起交棒", desk.canSwitch(old, "mac", 550))
        assertNull("丢弃被替换的回执", desk.auto(old, "mac", 1, 550, 530, 510))
        desk.manual(560)
        assertNull("手动选源覆盖同时开始的操作", desk.auto(current, "mac", 1, 610, 600, 560))
        assertNull("同一请求更新发送时间也不能重放", desk.auto(current, "mac", 1, 620, 610, 570))
        assertEquals("下一次独立操作仍可联动", BLUETOOTH, desk.auto(current, "mac", 2, 630, 620, 590))
        desk.bind("new-mac", "macos", BLUETOOTH)
        assertFalse("更换配对后旧目标失效", desk.canSwitch(current, "mac", 650))
        assertNull("旧目标不能再联动", desk.auto(current, "mac", 3, 660, 650, 640))
    }

    @Test
    fun gameRequiresCurrentReply() {
        val desk = paired()
        val game = Scenes.Report("win", "mac", 21, 9200).apply {
            game = true
            control = true
            run = "test"
            phase = "hdmi1_requested"
        }
        desk.received(game)
        assertFalse("已离开电脑，不重复触发", desk.canGame(game, 9300))
        desk.armGame(game, 6, 9000)
        assertNull("写入失败绝不选源", desk.gameResult(game, 6, "failed", 9300))
        desk.armGame(game, 7, 9000)
        assertNull("其他请求不发", desk.gameResult(game, 8, "hdmi1_requested", 9300))
        assertEquals("成功写入只允许 LINE 2", LINE2, desk.gameResult(game, 7, "hdmi1_requested", 9300))
        assertNull("不重复", desk.gameResult(game, 7, "hdmi1_requested", 9400))
        desk.armGame(game, 8, 9200)
        desk.manual(9250)
        assertNull("尊重用户手动选源", desk.gameResult(game, 8, "hdmi1_requested", 9500))
        desk.armGame(game, 9, 9600)
        desk.clear()
        desk.received(game)
        assertNull("退后台只展示历史，不能补发", desk.gameResult(game, 9, "hdmi1_requested", 9800))
        assertTrue("未确认电脑时保留返回提示", desk.hdmiRequested(9800))
        desk.armGame(game, 10, 5000)
        assertNull("超时不发", desk.gameResult(game, 10, "hdmi1_requested", 9900))
        desk.armGame(game, 11, 9800)
        game.run = "another"
        assertNull("进程变化不发", desk.gameResult(game, 11, "hdmi1_requested", 9900))
        desk.armGame(game, 12, 9800)
        desk.disconnected("win")
        desk.received(game)
        assertNull("重连不发", desk.gameResult(game, 12, "hdmi1_requested", 9900))
        desk.armGame(game, 13, 9800)
        game.holding = true
        assertTrue(
            "已返回电脑时忽略旧 HDMI 回包",
            !desk.hdmiRequested(9900) && desk.gameResult(game, 13, "hdmi1_requested", 9900) == null,
        )
    }
}
