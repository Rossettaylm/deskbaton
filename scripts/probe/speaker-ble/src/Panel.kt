package org.deskbaton.speakerble

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.SystemClock
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT

import kotlin.math.roundToInt
import org.deskbaton.speakerble.Check.Phase.*

class Panel(
    context: Context,
    private val primary: () -> Unit,
    private val cancel: () -> Unit
) : ScrollView(context) {
    private companion object {
        const val BG = 0xff121315.toInt()
        const val SURFACE = 0xff202125.toInt()
        const val TEXT = 0xfff2f1ee.toInt()
        const val SUB = 0xffb7b7bc.toInt()
        const val ORANGE = 0xffff762d.toInt()
    }

    private val steps = listOf("准备", "查找", "核对服务").map { text(it, 13, TEXT, true) }
    private val title = text("", 20, TEXT, true)
    private val detail = text("", 15, SUB)
    private val actions = column()
    private var nextTap = 0L

    init {
        setBackgroundColor(BG)
        isFillViewport = true
        isMotionEventSplittingEnabled = false
        val page = column()
        val side = dp(if (resources.configuration.screenWidthDp < 360) 16 else 22)
        page.setPadding(side, dp(20), side, dp(24))
        addView(page, LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val head = LinearLayout(context)
        head.gravity = Gravity.CENTER_VERTICAL
        add(page, head, 0)
        val icon = ImageView(context)
        icon.setImageResource(R.drawable.icon)
        icon.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        head.addView(icon, dp(34), dp(34))
        val name = text("交棒 · 蓝牙检查", 19, TEXT, true)
        name.setPadding(dp(10), 0, 0, 0)
        head.addView(name)

        add(page, text("漫步者 R1700BT+", 24, TEXT, true), 32)
        add(page, text("请用 Mac 连接音箱，低音量播放。手机不要连接音箱音频。", 15, SUB), 9)
        val stage = LinearLayout(context)
        add(page, stage, 26)
        for ((i, step) in steps.withIndex()) {
            step.gravity = Gravity.CENTER
            step.setPadding(0, dp(7), 0, dp(7))
            stage.addView(step, LinearLayout.LayoutParams(0, MATCH_PARENT, if (i == 2) 1.4f else 1f))
        }

        val card = column()
        card.background = round(SURFACE, 20)
        val pad = dp(18)
        card.setPadding(pad, pad, pad, pad)
        add(page, card, 14)
        title.accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        add(card, title, 0)
        add(card, detail, 8)
        add(card, actions, 8)

        add(page, text("请留意 Mac 是否一直有声", 16, TEXT, true), 26)
        add(page, text("这里只检查服务，不发起配对、不调音。若系统询问配对，请取消。", 14, SUB), 7)
    }

    fun show(phase: Check.Phase) {
        actions.removeAllViews()
        var action: String? = "重新查找"
        var cancellable = false
        when (phase) {
            UNSUPPORTED -> {
                status(0, "低功耗蓝牙不可用", "请检查手机是否支持低功耗蓝牙。")
                action = "重新检查"
            }
            PERMISSION -> {
                status(0, "需要附近设备权限", "用于查找音箱和短暂连接。授权后需手动开始查找。")
                action = "申请附近设备权限"
            }
            DENIED -> {
                status(0, "未获得附近设备权限", "可再次申请。若系统不再询问，请在应用权限中允许「附近设备」。")
                action = "重新申请权限"
            }
            OFF -> {
                status(0, "手机蓝牙已关闭", "请在系统设置中打开蓝牙，再回到这里。")
                action = "重新检查"
            }
            READY -> {
                status(1, "可以开始查找", "最多查找 8 秒。找到候选音箱后，由你决定是否短连。")
                action = "查找音箱"
            }
            SCANNING -> {
                status(1, "正在查找音箱", "只查找同款广播，最多 8 秒。不会自动连接。")
                action = null
                cancellable = true
            }
            NONE -> status(1, "未找到候选音箱", "这次没收到同款广播，暂时无法判断是否支持。可靠近音箱再试。")
            MANY -> status(1, "找到多个候选", "已停止查找，未连接。请确认附近只有自己的同款音箱后再试。")
            SCAN_FAILED -> status(1, "查找失败", "请检查手机蓝牙和附近设备权限，稍后再试。")
            FOUND -> {
                status(2, "找到一个候选", "请确认附近只有自己的同款音箱。短连可能打断 Mac 播放。候选 30 秒后失效。")
                action = "确认并短连检查"
                cancellable = true
            }
            EXPIRED -> status(1, "候选已过期", "30 秒内未确认，未发起连接。请重新查找。")
            CONNECTING -> {
                status(2, "正在短暂连接", "连接和核对服务合计最多 10 秒。若出现配对请求，请取消。")
                action = null
                cancellable = true
            }
            DISCOVERING -> {
                status(2, "正在核对服务", "只查看服务列表，检查结束后断开。")
                action = null
                cancellable = true
            }
            MATCH -> status(2, "目标服务已匹配", "已结束短连。找到了候选服务，尚未验证能否调节高低音。")
            MISSING -> status(2, "服务列表未匹配", "本次列表中没有目标服务，暂时无法判断能否调音。")
            INTERRUPTED -> status(2, "连接提前断开", "未完成服务检查。请先确认 Mac 播放正常。")
            TIMEOUT -> status(2, "检查超时", "10 秒内未完成连接和服务检查，本轮已停止。")
            FAILED -> status(2, "未能完成检查", "连接或核对服务时出错。请检查蓝牙状态，稍后再试。")
            CANCELLED -> status(1, "检查已取消", "本轮已停止。需要时可重新查找。")
        }
        title.setTextColor(when (phase) {
            MATCH -> 0xff6ae0a1.toInt()
            FOUND -> 0xffff9a64.toInt()
            else -> TEXT
        })
        if (action != null) button(action, primary, true, if (phase == FOUND) 600 else 0)
        if (cancellable) button("取消", cancel, false, 0)
    }

    private fun status(step: Int, heading: String, note: String) {
        for ((i, item) in steps.withIndex()) {
            item.background = if (i == step) round(0xff46291c.toInt(), 12) else null
            item.setTextColor(if (i == step) 0xffffa779.toInt() else SUB)
        }
        title.text = heading
        detail.text = note
    }

    private fun button(label: String, callback: () -> Unit, main: Boolean, delay: Long) {
        val button = Button(context).apply {
            isAllCaps = false
            text = label
            textSize = 16f
            setTextColor(if (main) BG else TEXT)
            minimumHeight = dp(54)
            setPadding(dp(10), dp(12), dp(10), dp(12))
            background = RippleDrawable(ColorStateList.valueOf(0x33000000),
                round(if (main) ORANGE else 0xff36373c.toInt(), 15), null)
            filterTouchesWhenObscured = true
        }
        add(actions, button, 11)
        hold(button, maxOf(delay, nextTap - SystemClock.elapsedRealtime()))
        button.setOnClickListener { view ->
            val now = SystemClock.elapsedRealtime()
            if (view.parent !== actions || !view.isEnabled || !hasWindowFocus() || now < nextTap) {
                return@setOnClickListener
            }
            nextTap = now + 450
            hold(view, 450)
            callback()
        }
    }

    private fun hold(button: View, delay: Long) {
        if (delay <= 0) return
        button.isEnabled = false
        button.alpha = 0.5f
        button.postDelayed({
            if (button.parent === actions) {
                button.isEnabled = true
                button.alpha = 1f
            }
        }, delay)
    }

    private fun column() = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        isMotionEventSplittingEnabled = false
    }

    private fun round(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun text(value: String, size: Int, color: Int, bold: Boolean = false) = TextView(context).apply {
        text = value
        textSize = size.toFloat()
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(dp(2).toFloat(), 1f)
    }

    private fun add(parent: LinearLayout, child: View, top: Int) {
        val params = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        params.topMargin = dp(top)
        parent.addView(child, params)
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).roundToInt()
}
