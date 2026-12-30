package org.deskbaton.speakerble

import java.io.File
import java.io.IOException
import org.deskbaton.speakerble.Check.Phase.*

object Test {
    private var checks = 0

    private fun expect(ok: Boolean) {
        check(ok) { "断言失败 ${checks + 1}" }
        checks++
    }

    private fun parse(text: String) = Profile(text.byteInputStream(Charsets.US_ASCII))

    private fun profiles() {
        val source = File("assets/r1700bt.properties").readText(Charsets.US_ASCII)
        val p = parse(source)
        expect(p.advertisement.toString().equals("0000c400-0000-1000-8000-00805f9b34fb"))
        expect(p.service.toString().equals("4809c401-1a48-11e9-ab14-d663bd873d93"))
        for (bad in listOf("", "service=" + p.service, source + "\n" + source,
                source.replace("0000c400", "1"), source.replace("4809c401", "zzzzzzzz"),
                source.replace("service=", "address="), source + "\nunknown=12",
                source.replace(p.service.toString(), p.advertisement.toString()),
                source.replace(p.advertisement.toString(), "00000000-0000-0000-0000-000000000000"))) {
            try {
                parse(bad)
                throw AssertionError("接受了无效配置")
            } catch (_: IOException) {
                checks++
            }
        }
    }

    private fun find(c: Check<String>, now: Long): Int {
        val id = c.start(now)
        c.hit(id, "a", now + 1)
        c.hit(id, String(charArrayOf('a')), now + 200)
        c.tick(id, now + 7999)
        expect(c.phase == SCANNING && c.select(id, now + 7999) == null)
        c.tick(id, now + 8000)
        expect(c.phase == FOUND && c.active())
        return id
    }

    @JvmStatic
    fun main(args: Array<String>) {
        profiles()
        val c = Check<String>()
        for (unavailable in listOf(PERMISSION, DENIED, OFF, UNSUPPORTED)) {
            c.reset(unavailable)
            expect(!c.active() && c.start(0) == -1 && c.select(c.id, 1) == null)
        }
        c.reset(READY)
        val empty = c.start(0)
        c.hit(empty, "too late", 8000)
        expect(c.phase == NONE)
        val many = c.start(9000)
        c.hit(many, "a", 9400)
        c.hit(many, "b", 9401)
        expect(c.phase == MANY && c.select(many, 17500) == null)
        val old = find(c, 18000)
        expect(c.start(26000) == -1)
        expect(c.select(old, 56000) == null && c.phase == EXPIRED)
        val current = find(c, 57000)
        c.tick(old, 120000)
        c.lost(old, 120000)
        expect(c.select(old, 65001) == null && c.phase == FOUND)
        expect(c.select(current, 65002) == "a" && c.phase == CONNECTING)
        expect(c.select(current, 65003) == null)
        c.services(current, true, 65100)
        expect(c.phase == CONNECTING)
        c.connected(current, 74000)
        expect(c.phase == DISCOVERING && c.deadline == 75002L)
        c.services(current, true, 75002)
        expect(c.phase == TIMEOUT && !c.active())

        val cancelled = find(c, 80000)
        c.reset(CANCELLED)
        expect(c.select(cancelled, 89000) == null && !c.active())
        val id = c.start(90000)
        c.hit(cancelled, "a", 90050)
        c.failed(cancelled, 90100)
        c.tick(id, 98000)
        expect(c.phase == NONE)
        c.failed(c.start(99000), 99001)
        expect(c.phase == SCAN_FAILED)
        val delayedError = c.start(100000)
        c.hit(delayedError, "a", 100001)
        c.failed(delayedError, 108000)
        expect(c.phase == SCAN_FAILED && c.select(delayedError, 108010) == null)
        val lateSecond = c.start(109000)
        c.hit(lateSecond, "a", 109001)
        c.hit(lateSecond, "b", 117001)
        expect(c.phase == MANY && c.select(lateSecond, 117010) == null)

        var time = 120000L
        for (terminal in listOf(MATCH, MISSING, INTERRUPTED, FAILED,
                CANCELLED, DENIED, TIMEOUT)) {
            c.reset(READY)
            val run = find(c, time)
            c.select(run, time + 8100)
            c.connected(run, time + 8300)
            if (terminal == MATCH || terminal == MISSING) c.services(run, terminal == MATCH, time + 8301)
            else if (terminal == INTERRUPTED) c.lost(run, time + 8400)
            else if (terminal == FAILED) c.failed(run, time + 8500)
            else if (terminal == TIMEOUT) c.tick(run, time + 18100)
            else c.reset(terminal)
            c.connected(run, time + 19000)
            c.services(run, terminal != MATCH, time + 19500)
            c.lost(run, time + 20000)
            expect(c.phase == terminal && !c.active())
            time += 21000
        }
        println("配置、扫描、唯一候选、本人确认、期限、断开与旧回调 " + checks + " 项通过")
    }
}
