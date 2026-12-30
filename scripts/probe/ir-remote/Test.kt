package org.deskbaton.irprobe

import java.io.File
import java.io.IOException
import org.deskbaton.irprobe.Remote.Key.*

object Test {
    private fun verify(p: IntArray, key: Enum<*>, expected: Long) {
        check(p.size == 67 && p[0] == 9000 && p[1] == 4500 && p[66] == 562 && Nec.HZ == 38000)
        var result = 0L
        for (i in 2 until 66 step 2) {
            check(p[i] == 562 && (p[i+1] == 562 || p[i+1] == 1687))
            result = (result shl 1) + if (p[i+1] > 1000) 1 else 0
        }
        check(result == expected)
        System.out.printf("%s %08X OK%n", key, result)
    }

    private fun candidateCodes(r: Remote) {
        check(Remote.Key.entries.size == 6)
        check(!File("assets/rc12b.properties").exists())
        val good = File("probe-assets/rc12b.properties").readText(Charsets.US_ASCII)
        val t = Trial(r, good.byteInputStream())
        check(t.code(Trial.Key.POWER_B) == "00")
        verify(t.pattern(Trial.Key.PREVIOUS), Trial.Key.PREVIOUS, 0x08E722DDL)
        verify(t.pattern(Trial.Key.PLAY_PAUSE), Trial.Key.PLAY_PAUSE, 0x08E7FA05L)
        verify(t.pattern(Trial.Key.NEXT), Trial.Key.NEXT, 0x08E7BA45L)
        verify(t.pattern(Trial.Key.SOUND_A), Trial.Key.SOUND_A, 0x08E758A7L)
        verify(t.pattern(Trial.Key.SOUND_B), Trial.Key.SOUND_B, 0x08E7D827L)
        verify(t.pattern(Trial.Key.POWER_A), Trial.Key.POWER_A, 0x08E7629DL)
        verify(t.pattern(Trial.Key.POWER_B), Trial.Key.POWER_B, 0x08E700FFL)
        for (bad in listOf("", good.replace("PREVIOUS=44", ""),
            good.replace("44", "0D"), good.replace("44", "5f"), good.replace("44", "4"),
            good.replace("44", "FF0"), good.replace("44", "zz"), good + "\nOTHER=98",
            good + "\nPREVIOUS=22")) {
            try {
                Trial(r, bad.byteInputStream())
                throw AssertionError("接受了无效的候选配置")
            } catch (_: IOException) {}
        }
    }

    private fun loadRemote() = File("assets/edifier.properties").inputStream().use { Remote(it) }

    private fun singlePress() {
        val r = loadRemote()
        val t = File("probe-assets/rc12b.properties").inputStream().use { Trial(r, it) }
        check(t.choose(Trial.Key.PREVIOUS, 0) == null)
        r.setForeground(true)
        val early = t.choose(Trial.Key.PREVIOUS, 100)
        check(t.confirm(early, 599) < 0)
        val replaced = t.choose(Trial.Key.NEXT, 600)
        val current = t.choose(Trial.Key.PLAY_PAUSE, 700)
        check(t.confirm(replaced, 1200) < 0)
        val playing = t.confirm(current, 1200)
        check(r.current(playing))
        check(r.press(UP, 2500) < 0)
        r.finish()
        check(t.confirm(current, 2600) < 0)
        val canceled = t.choose(Trial.Key.SOUND_A, 3000)
        t.cancel()
        check(t.confirm(canceled, 3600) < 0)
        val expired = t.choose(Trial.Key.SOUND_B, 4000)
        check(t.confirm(expired, 19000) < 0)
        val old = t.choose(Trial.Key.POWER_A, 20000)
        r.setForeground(false)
        r.setForeground(true)
        check(t.confirm(old, 20900) < 0)

        val line = r.press(LINE1, 22000)
        check(r.current(line))
        val busy = t.choose(Trial.Key.NEXT, 22200)
        check(t.confirm(busy, 22900) < 0)
        r.finish()
        check(t.confirm(busy, 23500) < 0)
        val sound = t.choose(Trial.Key.SOUND_B, 24000)
        check(r.current(t.confirm(sound, 24500)))
        r.finish()
        check(r.press(DOWN, 25499) < 0)
        for (key in listOf(Trial.Key.POWER_A, Trial.Key.POWER_B)) {
            val now = if (key == Trial.Key.POWER_A) 25500L else 30500L
            val power = t.choose(key, now)
            val pending = t.confirm(power, now + 500)
            check(r.current(pending))
            r.setForeground(false)
            check(!r.current(pending))
            r.finish()
            r.setForeground(true)
            check(t.confirm(t.choose(Trial.Key.POWER_A, now + 1000), now + 3499) < 0)
            check(r.press(DOWN, now + 3500) >= 0)
            r.finish()
        }
        println("候选改选、取消、超时、忙时丢弃、单次确认、待机冷却与失焦 OK")
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val r = loadRemote()
        verify(r.pattern(LINE1), LINE1, 0x08E7B04FL)
        verify(r.pattern(LINE2), LINE2, 0x08E7A857L)
        verify(r.pattern(BLUETOOTH), BLUETOOTH, 0x08E73AC5L)
        verify(r.pattern(DOWN), DOWN, 0x08E7E21DL)
        verify(r.pattern(MUTE), MUTE, 0x08E7827DL)
        verify(r.pattern(UP), UP, 0x08E7609FL)
        candidateCodes(r)
        singlePress()
        for (bad in listOf("", "LINE1=0DD", "LINE1=15\nLINE2=15", "LINE1=XY")) {
            try {
                Remote(bad.byteInputStream())
                throw AssertionError()
            } catch (_: IOException) {}
        }
        check(r.press(UP, 0) < 0)
        r.setForeground(true)
        val down = r.press(DOWN, 0)
        check(r.current(down) && r.press(UP, 400) < 0)
        r.finish()
        check(r.press(UP, 100) < 0 && r.press(UP, 200) >= 0)
        r.finish()
        val mute = r.press(MUTE, 400)
        check(r.current(mute))
        r.finish()
        check(r.press(MUTE, 950) < 0 && r.press(MUTE, 1400) >= 0)
        r.finish()
        val pending = r.press(LINE1, 2000)
        r.setForeground(false)
        check(!r.current(pending))
        r.finish()
        check(r.press(BLUETOOTH, 3000) < 0)
        r.setForeground(true)
        check(!r.current(pending) && r.press(LINE2, 4000) >= 0)
        println("配置校验、前台限制、按键间隔、忙时丢弃与旧会话失效 OK")
    }
}
