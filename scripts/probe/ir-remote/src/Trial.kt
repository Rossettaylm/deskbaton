package org.deskbaton.irprobe

import java.io.IOException
import java.io.InputStream
import java.util.EnumMap
import java.util.Locale

class Trial(private val remote: Remote, source: InputStream) {
    companion object {
        const val ARM_MS = 500L
        const val EXPIRE_MS = 15_000L
    }

    enum class Key(val label: String) {
        PREVIOUS("上一曲"), PLAY_PAUSE("播放 / 暂停"), NEXT("下一曲"),
        SOUND_A("音效 A"), SOUND_B("音效 B"),
        POWER_A("待机 / 唤醒 A"), POWER_B("待机 / 唤醒 B");

        fun power() = this == POWER_A || this == POWER_B
    }

    class Choice(val key: Key, val session: Long, val start: Long)

    private val codes = EnumMap<Key, Int>(Key::class.java)
    private var pending: Choice? = null

    init {
        val entry = Regex("[A-Z_]+=[0-9a-fA-F]{2}")
        for (line in source.bufferedReader(Charsets.US_ASCII).lineSequence()) {
            if (line.isEmpty()) continue
            if (!entry.matches(line)) throw IOException("候选按键配置无效")
            val key = try {
                Key.valueOf(line.substringBefore('='))
            } catch (e: IllegalArgumentException) {
                throw IOException("无法识别的候选按键", e)
            }
            val code = line.substringAfter('=').toInt(16)
            if (key in codes || codes.containsValue(code) || remote.uses(code)) {
                throw IOException("候选按键配置重复")
            }
            codes[key] = code
        }
        if (codes.size != Key.entries.size) throw IOException("候选按键配置不完整")
    }

    fun pattern(key: Key) = Nec.pattern(codes.getValue(key))
    fun code(key: Key) = "%02X".format(Locale.ROOT, codes.getValue(key))

    fun choose(key: Key, now: Long): Choice? {
        val session = remote.foregroundSession()
        pending = if (session < 0) null else Choice(key, session, now)
        return pending
    }

    fun cancel() {
        pending = null
    }

    fun confirm(choice: Choice?, now: Long): Long {
        if (choice == null || pending !== choice) return -1
        pending = null
        if (now - choice.start !in ARM_MS until EXPIRE_MS) return -1
        return remote.reserve(choice.session, now, if (choice.key.power()) 3000 else 1000)
    }
}
