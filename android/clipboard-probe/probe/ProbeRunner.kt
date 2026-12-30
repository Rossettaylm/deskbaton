package org.deskbaton.clipboardprobe

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle

class ProbeRunner : Instrumentation() {
    private var lock = false
    private var assisted = false

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        lock = arguments?.getString("scenario") == "lock"
        assisted = arguments?.getString("mode") == "shizuku"
        start()
    }

    override fun onStart() {
        val intent = Intent(targetContext, ProbeActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = startActivitySync(intent) as ProbeActivity
        runOnMainSync {
            activity.start(lock, assisted, { line ->
                val event = Bundle()
                event.putString(line.substringBefore('='), line.substringAfter('='))
                sendStatus(1, event)
            }) { ok ->
                val result = Bundle()
                result.putString("trial", if (ok) "complete" else "incomplete")
                activity.finish()
                finish(if (ok) Activity.RESULT_OK else Activity.RESULT_CANCELED, result)
            }
        }
    }
}
