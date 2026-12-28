package org.deskbaton.irprobe;

import static org.deskbaton.irprobe.Remote.Key.*;

import java.util.HashMap;
import java.util.Map;

final class Scenes {
    static final long FRESH = 3700;

    enum SleepState {
        READY("睡眠", "电脑状态已变化，请重新确认"),
        PERMISSION("需授权", "请在电脑的设备管理中开启「允许交棒」和「允许手机让本机睡眠」"),
        HANDOFF("交棒中", "正在交接画面和键鼠，交棒结束后再试"),
        TRANSFER("传输中", "请等文件传输结束后再让电脑睡眠"),
        UPDATE("更新中", "正在安装更新，完成后才能睡眠"),
        PROTECTED("保持唤醒", "电脑正保持唤醒。准备接棒或网络唤醒时默认保护 60 秒，保护结束后可点「睡眠」。"),
        RECENT("已请求", "刚请求过睡眠，请等待电脑响应"),
        CONFLICT("画面冲突", "两台电脑都报告正在显示，请在「设备与联动」刷新画面归属"),
        UNKNOWN("待确认", "还没确认电脑能否睡眠，请等待状态更新");

        final String label, hint;
        SleepState(String label, String hint) {
            this.label = label;
            this.hint = hint;
        }
    }

    static final class Report {
        final String id, peer;
        final long revision, received;
        String phase = "", output = "", run = "";
        long request;
        boolean holding, conflict, busy, control, following, own, game, wake, peerOnline;

        boolean sleep, sleepReady, sleepFailed, shareStatus;
        String sleepBlock = "";
        Boolean locked, ac, charging;
        Integer battery;

        SleepState sleepState(long now) {
            if (!fresh(now))
                return SleepState.UNKNOWN;
            if (!control || !sleep)
                return SleepState.PERMISSION;
            if (busy)
                return SleepState.HANDOFF;
            if (conflict)
                return SleepState.CONFLICT;
            switch (sleepBlock) {
                case "handoff": return SleepState.HANDOFF;
                case "transfer": return SleepState.TRANSFER;
                case "update": return SleepState.UPDATE;
                case "protected": return SleepState.PROTECTED;
                case "recent": return SleepState.RECENT;
                case "": return sleepReady ? SleepState.READY : SleepState.UNKNOWN;
                default: return SleepState.UNKNOWN;
            }
        }

        boolean canSleep(long now) {
            return sleepState(now) == SleepState.READY;
        }

        boolean mayConfirmSleep(Report initial, long now) {
            return canSleep(now) && id.equals(initial.id) && run.equals(initial.run)
                && peer.equals(initial.peer) && revision == initial.revision && holding == initial.holding
                && wake == initial.wake;
        }

        String powerDetails() {
            if (!shareStatus)
                return "未共享锁屏和电源状态";
            StringBuilder info = new StringBuilder();
            if (locked != null)
                info.append(locked ? "已锁屏" : "已解锁");
            if (ac != null)
                append(info, ac ? "接电" : "电池供电");
            if (battery != null)
                append(info, battery + "%");
            if (Boolean.TRUE.equals(charging))
                append(info, "充电中");
            return info.length() == 0 ? "电源状态未知" : info.toString();
        }

        private void append(StringBuilder text, String part) {
            if (text.length() > 0)
                text.append(" · ");
            text.append(part);
        }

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

    static String offlinePower(boolean canWake, boolean requested) {
        if (requested)
            return "已请求睡眠";
        return canWake ? "离线" : "未连接";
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
