package org.deskbaton.irprobe

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.deskbaton.irprobe.Remote.Key.*
import kotlin.math.roundToInt

class Panel(
    context: Context,
    issue: String?,
    private val trial: Trial?,
    private val action: Action
) : ScrollView(context) {
    interface Action {
        fun send(key: Remote.Key, button: View)
        fun confirm(choice: Trial.Choice)
    }

    private companion object {
        const val BG = 0xff121315.toInt()
        const val TEXT = 0xfff2f1ee.toInt()
        const val SECONDARY = 0xffb0b0b5.toInt()
        const val ORANGE = 0xffff762d.toInt()
        const val GREEN = 0xff6ae0a1.toInt()
        const val ACCENT = 0xffff9a64.toInt()
        const val ERROR = 0xffff9b92.toInt()
        const val PICK = "先选一个候选键，再确认发送。请保持低音量。"
    }

    private val contentWidth: Int
    private val receipt: TextView
    private val trialReceipt = label(PICK, 14, SECONDARY)
    private val confirmation = box(true).apply { visibility = GONE }
    private var confirm: Button? = null
    private val arm = Runnable {
        confirm?.apply {
            isEnabled = true
            alpha = 1f
        }
    }
    private val expire = Runnable { cancelTrial() }

    init {
        setBackgroundColor(BG)
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        val page = box(false)
        val width = resources.configuration.screenWidthDp
        val compact = resources.configuration.screenHeightDp < 730
        val side = dp(maxOf((width - 440) / 2, if (width < 360) 16 else 22))
        contentWidth = dp(width) - 2 * side
        page.setPadding(side, dp(if (compact) 12 else 20), side, dp(20))
        addView(page, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val head = box(true)
        head.gravity = Gravity.CENTER_VERTICAL
        append(page, head, 0)
        head.addView(icon(R.drawable.icon, 33))
        val brand = label("DeskBaton", 19, TEXT, true)
        brand.setPadding(dp(8), 0, 0, 0)
        head.addView(brand, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (issue == null) head.addView(icon(R.drawable.ir, 16))
        val status = if (issue == null) label("红外就绪", 13, GREEN) else label("红外不可用", 13, SECONDARY)
        status.setPadding(dp(5), 0, 0, 0)
        head.addView(status)

        space(page, 0.6f)
        page.addView(StereoView(context), LinearLayout.LayoutParams(MATCH_PARENT,
            dp(if (compact) 132 else minOf(206, width / 2))))
        val name = label("漫步者 R1700BT+", 23, TEXT, true)
        name.gravity = Gravity.CENTER
        append(page, name, 1)
        receipt = label(issue ?: "将手机顶部对准主音箱", 14, SECONDARY)
        receipt.gravity = Gravity.CENTER
        receipt.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        append(page, receipt, 6)

        if (issue == null) {
            space(page, 1f)
            append(page, label("音箱输入", 17, TEXT, true), if (compact) 16 else 22)
            val sources = box(true)
            append(page, sources, 11)
            key(sources, LINE1, R.drawable.monitor, false)
            key(sources, LINE2, R.drawable.game, false)
            key(sources, BLUETOOTH, R.drawable.bt, false)

            space(page, 0.4f)
            append(page, label("音箱音量", 17, TEXT, true), if (compact) 18 else 24)
            val volume = box(true)
            append(page, volume, 11)
            key(volume, DOWN, R.drawable.minus, true)
            key(volume, MUTE, R.drawable.silent, false)
            key(volume, UP, R.drawable.plus, true)
            val hint = label("只发红外，音箱状态请听声音或看指示灯", 13, SECONDARY)
            hint.gravity = Gravity.CENTER
            append(page, hint, 16)
        } else {
            val help = label("请用原遥控器切换 LINE 1、LINE 2 或蓝牙，\n用音量加减键和静音键调节声音。", 15, TEXT)
            help.gravity = Gravity.CENTER
            append(page, help, 28)
        }
        if (trial != null) {
            trials(page, issue == null)
        } else {
            append(page, label("候选按键配置不可用", 14, SECONDARY), 20)
        }
        space(page, 0.5f)
    }

    fun report(message: String, error: Boolean, candidate: Boolean) {
        if (candidate && confirmation.visibility == VISIBLE) return
        val target = if (candidate) trialReceipt else receipt
        target.text = message
        target.setTextColor(if (error) ERROR else ACCENT)
        target.alpha = 0.55f
        target.animate().alpha(1f).setDuration(140).start()
    }

    private fun trials(page: LinearLayout, ready: Boolean) {
        val toggle = control("试用 RC12B 按键", ACCENT)
        append(page, toggle, 18)
        val body = box(false)
        body.visibility = GONE
        append(page, body, 0)
        toggle.setOnClickListener {
            cancelTrial()
            val opening = body.visibility == GONE
            body.visibility = if (opening) VISIBLE else GONE
            toggle.text = if (opening) "收起 RC12B 按键" else "试用 RC12B 按键"
            if (opening) post { smoothScrollTo(0, toggle.top) }
        }
        val hint = if (ready) "以下按键均待验证，手机顶部对准主音箱。" else "仅供查看 · 此设备无法发射红外"
        append(body, label(hint, 14, ACCENT), 14)
        group(body, ready, "蓝牙播放", "让 Mac 连接音箱并播放，手机保持断开。",
            Trial.Key.PREVIOUS, Trial.Key.PLAY_PAUSE, Trial.Key.NEXT)
        group(body, ready, "音效对照", "用同一片段对照原遥控器的音乐和电影模式。",
            Trial.Key.SOUND_A, Trial.Key.SOUND_B)
        group(body, ready, "待机 / 唤醒", "两份码表有分歧。保持后部电源开启，备好原遥控器。",
            Trial.Key.POWER_A, Trial.Key.POWER_B)
        if (ready) {
            trialReceipt.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
            append(body, trialReceipt, 19)
            append(body, confirmation, 10)
            val cancel = control("取消", TEXT)
            cancel.setOnClickListener { cancelTrial() }
            column(confirmation, cancel)
        }
        append(body, label("高音和低音请用主箱侧面的旋钮调节。", 13, SECONDARY), 18)
    }

    private fun group(body: LinearLayout, ready: Boolean, title: String, hint: String, vararg keys: Trial.Key) {
        val trial = trial ?: return
        append(body, label(title, 16, TEXT, true), 20)
        append(body, label(hint, 13, SECONDARY), 5)
        val slotWidth = (contentWidth - dp(10) * (keys.size - 1)) / keys.size
        val options = keys.map { key ->
            val name = "${key.label}\n${trial.code(key)}"
            if (ready) {
                control(name, if (key.power()) ACCENT else TEXT).apply {
                    contentDescription = "选择候选键，${key.label}，指令 ${trial.code(key)}"
                    setOnClickListener { choose(key) }
                }
            } else {
                label(name, 14, TEXT).apply {
                    gravity = Gravity.CENTER
                    minimumHeight = dp(56)
                    background = shape(false)
                }
            }
        }
        val stack = keys.indices.any { options[it].paint.measureText(keys[it].label) + dp(16) > slotWidth }
        val row = box(!stack)
        append(body, row, 10)
        for ((i, option) in options.withIndex()) {
            if (stack) {
                option.text = "${keys[i].label} · ${trial.code(keys[i])}"
                append(row, option, if (i == 0) 0 else 8)
            } else {
                column(row, option)
            }
        }
    }

    private fun choose(key: Trial.Key) {
        val trial = trial ?: return
        cancelTrial()
        val choice = trial.choose(key, SystemClock.elapsedRealtime()) ?: return
        val hint = if (key.power()) "\n可能中断声音，请先确认音箱当前状态。" else ""
        trialReceipt.text = "待发送 · ${key.label} · ${trial.code(key)}$hint"
        trialReceipt.setTextColor(if (key.power()) ERROR else TEXT)
        confirmation.visibility = VISIBLE
        // 旧按键上尚未抬起的触摸不能确认新的选择。
        val button = control("只发一次", ACCENT)
        confirm = button
        column(confirmation, button)
        button.isEnabled = false
        button.alpha = 0.45f
        button.setOnClickListener { view ->
            if (view !== confirm) return@setOnClickListener
            hideConfirmation()
            action.confirm(choice)
            trial.cancel()
        }
        postDelayed(arm, Trial.ARM_MS)
        postDelayed(expire, Trial.EXPIRE_MS)
        post { smoothScrollTo(0, getChildAt(0).height) }
    }

    fun cancelTrial() {
        if (confirmation.visibility != VISIBLE) return
        trial?.cancel()
        hideConfirmation()
    }

    private fun hideConfirmation() {
        removeCallbacks(arm)
        removeCallbacks(expire)
        confirm?.setOnClickListener(null)
        confirmation.removeView(confirm)
        confirm = null
        confirmation.visibility = GONE
        trialReceipt.text = PICK
        trialReceipt.setTextColor(SECONDARY)
    }

    private fun control(title: String, color: Int) = Button(context).apply {
        isAllCaps = false
        text = title
        textSize = 14f
        setTextColor(color)
        background = shape(false)
        minimumHeight = dp(50)
        setPadding(dp(6), dp(10), dp(6), dp(10))
        filterTouchesWhenObscured = true
    }

    private fun key(row: LinearLayout, key: Remote.Key, image: Int, orange: Boolean) {
        val input = key.device.isNotEmpty()
        val button = object : LinearLayout(context) {
            override fun getAccessibilityClassName(): CharSequence = Button::class.java.name
        }
        button.orientation = LinearLayout.VERTICAL
        button.gravity = Gravity.CENTER
        button.minimumHeight = dp(if (input) 112 else 88)
        button.setPadding(dp(2), dp(10), dp(2), dp(10))
        button.background = shape(orange)
        button.addView(icon(image, if (orange) 35 else 25))
        if (input) {
            append(button, centered(key.label, 16, TEXT, true), 8)
            append(button, centered(key.device, 13, SECONDARY), 2)
        } else if (key == MUTE) {
            append(button, centered("静音 / 恢复", 13, TEXT), 6)
        }
        button.contentDescription = when {
            input -> "${key.device}，切换音箱到 ${key.label}"
            key == MUTE -> "音箱静音或恢复"
            else -> "音箱${key.label}"
        }
        button.isFocusable = true
        button.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        button.setOnClickListener {
            cancelTrial()
            action.send(key, it)
        }
        column(row, button)
    }

    private fun shape(orange: Boolean): RippleDrawable {
        val shape = GradientDrawable().apply {
            cornerRadius = dp(19).toFloat()
            setColor(if (orange) ORANGE else 0xff202125.toInt())
            if (!orange) setStroke(dp(1), 0xff313236.toInt())
        }
        return RippleDrawable(ColorStateList.valueOf(if (orange) 0x44000000 else 0x55ff914e), shape, null)
    }

    private fun column(row: LinearLayout, button: View) {
        val params = LinearLayout.LayoutParams(0, MATCH_PARENT, 1f)
        if (row.childCount > 0) params.marginStart = dp(10)
        row.addView(button, params)
    }

    private fun box(horizontal: Boolean) = LinearLayout(context).apply {
        isMotionEventSplittingEnabled = false
        orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
    }

    private fun append(parent: LinearLayout, child: View, top: Int) {
        val params = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        params.topMargin = dp(top)
        parent.addView(child, params)
    }

    private fun space(page: LinearLayout, weight: Float) {
        page.addView(View(context), LinearLayout.LayoutParams(MATCH_PARENT, 0, weight))
    }

    private fun icon(resource: Int, size: Int) = ImageView(context).apply {
        setImageResource(resource)
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    private fun centered(value: String, size: Int, color: Int, bold: Boolean = false) =
        label(value, size, color, bold).apply {
            gravity = Gravity.CENTER
            importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        }

    private fun label(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
