package org.deskbaton.irprobe;

import static org.deskbaton.irprobe.Remote.Key.*;
import static org.deskbaton.irprobe.SceneTest.check;
import static org.deskbaton.irprobe.ReturnPlan.Stage.*;

final class ReturnTest implements ReturnPlan.Commands {
    final Scenes desk = new Scenes();
    final ReturnPlan plan = new ReturnPlan("mac", "win", true, 100);
    final Scenes.Report mac = new Scenes.Report("mac", "win", 1, 100);
    final Scenes.Report win = new Scenes.Report("win", "mac", 5, 100);
    int serial, activate, returned, checkMac, checkWin, handoffs;

    ReturnTest() {
        desk.bind("mac", "macos", BLUETOOTH);
        desk.bind("win", "windows", LINE1);
        mac.control = win.control = mac.wake = win.wake = true;
        mac.peerOnline = win.peerOnline = true;
        mac.run = "a";
        win.run = "b";
        win.phase = "hdmi1_requested";
        desk.received(win);
    }
    @Override
    public long send(Scenes.Report pc, String action, String target) {
        int next = ++serial;
        switch (action) {
            case "activate":
                check(pc == mac && activate == 0 && target == null, "只准备一次选中的主机");
                activate = next;
                break;
            case "check":
                if (pc.id.equals("mac"))
                    checkMac = next;
                else
                    checkWin = next;
                break;
            case "return":
                check("win".equals(pc.id) && "mac".equals(target) && ++handoffs == 1, "只从持棒端交棒一次");
                returned = next;
                break;
            default:
                throw new AssertionError(action);
        }
        return next;
    }
    void tick(long now) {
        plan.advance(desk, now, this);
    }
    void data(Scenes.Report r, int seq, String result, long now) {
        desk.received(r);
        plan.reply(r, seq, result, now);
        tick(now);
    }
    void search() {
        tick(110);
        check(plan.stage == CONNECTING && serial == 0, "不能靠另一台电脑猜测唤醒成功");
        desk.received(mac);
        tick(120);
        check(activate > 0 && plan.stage == PREPARING, "等待同一目标点亮输出");
        data(mac, activate, "queued", 180);
        tick(1200);
        check(checkMac > 0 && checkWin > 0 && returned == 0 && plan.stage == SEARCHING, "两端只读检查");
    }
    void wrongFirst() {
        search();
        win.holding = true;
        data(win, 0, "ok", 1220);
        check(returned == 0, "旧持棒快照不会产生切屏");
        data(win, checkWin, "ok", 1250);
        check(returned == 0, "目标也要完成新鲜复核");
        data(mac, checkMac, "ok", 1290);
        check(returned > 0 && plan.stage == HANDOFF, "先到另一台再请求交棒");
    }
    static void independentWake() {
        Scenes desk = new Scenes();
        desk.bind("mac", "macos", BLUETOOTH);
        ReturnPlan only = ReturnPlan.wakeOnly("mac", 0);
        Scenes.Report mac = new Scenes.Report("mac", "peer-not-connected", 42, 600);
        mac.control = mac.wake = true;
        int[] sent = {0};
        ReturnPlan.Commands one = (pc, action, target) -> {
            check(pc == mac && target == null && "activate".equals(action), "只点亮授权的这台电脑");
            return ++sent[0];
        };
        only.advance(desk, 150, one);
        check(sent[0] == 0 && only.stage == CONNECTING, "只唤醒仍需等目标通过身份验证");
        desk.received(mac);
        only.advance(desk, 640, one);
        only.reply(mac, 1, "queued", 670);
        only.advance(desk, 700, one);
        only.advance(desk, 45000, one);
        check(only.stage == PREPARED && only.finished() && sent[0] == 1, "不查画面、不交棒、不发音源");
        ReturnPlan revoked = ReturnPlan.wakeOnly("mac", 700);
        revoked.advance(desk, 800, one);
        mac.wake = false;
        revoked.reply(mac, 2, "queued", 880);
        check(revoked.stage == FAILED, "撤权时不接受迟到的回执");
        ReturnPlan blocked = ReturnPlan.wakeOnly("mac", 900);
        blocked.advance(desk, 950, one);
        check(blocked.stage == FAILED && sent[0] == 2, "只唤醒也需要单独授权");
    }

