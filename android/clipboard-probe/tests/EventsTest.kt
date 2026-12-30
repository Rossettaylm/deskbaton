package org.deskbaton.clipboardprobe

import org.deskbaton.clipboardprobe.Policy.Result
import org.deskbaton.clipboardprobe.Policy.Writer

object EventsTest {
    private fun check(ok: Boolean, reason: String) {
        if (!ok) throw AssertionError(reason)
    }

    @JvmStatic
    fun main(args: Array<String>) {
        val events = Events()
        check(events.report(100, false) == "callbacks=0 first_ms=-1 first=NONE match_ms=-1 verified_ms=-1",
                "不能把试验控制消息算成系统通知")
        events.add(95, false, Result.MATCH_UNKNOWN, Writer.MATCH)
        events.add(102, true, Result.MATCH_UNKNOWN, Writer.OTHER)
        events.add(105, false, Result.NO_DESCRIPTION, Writer.MATCH)
        events.add(108, false, Result.MATCH_UNKNOWN, Writer.UNKNOWN)
        events.add(110, false, Result.MATCH_UNKNOWN, Writer.MATCH)
        check(events.report(100, false) == "callbacks=3 first_ms=5 first=NO_DESCRIPTION match_ms=8 verified_ms=10",
                "必须区分样本前、抢焦点、首次通知和首次有效读取")
        check(events.report(100, true) == "callbacks=1 first_ms=2 first=MATCH_UNKNOWN match_ms=2 verified_ms=-1",
                "有焦点对照不能混入失焦回调")
        println("剪贴板通知计时 3 项通过")
    }
}
