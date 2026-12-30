package org.deskbaton.clipboardprobe

import android.content.ClipboardManager
import android.os.SystemClock

class Watcher(
    private val clips: Clips,
    private val focused: () -> Boolean
) : ClipboardManager.OnPrimaryClipChangedListener {
    private var step: Clips.Step? = null
    private var events = Events()
    private var baseline: Policy.Header? = null

    init {
        clips.manager.addPrimaryClipChangedListener(this)
    }

    @Synchronized
    fun begin(next: Clips.Step) {
        step = next
        events = Events()
        baseline = if (next == Clips.Step.CONFLICT) clips.baseline() else null
    }

    @Synchronized
    override fun onPrimaryClipChanged() {
        val step = step ?: return
        val focus = focused()
        val read = clips.read(step)
        events.add(SystemClock.elapsedRealtime(), focus, read, clips.writer)
    }

    @Synchronized
    fun report(started: Long, focus: Boolean): String {
        val step = step ?: return "inactive"
        var counts = events.report(started, focus)
        if (step == Clips.Step.LOCK) return "$counts description=${clips.description()}"
        if (step == Clips.Step.CONFLICT) {
            counts += " version=${Policy.compare(clips.token, baseline, clips.baseline())}"
        }
        return "$counts read=${clips.report(step)}"
    }

    @Synchronized
    fun close() {
        step = null
        clips.manager.removePrimaryClipChangedListener(this)
    }
}
