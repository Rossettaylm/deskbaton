package org.deskbaton.speakerble

import org.deskbaton.speakerble.Check.Phase.*

class Check<T : Any> {
    enum class Phase {
        UNSUPPORTED, PERMISSION, DENIED, OFF, READY, SCANNING, NONE, MANY, SCAN_FAILED,
        FOUND, EXPIRED, CONNECTING, DISCOVERING, MATCH, MISSING, INTERRUPTED, TIMEOUT,
        FAILED, CANCELLED
    }

    private var candidate: T? = null
    var phase = PERMISSION
        private set
    var id = 0
        private set
    var deadline = 0L
        private set

    fun connecting() = phase == CONNECTING || phase == DISCOVERING
    fun active() = phase == SCANNING || phase == FOUND || connecting()

    fun reset(state: Phase) {
        id++
        candidate = null
        deadline = 0
        phase = state
    }

    fun start(now: Long): Int {
        if (active() || phase == PERMISSION || phase == DENIED || phase == OFF || phase == UNSUPPORTED) {
            return -1
        }
        reset(SCANNING)
        deadline = now + 8000
        return id
    }

    fun tick(run: Int, now: Long) {
        if (id != run || now < deadline) return
        if (phase == SCANNING) {
            if (candidate == null) return reset(NONE)
            phase = FOUND
            deadline += 30_000
        }
        if (phase == FOUND && now >= deadline) reset(EXPIRED)
        if (connecting()) reset(TIMEOUT)
    }

    fun hit(run: Int, device: T?, now: Long) {
        if (id != run || phase != SCANNING || device == null) return
        if (candidate != null && candidate != device) return reset(MANY)
        tick(run, now)
        if (phase == SCANNING) candidate = device
    }

    fun select(run: Int, now: Long): T? {
        if (id != run || phase != FOUND) return null
        tick(run, now)
        if (phase != FOUND) return null
        val device = candidate
        candidate = null
        phase = CONNECTING
        deadline = now + 10_000
        return device
    }

    fun connected(run: Int, now: Long) {
        tick(run, now)
        if (id == run && phase == CONNECTING) phase = DISCOVERING
    }

    fun services(run: Int, matched: Boolean, now: Long) {
        tick(run, now)
        if (id == run && phase == DISCOVERING) reset(if (matched) MATCH else MISSING)
    }

    fun lost(run: Int, now: Long) {
        tick(run, now)
        if (id == run && connecting()) reset(INTERRUPTED)
    }

    fun failed(run: Int, now: Long) {
        if (id != run) return
        if (phase == SCANNING) return reset(SCAN_FAILED)
        tick(run, now)
        if (connecting()) reset(FAILED)
    }
}
