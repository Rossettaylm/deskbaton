package org.deskbaton.irprobe;

import static org.deskbaton.irprobe.Remote.Key.*;

import java.util.HashMap;
import java.util.Map;

final class Scenes {
    static final long FRESH = 3700;
    static final class Report {
        final String id, peer;
        final long revision, received;
        String phase = "", output = "", run = "";
        long request;
        boolean holding, conflict, busy, control, following, own, game, wake, peerOnline;

        Report(String id, String peer, long revision, long received) {
            this.id = id;
            this.peer = peer;
            this.revision = revision;
            this.received = received;
        }
        boolean fresh(long now) {
            return now >= received && now - received < FRESH;
        }
    }

    private final Map<String, String> slots = new HashMap<>();
    private final Map<String, Remote.Key> bindings = new HashMap<>();
    private final Map<String, Report> reports = new HashMap<>();
    private final Map<String, Long> consumed = new HashMap<>();
    private long lastManual = -1;
    private String gameFrom = "", gameRun = "";
    private long gameSeq, gameStarted;

    void bind(String id, String platform, Remote.Key key) {
        if (!(key == LINE1 || key == LINE2 || key == BLUETOOTH)
            || !("macos".equals(platform) || "windows".equals(platform)))
            throw new IllegalArgumentException();
        String old = slots.put(platform, id);
        if (old != null && !old.equals(id)) {
            disconnected(old);
            bindings.remove(old);
        }
        bindings.put(id, key);
    }

    void unbind(String id) {
        disconnected(id);
        slots.values().remove(id);
        bindings.remove(id);
    }

    String id(String platform) {
        return slots.get(platform);
    }
    Remote.Key key(String id) {
        return bindings.get(id);
    }
    void manual(long when) {
        lastManual = when;
    }
    void received(Report report) {
        if (bindings.containsKey(report.id))
            reports.put(report.id, report);
    }
    void disconnected(String id) {
        reports.remove(id);
        consumed.remove(id);
        if (id.equals(gameFrom))
            gameSeq = 0;
    }
    void clear() {
        reports.clear();
        consumed.clear();
        gameSeq = 0;
    }
    Report get(String id, long now) {
        Report r = reports.get(id);
        return r != null && r.fresh(now) ? r : null;
    }
    Report busy(long now) {
        for (Report r : reports.values())
            if (r.fresh(now) && r.busy && !"receiving".equals(r.phase))
                return r;
        for (Report r : reports.values())
            if (r.fresh(now) && r.busy)
                return r;
        return null;
    }

    Report holder(long now) {
        Report active = null;
        for (Report r : reports.values()) {
            if (!r.fresh(now))
                continue;
            if (r.conflict || r.busy || (active != null && r.holding))
                return null;
            if (r.holding)
                active = r;
        }
        return active;
    }

    boolean canSwitch(Report from, String target, long now) {
        return from != null && target != null && from == holder(now) && from.control
            && !target.equals(from.id) && target.equals(from.peer) && bindings.containsKey(target);
    }

    boolean canGame(Report from, long now) {
        return from != null && from.game && canSwitch(from, from.peer, now);
    }

    void armGame(Report from, long seq, long now) {
        gameFrom = from.id;
        gameRun = from.run;
        gameSeq = seq;
        gameStarted = now;
    }

    Remote.Key gameResult(Report reply, long seq, String result, long now) {
        if (seq <= 0 || gameSeq != seq || !gameFrom.equals(reply.id) || !gameRun.equals(reply.run))
            return null;
        gameSeq = 0;
        if (!"hdmi1_requested".equals(result) || !result.equals(reply.phase) || !reply.game
            || !reply.control || get(reply.id, now) != reply || now < gameStarted || now - gameStarted >= 4000
            || lastManual >= gameStarted)
            return null;
        for (Report r : reports.values())
            if (r.fresh(now) && (r.busy || r.holding || r.conflict))
                return null;
        return LINE2;
    }

    boolean hdmiRequested(long now) {
        boolean requested = false;
        for (Report r : reports.values()) {
            if (!r.fresh(now))
                continue;
            if (r.busy || r.holding || r.conflict)
                return false;
            if ("hdmi1_requested".equals(r.phase))
                requested = true;
        }
        return requested;
    }

    Remote.Key auto(Report from, String target, long request, long now, long sentAt, long startedAt) {
        if (get(from.id, now) != from || (!from.following && !from.own) || !target.equals(from.peer)
            || !bindings.containsKey(target) || from.id.equals(target)
            || request <= consumed.getOrDefault(from.id, 0L))
            return null;
        consumed.put(from.id, request);
        if (now - sentAt > 2000 || sentAt > now || lastManual >= startedAt)
            return null;
        return key(target);
    }
}
