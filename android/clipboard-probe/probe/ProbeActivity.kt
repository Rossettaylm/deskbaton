package org.deskbaton.clipboardprobe

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.os.SystemClock
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.util.UUID
import org.deskbaton.clipboardprobe.Clips.Step
import org.deskbaton.clipboardprobe.Policy.Result

class ProbeActivity : Activity() {
    private companion object {
        const val SAMPLES = "org.deskbaton.clipboardsamples"
        const val WINDOW_MS = 450L
    }

    private val assistance = Assistance()
    private lateinit var status: TextView
    private var active: Run? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val scroll = ScrollView(this)
        val layout = LinearLayout(this)
        layout.orientation = LinearLayout.VERTICAL
        layout.setPadding(48, 132, 48, 100)
        scroll.addView(layout)
        layout.addView(TextView(this).apply {
            textSize = 18f
            text = "剪贴板离线试验\n\n仅限隔离环境。试验将覆盖系统剪贴板，不会恢复原内容。" +
                "请先关闭模拟器与电脑的剪贴板共享。\n"
        })
        button(layout, "开始普通权限试验") { manual(false, false) }
        button(layout, "复制后手动锁屏") { manual(true, false) }
        status = TextView(this)
        status.setTextIsSelectable(false)
        assistance.controls(this, layout, status)
        layout.addView(status)
        setContentView(scroll)
    }

    fun button(layout: LinearLayout, label: String, action: () -> Unit) {
        val button = Button(this)
        button.text = label
        button.setOnClickListener { if (active == null) action() }
        layout.addView(button)
    }

    fun manual(lock: Boolean, assisted: Boolean) {
        status.text = ""
        start(lock, assisted, { line -> status.append("$line\n") }) { ok ->
            status.append(if (ok) "试验结束\n" else "试验未完成\n")
        }
    }

    fun start(lock: Boolean, assisted: Boolean, report: (String) -> Unit, completion: (Boolean) -> Unit) {
        if (active != null) return
        val run = Run(lock, assisted, report, completion)
        active = run
        run.start()
    }

    override fun onDestroy() {
        active?.fail("destroyed finishing=$isFinishing configuration=$isChangingConfigurations")
        assistance.destroy()
        super.onDestroy()
    }

    private inner class Run(
        private val lock: Boolean,
        private val assisted: Boolean,
        private val report: (String) -> Unit,
        private val completion: (Boolean) -> Unit
    ) {
        private val handler = Handler(Looper.getMainLooper())
        private val clips = Clips(this@ProbeActivity, UUID.randomUUID().toString())
        private lateinit var watcher: Watcher
        private lateinit var samples: ResultReceiver
        private lateinit var step: Step
        private var write = ""

        fun start() {
            handler.postDelayed({ fail("timeout") }, 18_000)
            if (packageManager.checkSignatures(packageName, SAMPLES) != PackageManager.SIGNATURE_MATCH) {
                return fail("samples_missing_or_wrong_signature")
            }
            if (assisted) {
                assistance.connect(this@ProbeActivity, clips.token) { result ->
                    if (active !== this) return@connect
                    report("shizuku=$result")
                    if (result.startsWith("connected")) awaitFocus() else fail("assistance_unavailable")
                }
            } else {
                awaitFocus()
            }
        }

        private fun awaitFocus() {
            if (!hasWindowFocus()) {
                handler.postDelayed(::awaitFocus, 50)
                return
            }
            if (!clips.unlocked()) return fail("locked_at_start")
            report("api=${Build.VERSION.SDK_INT} writer=not_public_api window_ms=$WINDOW_MS ${clips.screen()}")
            try {
                watcher = Watcher(clips, ::hasWindowFocus)
                focused(Step.CONTROL)
            } catch (_: RuntimeException) {
                fail("observer_unavailable")
            }
        }

        private fun begin(next: Step) {
            step = next
            watcher.begin(next)
            if (assisted) assistance.begin(next)
        }

        private fun focused(current: Step) {
            if (!hasWindowFocus() || !clips.unlocked()) return fail("control_focus_lost")
            begin(current)
            val started = clips.write(current)
            handler.postDelayed({
                if (!hasWindowFocus() || !clips.unlocked()) return@postDelayed fail("control_focus_lost")
                readings(started)
                when {
                    !lock && current == Step.CONTROL -> focused(Step.SENSITIVE)
                    !lock && current == Step.SENSITIVE -> focused(Step.MARKED)
                    else -> launchSamples()
                }
            }, WINDOW_MS)
        }

        private fun readings(started: Long) {
            report("case=$step focus=${hasWindowFocus()} ${watcher.report(started, hasWindowFocus())}")
            if (assisted) report("case=$step shizuku ${assistance.report(started)}")
        }

        private fun launchSamples() {
            val receiver = object : ResultReceiver(handler) {
                override fun onReceiveResult(command: Int, data: Bundle?) {
                    if (active !== this@Run) return
                    if (command == -1) {
                        samples = data?.getParcelable("samples", ResultReceiver::class.java)
                            ?: return fail("samples_unavailable")
                        request(if (lock) Step.LOCK else Step.LOCAL)
                    } else if (command != step.ordinal || data == null) {
                        fail("samples_unavailable")
                    } else {
                        received(data)
                    }
                }
            }
            val intent = Intent().setClassName(SAMPLES, "$packageName.SampleActivity")
                .putExtra("run", clips.token).putExtra("observer", Clips.endpoint(receiver))
            try {
                report("phase=launch_samples")
                startActivity(intent)
            } catch (_: RuntimeException) {
                fail("samples_launch_denied")
            }
        }

        private fun request(next: Step) {
            if (hasWindowFocus() || !clips.unlocked()) return fail("invalid_background_state")
            begin(next)
            samples.send(next.ordinal, null)
        }

        private fun received(data: Bundle) {
            val started = data.getLong("time")
            if (step == Step.LOCK) report("phase=sample_written")
            val verify = data.getString("verify")
            val focus = data.getBoolean("focus")
            report("sample=$step focus=$focus losses=${data.getInt("losses")} verify=$verify")
            if (step == Step.LOCK) {
                handler.postDelayed({
                    readings(started)
                    report("after_ms=${SystemClock.elapsedRealtime() - started} ${clips.screen()}")
                    finishRun(true)
                }, 2200)
                return
            }
            if (hasWindowFocus() || !focus || !clips.unlocked()) return fail("focus_or_screen_changed")
            if (step == Step.WRITE || step == Step.CONFLICT) {
                if (started != 0L) {
                    if (verify != Result.MATCH_UNKNOWN.name) return fail("seed_not_verified")
                    write = if (step == Step.CONFLICT) {
                        // 样本端已确认新复制，即使时间戳碰撞也不覆盖。
                        readings(started)
                        "cancel_conflict"
                    } else {
                        tryWrite()
                    }
                    handler.postDelayed({
                        val args = Bundle()
                        args.putBoolean("verify", true)
                        samples.send(step.ordinal, args)
                    }, WINDOW_MS)
                } else {
                    report("case=$step focus=false action=$write verify=$verify")
                    if (step == Step.WRITE) request(Step.CONFLICT) else finishRun(true)
                }
                return
            }
            handler.postDelayed({
                if (hasWindowFocus() || !clips.unlocked()) return@postDelayed fail("focus_or_screen_changed")
                readings(started)
                request(Step.entries[step.ordinal + 1])
            }, WINDOW_MS)
        }

        private fun tryWrite() = try {
            clips.write(Step.WRITE)
            "write_called"
        } catch (_: RuntimeException) {
            "denied"
        }

        fun fail(reason: String) {
            report("error=$reason")
            finishRun(false)
        }

        private fun finishRun(ok: Boolean) {
            if (active !== this) return
            active = null
            handler.removeCallbacksAndMessages(null)
            if (::watcher.isInitialized) watcher.close()
            if (assisted) assistance.close()
            if (::samples.isInitialized) samples.send(-1, null)
            completion(ok)
        }
    }
}
