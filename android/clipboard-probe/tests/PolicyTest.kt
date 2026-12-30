package org.deskbaton.clipboardprobe

import org.deskbaton.clipboardprobe.Policy.Change
import org.deskbaton.clipboardprobe.Policy.Header
import org.deskbaton.clipboardprobe.Policy.Result
import org.deskbaton.clipboardprobe.Policy.Writer
import org.deskbaton.clipboardprobe.Policy.compare
import org.deskbaton.clipboardprobe.Policy.inspect
import org.deskbaton.clipboardprobe.Policy.sameSample
import org.deskbaton.clipboardprobe.Policy.writer

object PolicyTest {
    private const val TOKEN = "test-run"
    private var checks = 0

    private fun check(ok: Boolean, why: String) {
        if (!ok) throw AssertionError(why)
        checks++
    }

    private fun sample(time: Long) = Header(TOKEN, time, true, false, false)

    private fun rejectsWithoutBody(header: Header?, expected: Result) {
        val result = inspect(TOKEN, header) {
            throw AssertionError("读取了必须跳过的内容")
        }
        check(result == expected, "预期 $expected 实际 $result")
    }

    @JvmStatic
    fun main(args: Array<String>) {
        rejectsWithoutBody(null, Result.NO_DESCRIPTION)
        rejectsWithoutBody(Header("another-run", 42, true, false, false), Result.OUTSIDE_RUN)
        rejectsWithoutBody(Header(TOKEN, 42, false, false, false), Result.NOT_PLAIN_TEXT)
        rejectsWithoutBody(Header(TOKEN, 42, true, true, false), Result.SENSITIVE)
        rejectsWithoutBody(Header(TOKEN, 42, true, true, true), Result.SENSITIVE)
        rejectsWithoutBody(Header(TOKEN, 42, true, false, true), Result.REMOTE_HINT)
        check(inspect(TOKEN, sample(42), { Result.MATCH_UNKNOWN }) == Result.MATCH_UNKNOWN,
                "未标记的合成样本不能推断来源")
        check(inspect(TOKEN, sample(42), { Result.MISMATCH }) == Result.MISMATCH,
                "读到不同的内容不能算命中")
        check(!sameSample(TOKEN, sample(42), sample(43)), "同文字的新复制不能算同一版本")
        check(!sameSample(TOKEN, sample(42), null), "无法复核不能写")
        check(!sameSample(TOKEN, null, sample(42)), "没有基线不能写")
        check(!sameSample(TOKEN, sample(0), sample(0)), "没有有效时间戳不能写")
        check(!sameSample(TOKEN, sample(42), Header(TOKEN, 42, true, true, false)),
                "版本未变但标记敏感时不能写")
        check(!sameSample(TOKEN, sample(42), Header("another", 42, true, false, false)),
                "同版本不同轮次不能写")
        check(sameSample(TOKEN, sample(42), sample(42)), "同一合成版本应能核对")
        check(compare(TOKEN, sample(42), null) == Change.UNREADABLE, "无法读描述应独立报告")
        check(compare(TOKEN, sample(42), sample(0)) == Change.UNREADABLE, "时间戳缺失不能判断先后")
        check(compare(TOKEN, sample(42), sample(43)) == Change.CHANGED, "应检测后续复制")
        check(compare(TOKEN, sample(42), sample(42)) == Change.SAME_TIMESTAMP,
                "时间戳相等不足以证明未改动")
        check(compare(TOKEN, sample(42), Header("another", 42, true, false, false))
                == Change.UNTRUSTED, "非本轮样本不得复用旧时间戳")
        check(writer(TOKEN, sample(42), "expected", { "expected" }, { sample(42) })
                == Writer.MATCH, "系统写入应用与预期一致")
        check(writer(TOKEN, sample(42), "expected", { "different" }, { sample(42) })
                == Writer.OTHER, "未知包名只能转为不符")
        check(writer(TOKEN, sample(42), "expected", { null }, { sample(42) })
                == Writer.UNKNOWN, "系统未提供时不可推断")
        check(writer(TOKEN, sample(42), "expected", { "expected" }, { sample(43) })
                == Writer.CHANGED, "读取包名时变更了复制内容")
        check(writer(TOKEN, Header(TOKEN, 42, true, true, false), "expected", {
            throw AssertionError("不得查询敏感样本的来源")
        }, { sample(42) }) == Writer.SKIPPED, "拒收样本不得查包名")
        println("剪贴板试验策略 " + checks + " 项通过")
    }
}
