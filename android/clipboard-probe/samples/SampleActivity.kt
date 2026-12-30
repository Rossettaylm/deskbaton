package org.deskbaton.clipboardprobe

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ResultReceiver
import android.view.Gravity
import android.widget.TextView
import org.deskbaton.clipboardprobe.Clips.Step

class SampleActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var clips: Clips
    private lateinit var observer: ResultReceiver
    private var ready = false
    private var losses = 0

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val token = intent.getStringExtra("run")
        val receiver = intent.getParcelableExtra("observer", ResultReceiver::class.java)
        if (state != null || receiver == null || token?.length != 36) return finish()
        observer = receiver
        clips = Clips(this, token)
        setContentView(TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 18f
            text = "正在复制离线样本\n请勿操作其他应用"
        })
        handler.postDelayed(::finish, 15_000)
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (ready && !focused) losses++
        if (ready || !focused || !::clips.isInitialized) return
        ready = true
        val receiver = object : ResultReceiver(handler) {
            override fun onReceiveResult(command: Int, params: Bundle?) {
                if (command < 0) {
                    finish()
                } else if (!isFinishing && !isDestroyed) {
                    val step = Step.entries.getOrNull(command) ?: return finish()
                    sample(step, params?.getBoolean("verify") == true)
                }
            }
        }
        val data = Bundle()
        data.putParcelable("samples", Clips.endpoint(receiver))
        observer.send(-1, data)
    }

    private fun sample(step: Step, verifyOnly: Boolean) {
        if (!hasWindowFocus() || !clips.unlocked()) return observer.send(-2, null)
        try {
            val data = Bundle()
            val sample = if (step == Step.WRITE && !verifyOnly) Step.LOCAL else step
            if (!verifyOnly) data.putLong("time", clips.write(sample))
            data.putString("verify", clips.read(sample).name)
            data.putInt("losses", losses)
            data.putBoolean("focus", hasWindowFocus())
            observer.send(step.ordinal, data)
        } catch (_: RuntimeException) {
            observer.send(-2, null)
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
