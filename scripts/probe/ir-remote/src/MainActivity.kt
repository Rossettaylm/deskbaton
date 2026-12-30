package org.deskbaton.irprobe

import android.app.Activity
import android.app.KeyguardManager
import android.hardware.ConsumerIrManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowInsets
import java.io.IOException
import java.util.concurrent.Executors

class MainActivity : Activity(), Panel.Action {
    private val sender = Executors.newSingleThreadExecutor()
    private lateinit var remote: Remote
    private var trial: Trial? = null
    private lateinit var ir: ConsumerIrManager
    private lateinit var panel: Panel
    private var ready = false
    private var resumed = false

    private fun prepare(): String? {
        remote = try {
            assets.open("edifier.properties").use { Remote(it) }
        } catch (_: IOException) {
            return "音箱按键配置不可用"
        } catch (_: IllegalArgumentException) {
            return "音箱按键配置不可用"
        }
        try {
            trial = assets.open("rc12b.properties").use { Trial(remote, it) }
        } catch (e: IOException) {
            Log.w("DeskBatonIR", "候选按键不可用", e)
        }
        return try {
            ir = getSystemService(ConsumerIrManager::class.java) ?: return "手机没有红外发射器"
            if (!ir.hasIrEmitter()) return "手机没有红外发射器"
            val ranges = ir.carrierFrequencies
            when {
                ranges.isNullOrEmpty() -> "无法确认红外频率"
                ranges.any { Nec.HZ in it.minFrequency..it.maxFrequency } -> null
                else -> "手机不支持 38 kHz 红外"
            }
        } catch (_: RuntimeException) {
            "红外服务暂不可用"
        }
    }

    @Suppress("DEPRECATION")
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val issue = prepare()
        ready = issue == null
        if (Build.VERSION.SDK_INT >= 30) window.setDecorFitsSystemWindows(false)
        panel = Panel(this, issue, trial, this)
        if (Build.VERSION.SDK_INT >= 30) {
            panel.setOnApplyWindowInsetsListener { v, i ->
                val safe = i.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                i
            }
        }
        setContentView(panel)
        Log.i("DeskBatonIR", issue ?: "红外就绪 38 kHz")
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        updateSession(hasWindowFocus())
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        updateSession(focused)
    }

    private fun updateSession(focused: Boolean) {
        val active = ready && resumed && focused
        if (::remote.isInitialized) remote.setForeground(active)
        if (!active && ::panel.isInitialized) panel.cancelTrial()
    }

    override fun onPause() {
        resumed = false
        updateSession(false)
        super.onPause()
    }

    override fun onDestroy() {
        sender.shutdownNow()
        super.onDestroy()
    }

    private fun unlocked() = getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    override fun send(key: Remote.Key, button: View) {
        if (!ready || !resumed || !hasWindowFocus() || !unlocked()) return
        val ticket = remote.press(key, SystemClock.elapsedRealtime())
        if (ticket < 0) return
        transmit(ticket, remote.pattern(key), key.label, button, false)
    }

    override fun confirm(choice: Trial.Choice) {
        if (!ready || !resumed || !hasWindowFocus() || !unlocked()) return
        val trial = trial ?: return
        val ticket = trial.confirm(choice, SystemClock.elapsedRealtime())
        if (ticket < 0) {
            panel.report("未发送 · 请稍后重新选择按键", true, true)
            return
        }
        val label = "${choice.key.label} · ${trial.code(choice.key)}"
        // 一次性确认按钮在接受点按时已经移除。
        transmit(ticket, trial.pattern(choice.key), label, panel, true)
    }

    private fun transmit(ticket: Long, pulse: IntArray, label: String, button: View, candidate: Boolean) {
        button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        sender.execute {
            try {
                if (!unlocked() || !remote.current(ticket)) return@execute
                ir.transmit(Nec.HZ, pulse)
                Log.i("DeskBatonIR", "已发送 $label")
                runOnUiThread {
                    if (remote.current(ticket)) panel.report("已发送 · $label", false, candidate)
                }
            } catch (e: RuntimeException) {
                Log.w("DeskBatonIR", "红外发送失败", e)
                runOnUiThread {
                    if (remote.current(ticket)) panel.report("发送失败 · $label", true, candidate)
                }
            } finally {
                remote.finish()
            }
        }
    }
}