    static void run() {
        independentWake();
        Scenes reversed = new Scenes();
        reversed.bind("win", "windows", LINE1);
        reversed.bind("mac", "macos", BLUETOOTH);
        ReturnPlan windows = new ReturnPlan("win", "mac", true, 0);
        Scenes.Report onlyWin = new Scenes.Report("win", "mac", 1, 100);
        onlyWin.run = "win-only";
        onlyWin.wake = onlyWin.control = true;
        reversed.received(onlyWin);
        ReturnPlan.Commands calls = (pc, action, dest) -> {
            check(pc == onlyWin && dest == null, "Mac 离线时只找 Windows");
            return "activate".equals(action) ? 1 : 2;
        };
        windows.advance(reversed, 110, calls);
        windows.reply(onlyWin, 1, "recent", 120);
        windows.advance(reversed, 1300, calls);
        onlyWin.holding = true;
        windows.reply(onlyWin, 2, "ok", 1450);
        windows.advance(reversed, 1450, calls);
        check(
            windows.stage == DONE && reversed.key(windows.target) == LINE1, "仅 Windows 在线也能返回 LINE 1");
        ReturnTest t = new ReturnTest();
        t.search();
        t.mac.holding = true;
        t.data(t.mac, 0, "ok", 1220);
        check(t.plan.stage == SEARCHING, "普通在线快照不足以同步");
        t.data(t.mac, t.checkMac, "ok", 1240);
        check(t.plan.stage == DONE && t.handoffs == 0, "直接到达，不重复交棒");
        t.tick(47000);
        check(t.plan.stage == DONE && t.handoffs == 0, "完成状态不可重放");

        t = new ReturnTest();
        t.wrongFirst();
        t.win.own = true;
        t.win.request = 3;
        t.win.phase = "confirming";
        t.win.holding = false;
        t.win.busy = true;
        t.data(t.win, t.returned, "accepted", 1370);
        int previous = t.checkMac;
        t.mac.holding = true;
        t.data(t.mac, 0, "ok", 1400);
        check(t.plan.stage == HANDOFF, "写入成功和目标心跳都不能提前发音源");
        t.win.busy = false;
        t.win.phase = "completed";
        t.data(t.win, 0, "ok", 1700);
        check(t.plan.stage == HANDOFF, "源端先确认，必须等目标上报本轮接棒");
        Scenes.Report arrived = new Scenes.Report("mac", "win", 3, 1800);
        arrived.phase = "received";
        arrived.run = "a";
        arrived.wake = arrived.control = arrived.holding = true;
        t.data(arrived, 0, "ok", 1800);
        t.tick(3300);
        check(t.plan.stage == VERIFYING && t.checkMac != previous, "交棒完成后单独复核目标");
        t.data(arrived, previous, "ok", 3340);
        check(t.plan.stage != DONE, "过期回执不能驱动红外");
        t.data(arrived, t.checkMac, "ok", 3400);
        check(t.plan.stage == DONE && t.handoffs == 1, "确认目标一次");

        t = new ReturnTest();
        t.wrongFirst();
        t.data(t.win, t.returned, "changed", 1360);
        check(t.plan.stage == FAILED, "不重试未受理的交棒");
        t = new ReturnTest();
        t.search();
        t.mac.wake = false;
        t.tick(1350);
        check(t.plan.stage == FAILED, "撤权中止");
        t = new ReturnTest();
        t.search();
        t.plan.cancel();
        t.mac.holding = true;
        t.data(t.mac, t.checkMac, "ok", 1520);
        check(t.plan.stage == CANCELED, "取消后不再联动");
        t = new ReturnTest();
        t.search();
        t.win.busy = true;
        t.tick(1250);
        check(t.plan.stage == FAILED, "不能认领别人的交棒");
        t = new ReturnTest();
        t.search();
        t.mac.holding = t.win.holding = true;
        t.data(t.mac, t.checkMac, "ok", 1500);
        t.data(t.win, t.checkWin, "ok", 1520);
        check(t.plan.stage != DONE && t.handoffs == 0, "双持棒不操作");
        t = new ReturnTest();
        t.search();
        t.mac.holding = true;
        t.data(t.mac, t.checkMac, "ok", 45100);
        check(t.plan.stage == TIMEOUT && t.handoffs == 0, "过期不响");
        t = new ReturnTest();
        t.search();
        t.plan.disconnected("mac");
        t.tick(1400);
        check(t.plan.stage == FAILED, "已建立的会话丢失时停止");
        t = new ReturnTest();
        t.search();
        t.win.peerOnline = false;
        t.win.holding = true;
        t.data(t.win, t.checkWin, "ok", 1250);
        t.data(t.mac, t.checkMac, "ok", 1290);
        check(t.handoffs == 0, "不能在电脑间连接断开时离线直切");
    }
}
