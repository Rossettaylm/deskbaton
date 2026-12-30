package org.deskbaton.clipboardprobe

import android.widget.LinearLayout
import android.widget.TextView

class Assistance {
    fun controls(activity: ProbeActivity, layout: LinearLayout, status: TextView) {}
    fun connect(activity: ProbeActivity, token: String, done: (String) -> Unit) {
        done("not_in_plain_build")
    }
    fun begin(step: Clips.Step) {}
    fun report(start: Long) = "not_in_plain_build"
    fun close() {}
    fun destroy() {}
}
