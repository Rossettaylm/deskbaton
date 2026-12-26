package org.deskbaton.irprobe;

import static org.deskbaton.irprobe.ReturnPlan.Stage.*;

// 只在前台保留一次用户点选。心跳能更新可用性，不能代替本轮输入源回读。
final class ReturnPlan {
    enum Stage {
        CONNECTING,
        PREPARING,
        SEARCHING,
        HANDOFF,
        VERIFYING,
        PREPARED,
        DONE,
        FAILED,
        TIMEOUT,
        CANCELED
    }
    interface Commands {
        long send(Scenes.Report pc, String action, String target);
    }

    private static final class Probe {
        String run;
        long revision, pending, next, checked = -1;
        boolean held;

        boolean matches(Scenes.Report r) {
            if (run == null) {
                run = r.run;
                revision = r.revision;
            }
            return run.equals(r.run) && revision == r.revision;
        }

        void poll(Scenes.Report r, long now, Commands calls) {
            if (pending != 0 || now < next)
                return;
            pending = calls.send(r, "check", null);
            next = now + 2100;
        }

        void observe(Scenes.Report r, long seq, String result, long now) {
            if (pending != seq || seq == 0)
                return;
            pending = 0;
            checked = "ok".equals(result) && !r.busy && !r.conflict ? now : -1;
            held = r.holding;
        }
        boolean fresh(Scenes.Report r, long now) {
            return r != null && checked >= 0 && now >= checked && now - checked < 2700 && held == r.holding;
        }
    }

    final String target, other;
    final long expires;
    private final boolean needsWake;
    private final Probe to = new Probe(), from = new Probe();
    private long activation, transfer, request;
    Stage stage = CONNECTING;

    ReturnPlan(String target, String other, boolean needsWake, long now) {
        this.target = target;
        this.other = other;
        this.needsWake = needsWake;
        expires = now + 45000;
    }

    static ReturnPlan wakeOnly(String target, long now) {
        return new ReturnPlan(target, null, true, now);
    }

    boolean onlyWake() {
        return other == null;
    }

    boolean finished() {
        return stage == PREPARED || stage == DONE || stage == FAILED || stage == TIMEOUT || stage == CANCELED;
    }
    void cancel() {
        if (!finished())
            stage = CANCELED;
    }
    void disconnected(String id) {
        if (!finished() && ((target.equals(id) && to.run != null) || (id.equals(other) && from.run != null)))
            stage = FAILED;
    }

    void reply(Scenes.Report r, long seq, String result, long now) {
        if (finished() || now >= expires || seq == 0)
            return;
        if (stage == PREPARING && target.equals(r.id) && seq == activation) {
            if ((!"queued".equals(result) && !"recent".equals(result)) || !r.wake || !r.control
                || !to.matches(r)) {
                stage = FAILED;
                return;
            }
            if (onlyWake()) {
                stage = PREPARED;
                return;
            }
            stage = SEARCHING;
            to.next = from.next = now + 900;
        } else if (stage == HANDOFF && other.equals(r.id) && seq == transfer) {
            if (!"accepted".equals(result) || !r.own || r.request == 0)
                stage = FAILED;
            else
                request = r.request;
        } else if (stage == SEARCHING || stage == VERIFYING) {
            if (target.equals(r.id))
                to.observe(r, seq, result, now);
            else if (other.equals(r.id))
                from.observe(r, seq, result, now);
        }
    }

    void advance(Scenes scenes, long now, Commands calls) {
        if (finished())
            return;
        if (now >= expires) {
            stage = TIMEOUT;
            return;
        }
        Scenes.Report dest = scenes.get(target, now);
        if (onlyWake()) {
            if (dest == null)
                return;
            if (!dest.wake || !dest.control || dest.busy || !to.matches(dest))
                stage = FAILED;
            else if (stage == CONNECTING)
                activate(dest, calls);
            return;
        }
        Scenes.Report source = scenes.get(other, now);
        if (dest != null && (!dest.control || !other.equals(dest.peer) || (needsWake && !dest.wake))
            || source != null && (!source.control || !target.equals(source.peer))) {
            stage = FAILED;
            return;
        }
        if (stage == HANDOFF || stage == VERIFYING) {
            confirm(scenes, dest, source, now, calls);
            return;
        }
        if (scenes.busy(now) != null || source != null && !from.matches(source)
            || dest != null && !to.matches(dest)) {
            stage = FAILED;
            return;
        }
        if (dest == null || stage == PREPARING)
            return;
        if (stage == CONNECTING) {
            if (dest.wake && !dest.holding) {
                activate(dest, calls);
                return;
            }
            stage = SEARCHING;
        }
        Scenes.Report holder = scenes.holder(now);
        if (to.fresh(dest, now) && holder == dest) {
            stage = DONE;
            return;
        }
        if (source != null && holder == source && from.fresh(source, now) && to.fresh(dest, now)
            && dest.peerOnline && source.peerOnline && scenes.canSwitch(source, target, now)) {
            transfer = calls.send(source, "return", target);
            stage = transfer == 0 ? FAILED : HANDOFF;
            return;
        }
        to.poll(dest, now, calls);
        if (source != null)
            from.poll(source, now, calls);
    }

    private void activate(Scenes.Report dest, Commands calls) {
        activation = calls.send(dest, "activate", null);
        stage = activation == 0 ? FAILED : PREPARING;
    }

    private void confirm(Scenes scenes, Scenes.Report dest, Scenes.Report source, long now, Commands calls) {
        if (request == 0 || source == null || dest == null)
            return;
        if (!source.own || request != source.request || !from.run.equals(source.run)
            || !to.run.equals(dest.run)) {
            stage = FAILED;
            return;
        }
        if (source.busy || dest.busy)
            return;
        if (!"completed".equals(source.phase)) {
            stage = FAILED;
            return;
        }
        if (stage == HANDOFF) {
            // 两条 TLS 连接独立到达，源端完成时目标可能仍是交棒前的快照。
            if (dest.revision == to.revision)
                return;
            if (!"received".equals(dest.phase)) {
                stage = FAILED;
                return;
            }
            stage = VERIFYING;
            to.checked = -1;
            to.pending = 0;
            to.revision = dest.revision;
        }
        if (!to.matches(dest))
            stage = FAILED;
        else if (to.fresh(dest, now) && scenes.holder(now) == dest)
            stage = DONE;
        else
            to.poll(dest, now, calls);
    }
}
