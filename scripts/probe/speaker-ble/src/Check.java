package org.deskbaton.speakerble;

import static org.deskbaton.speakerble.Check.Phase.*;

final class Check<T> {
    enum Phase {
        UNSUPPORTED, PERMISSION, DENIED, OFF, READY, SCANNING, NONE, MANY, SCAN_FAILED,
        FOUND, EXPIRED, CONNECTING, DISCOVERING, MATCH, MISSING, INTERRUPTED, TIMEOUT,
        FAILED, CANCELLED
    }

    private Phase phase = PERMISSION;
    private T candidate;
    private int id;
    private long deadline;

    Phase phase() { return phase; }
    int id() { return id; }
    long deadline() { return deadline; }
    boolean connecting() { return phase == CONNECTING || phase == DISCOVERING; }
    boolean active() { return phase == SCANNING || phase == FOUND || connecting(); }

    void reset(Phase state) {
        id++;
        candidate = null;
        deadline = 0;
        phase = state;
    }

    int start(long now) {
        if (active() || phase == PERMISSION || phase == DENIED || phase == OFF || phase == UNSUPPORTED)
            return -1;
        reset(SCANNING);
        deadline = now + 8000;
        return id;
    }

    void tick(int run, long now) {
        if (id != run || now < deadline) return;
        if (phase == SCANNING) {
            if (candidate == null) {
                reset(NONE);
                return;
            }
            phase = FOUND;
            deadline += 30000;
        }
        if (phase == FOUND && now >= deadline) reset(EXPIRED);
        if (connecting()) reset(TIMEOUT);
    }

    void hit(int run, T device, long now) {
        if (id != run || phase != SCANNING || device == null) return;
        if (candidate != null && !candidate.equals(device)) {
            reset(MANY);
            return;
        }
        tick(run, now);
        if (phase == SCANNING) candidate = device;
    }

    T select(int run, long now) {
        if (id != run || phase != FOUND) return null;
        tick(run, now);
        if (phase != FOUND) return null;
        T device = candidate;
        candidate = null;
        phase = CONNECTING;
        deadline = now + 10000;
        return device;
    }

    void connected(int run, long now) {
        tick(run, now);
        if (id == run && phase == CONNECTING) phase = DISCOVERING;
    }

    void services(int run, boolean matched, long now) {
        tick(run, now);
        if (id == run && phase == DISCOVERING) reset(matched ? MATCH : MISSING);
    }

    void lost(int run, long now) {
        tick(run, now);
        if (id == run && connecting()) reset(INTERRUPTED);
    }

    void failed(int run, long now) {
        if (id != run) return;
        if (phase == SCANNING) {
            reset(SCAN_FAILED);
            return;
        }
        tick(run, now);
        if (connecting()) reset(FAILED);
    }
}
