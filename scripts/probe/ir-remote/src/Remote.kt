package org.deskbaton.irprobe

import java.io.IOException
import java.io.InputStream
import java.util.EnumMap
import java.util.Properties

class Remote(source: InputStream) {
    enum class Key(val label: String, val device: String = "") {
        LINE1("LINE 1", "Windows"), LINE2("LINE 2", "Switch"), BLUETOOTH("蓝牙", "Mac"),
        DOWN("音量减"), MUTE("静音切换"), UP("音量加")
    }

    private val codes = EnumMap<Key, Int>(Key::class.java)
    private var nextPress = 0L
    private var nextMute = 0L
    private var session = 0L
    private var foreground = false
    private var busy = false

    init {
        val config = Properties().apply { load(source) }
        val hexByte = Regex("[0-9a-fA-F]{2}")
        for (key in Key.entries) {
            val value = config.getProperty(key.name, "")
            if (!hexByte.matches(value)) throw IOException("红外按键配置无效")
            val code = value.toInt(16)
            if (uses(code)) throw IOException("红外按键配置重复")
            codes[key] = code
        }
    }

    fun pattern(key: Key): IntArray = Nec.pattern(codes.getValue(key))

    fun uses(code: Int): Boolean = codes.containsValue(code)

    @Synchronized
    fun setForeground(active: Boolean) {
        foreground = active
        session++
    }

    @Synchronized
    fun press(key: Key, now: Long): Long {
        if (key == Key.MUTE && now < nextMute) return -1
        val interval = if (key == Key.UP || key == Key.DOWN) 165 else 325
        val ticket = reserve(session, now, interval)
        if (ticket >= 0 && key == Key.MUTE) nextMute = now + 800
        return ticket
    }

    @Synchronized
    fun foregroundSession(): Long = if (foreground) session else -1

    @Synchronized
    fun reserve(expectedSession: Long, now: Long, interval: Int): Long {
        if (!current(expectedSession) || busy || now < nextPress) return -1
        busy = true
        nextPress = now + interval
        return session
    }

    @Synchronized
    fun current(ticket: Long): Boolean = foreground && ticket == session

    @Synchronized
    fun finish() {
        busy = false
    }
}
