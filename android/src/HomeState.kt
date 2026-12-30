package org.deskbaton.irprobe

internal interface HomeActions {
    fun devices()
    fun scene(platform: String)
    fun power(platform: String)
    fun sync()
    fun press(key: Remote.Key)
}

internal enum class Tone { SUB, ACCENT, GREEN }

internal data class PowerState(val icon: Int, val label: String, val enabled: Boolean)

internal data class CardState(
    val enabled: Boolean,
    val detail: String,
    val status: String = "未配对",
    val current: Boolean = false,
    val tone: Tone = Tone.SUB,
    val power: PowerState? = null,
)

internal data class SpeakerState(val pulse: Long, val receipt: String? = null)

internal data class HomeState(
    val irError: String? = null,
    val mac: CardState = CardState(false, "USB-C · 蓝牙"),
    val win: CardState = CardState(false, "DP · LINE 1"),
    val holder: String? = null,
    val canGame: Boolean = false,
    val gameInfo: String = "",
    val badge: String = "",
    val target: String = "离线红外遥控",
    val canSync: Boolean = false,
    val checking: Boolean = false,
    val message: String = "",
    val speaker: SpeakerState? = null,
) {
    val badgeTone: Tone
        get() = when (badge) {
            "联动就绪" -> Tone.GREEN
            "音箱待同步", "等待画面", "正在唤醒", "正在交棒" -> Tone.ACCENT
            else -> Tone.SUB
        }
}
