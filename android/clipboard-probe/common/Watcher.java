package org.deskbaton.clipboardprobe;

import android.content.ClipboardManager;
import android.os.SystemClock;

import java.util.function.BooleanSupplier;

final class Watcher implements ClipboardManager.OnPrimaryClipChangedListener {
    private final Clips clips;
    private final BooleanSupplier focused;
    private Clips.Step step;
    private Events events;
    private Policy.Header baseline;

    Watcher(Clips clips, BooleanSupplier focused) {
        this.clips = clips;
        this.focused = focused;
        clips.manager.addPrimaryClipChangedListener(this);
    }

    synchronized void begin(Clips.Step next) {
        step = next;
        events = new Events();
        baseline = step == Clips.Step.CONFLICT ? clips.baseline() : null;
    }

    @Override public synchronized void onPrimaryClipChanged() {
        if (step == null) return;
        boolean focus = focused.getAsBoolean();
        Policy.Result read = clips.read(step);
        events.add(SystemClock.elapsedRealtime(), focus, read, clips.writer);
    }

    synchronized String report(long started, boolean focus) {
        String counts = events.report(started, focus);
        if (step == Clips.Step.LOCK) return counts + " description=" + clips.description();
        if (step == Clips.Step.CONFLICT) {
            counts += " version=" + Policy.compare(clips.token, baseline, clips.baseline());
        }
        return counts + " read=" + clips.report(step);
    }

    synchronized void close() {
        step = null;
        clips.manager.removePrimaryClipChangedListener(this);
    }
}
