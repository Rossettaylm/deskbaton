package org.deskbaton.irprobe

internal class Feedback private constructor(
    val kind: Kind,
    val title: String,
    val detail: String = "",
) {
    enum class Kind { INFO, SUCCESS, ERROR, RECEIPT }

    fun duration(): Int = if (detail.isNotEmpty() || title.length > 18) 5500 else 2500

    companion object {
        fun info(title: String, detail: String = "") = Feedback(Kind.INFO, title, detail)
        fun success(title: String) = Feedback(Kind.SUCCESS, title)
        fun error(title: String, detail: String) = Feedback(Kind.ERROR, title, detail)

        fun sceneNotice(command: String): String = when (command) {
            "sleep" -> "正在请求电脑睡眠…"
            "game" -> "正在请求 HDMI 1…"
            "check" -> ""
            else -> "正在请求交棒…"
        }

        fun sleepBlocked(computer: String, state: Scenes.SleepState): Feedback =
            if (state == Scenes.SleepState.READY) error("$computer 未受理睡眠请求", state.hint)
            else info("$computer · ${state.label}", state.hint)

        fun infrared(key: Remote.Key, sent: Boolean, scene: String): Feedback = when {
            scene == "game" ->
                if (sent) info("已请求 HDMI 1，已发送 LINE 2", "请确认画面和声音")
                else error("已请求 HDMI 1，红外发送失败", "可单独点 LINE 2 重试")
            scene.isNotEmpty() ->
                if (sent) success("${key.device} 已接管，已发送 ${key.label}")
                else error("${key.device} 已接管，红外发送失败", "可点「同步音箱」重试")
            !sent -> error("红外发送失败 · ${key.label}", "请重试")
            key.device.isEmpty() -> Feedback(Kind.RECEIPT, "已发送 · ${key.label}")
            else -> success("已发送 · ${key.label}")
        }
    }
}
