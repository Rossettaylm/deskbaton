package org.deskbaton.irprobe;
import static org.deskbaton.irprobe.Remote.Key.*;

import java.io.*;
import java.util.*;

public final class SceneTest {
    static byte[] filled(int b) {
        byte[] result = new byte[32];
        Arrays.fill(result, (byte) b);
        return result;
    }
    static void check(boolean v, String label) {
        if (!v)
            throw new AssertionError(label);
    }
    private static void wakePacket() {
        byte[] packet = WakePacket.magic("02:11:22:33:44:55");
        check(packet.length == 102, "标准 WoL 长度");
        check(Wire.hex(Arrays.copyOf(packet, 6)).equals("ffffffffffff"), "WoL 同步头");
        for (int i = 6; i < packet.length; i += 6)
            check(Wire.hex(Arrays.copyOfRange(packet, i, i + 6)).equals("021122334455"), "只唤醒目标网卡");
        for (String bad : new String[] {"", "00:00:00:00:00:00", "ff:ff:ff:ff:ff:ff", "01:00:00:00:00:01",
                 "0A:GG:0D:00:00:01", "00:11:22:33:44"})
            check(WakePacket.magic(bad) == null, "拒绝无效、组播和广播的网卡地址");
        byte[] ip = {10, 2, 3, (byte) 170};
        byte[] broadcast = WakePacket.broadcast(ip, 26, "10.2.3.145");
        check(Arrays.equals(broadcast, new byte[] {10, 2, 3, (byte) 191}), "按手机的掩码算广播地址");
        for (String bad : new String[] {"8.8.8.8", "10.2.3.002", "10.2.3.70", "10.2.3.128", "10.2.3.191",
                 "10.2.3.170", "example.org"})
            check(WakePacket.broadcast(ip, 26, bad) == null, "拒绝非本网段主机 " + bad);
        check(WakePacket.broadcast(ip, 0, "10.2.3.145") == null, "拒绝无效子网");
        check(WakePacket.broadcast(ip, 32, "10.2.3.145") == null, "拒绝点对点");
        check(WakePacket.broadcast(new byte[16], 24, "10.2.3.145") == null, "只处理本地 IPv4");
    }

    private static void sleepAvailability() {
        Scenes.Report pc = new Scenes.Report("win", "mac", 1, 0);
        pc.control = true;
        check("需授权".equals(pc.sleepState(1).label), "缺权限");
        pc.sleep = true;
        for (String[] item : new String[][] {{"handoff", "交棒中"}, {"transfer", "传输中"},
                 {"update", "更新中"}, {"protected", "保持唤醒"}, {"recent", "已请求"},
                 {"future", "待确认"}, {"", "待确认"}}) {
            pc.sleepBlock = item[0];
            check(item[1].equals(pc.sleepState(1).label) && !pc.canSleep(1), "睡眠原因 " + item[0]);
        }
        pc.sleepBlock = "protected";
        pc.sleepReady = true;
        check(!pc.canSleep(1) && pc.sleepState(1).hint.contains("60 秒"), "保护优先，不在手机计时解锁");
        pc.sleepBlock = "";
        pc.conflict = true;
        check("画面冲突".equals(pc.sleepState(1).label) && !pc.canSleep(1), "持棒冲突");
        pc.conflict = false;
        pc.busy = true;
        check("交棒中".equals(pc.sleepState(1).label), "交棒时不显示可用");
        pc.busy = false;
        check("睡眠".equals(pc.sleepState(1).label) && pc.canSleep(1), "电脑解除保护后可睡眠");
        check(!pc.canSleep(Scenes.FRESH), "过期状态不可用");
    }

    private static void operationFeedback() {
        check(Feedback.sceneNotice("check").isEmpty(), "同步音箱复核画面时不新增场景提示行");
        for (String command : new String[] {"switch", "game", "sleep"})
            check(!Feedback.sceneNotice(command).isEmpty(), "继续显示操作进度 " + command);
        Feedback protection = Feedback.sleepBlocked("Windows", Scenes.SleepState.PROTECTED);
        check(protection.title.contains("Windows") && protection.title.contains("保持唤醒")
            && protection.detail.contains("默认") && protection.detail.contains("60 秒")
            && protection.detail.contains("睡眠"), "睡眠受限说明目标、保护期和下一步");
        check(Feedback.sleepBlocked("Mac", Scenes.SleepState.READY).kind == Feedback.Kind.ERROR,
            "提交未被受理时不能显示已请求睡眠");
        for (Remote.Key key : new Remote.Key[] {DOWN, UP, MUTE}) {
            check(Feedback.infrared(key, true, "").kind == Feedback.Kind.RECEIPT, "连续按键仅在音箱回显");
            check(Feedback.infrared(key, false, "").kind == Feedback.Kind.ERROR, "红外失败仍需提示");
        }
        Feedback manual = Feedback.infrared(LINE2, true, "");
        check(manual.kind == Feedback.Kind.SUCCESS && manual.title.contains("已发送")
            && !manual.title.contains("HDMI"), "单独选音源仅确认已发送");
        check(protection.duration() > manual.duration(), "长说明预留阅读时间");
        Feedback game = Feedback.infrared(LINE2, true, "game");
        check(game.title.contains("已请求 HDMI 1") && game.title.contains("已发送 LINE 2"),
            "同一条提示区分画面请求和音箱发送");
        Feedback failed = Feedback.infrared(LINE2, false, "game");
        check(failed.kind == Feedback.Kind.ERROR && failed.detail.contains("LINE 2"), "联动失败可单独重试");
        Feedback returned = Feedback.infrared(BLUETOOTH, false, "mac");
        check(returned.title.contains("Mac 已接管") && returned.detail.contains("同步音箱"),
            "回程画面已确认时仅提示补发音源");
    }

    private static void manualAddress() {
        java.net.InetSocketAddress pc = Wire.manualAddress(" 10.0.2.2:65535 ");
        check(pc.isUnresolved() && pc.getHostString().equals("10.0.2.2") && pc.getPort() == 65535,
            "手动配对使用指定端口，无需 DNS");
        check(Wire.manualAddress("192.168.1.4").getPort() == 47800, "缺省端口");
        for (String bad : new String[] {"", "a", "1.1.1.1", "10.2.3.400", "10.0.2.2:", "10.0.2.2:0",
                 "10.0.2.2:65536", "10.0.2.2:+8", "10.0.2.2:22:33", "10.0.2.2:99999999999"})
            check(Wire.manualAddress(bad) == null, "地址无效时留在输入框 " + bad);
    }

    public static void main(String[] args) throws Exception {
        wakePacket();
        sleepAvailability();
        operationFeedback();
        manualAddress();
        Scenes.Report idle = new Scenes.Report("mac","win",7,100);
        idle.run = "a";
        idle.control = true;
        check(!idle.canSleep(101), "切屏权限不能代替睡眠权限");
        idle.sleep = true;
        idle.sleepReady = true;
        check(idle.canSleep(101) && !idle.canSleep(4000), "只允许新鲜状态");
        Scenes.Report refreshed = new Scenes.Report("mac","win",7,200);
        refreshed.run = "a";
        refreshed.sleep = refreshed.sleepReady = refreshed.control = true;
        check(refreshed.mayConfirmSleep(idle, 210), "同一台电脑确认睡眠");
        refreshed.holding = true;
        check(!refreshed.mayConfirmSleep(idle, 210), "画面归属改变取消");
        refreshed.holding = false;
        refreshed.busy = true;
        check(!refreshed.mayConfirmSleep(idle, 210), "交棒中拒绝");
        refreshed.busy = false;
        refreshed.sleepReady = false;
        check(!refreshed.mayConfirmSleep(idle, 210), "临时保护阻止睡眠");
        refreshed.sleepReady = true;
        refreshed.locked = true;
        refreshed.battery = 82;
        check(!refreshed.powerDetails().contains("82"), "未授权隐藏详细状态");
        refreshed.shareStatus = true;
        check(refreshed.powerDetails().contains("已锁屏") && refreshed.powerDetails().contains("82%")
                  && !refreshed.powerDetails().contains("接电"), "未知供电不能推断");
        refreshed.run = "b";
        check(!refreshed.mayConfirmSleep(idle, 210), "重启后不重放");
        check(!Scenes.offlinePower(true, false).contains("睡眠"), "普通断线不推断睡眠");
        check(Scenes.offlinePower(true, true).contains("已请求"), "保留请求线索");
        ReturnTest.run();
        check("956131".equals(Wire.code(filled(1), filled(2), filled(3), filled(4))), "配对协议");
        check(Wire.VERSION == 12, "手机睡眠协议版本");
        check("00010aff".equals(Wire.hex(new byte[] {0, 1, 10, -1})), "证书指纹");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        Wire.send(out, "一");
        check("000000050400e4b880".equals(Wire.hex(out.toByteArray())), "帧头与长度");
        check(Wire.read(new ByteArrayInputStream(out.toByteArray())).equals("一"), "中文帧解码");
        for (byte[] frame :
            new byte[][] {{0, 0, 0, 2, 0, 0}, {0, 0, 0, 2, 4, 1}, {0, 0, 0, 1}, {0, 1, 0, 0}}) {
            try {
                Wire.read(new ByteArrayInputStream(frame));
                throw new AssertionError("接受了非法帧");
            } catch (IOException expected) {
            }
        }
        check(Wire.local("192.168.0.2") && !Wire.local("8.8.8.8") && !Wire.local("127.0.0.1")
                && !Wire.local("10.10.256.1") && !Wire.local("fake.local"),
            "仅允许局域网地址");
        Scenes desk = new Scenes();
        desk.bind("win", "windows", LINE1);
        desk.bind("mac", "macos", BLUETOOTH);
        Scenes.Report a = new Scenes.Report("win", "mac", 17, 5000);
        a.holding = true;
        a.following = true;
        a.control = true;
        desk.received(a);
        check(desk.holder(5300) == a && desk.canSwitch(a, "mac", 5300), "持棒方可请求离线目标");
        check(!desk.canSwitch(a, "other", 5300), "仅限授权目标");
        check(!desk.canGame(a, 5300), "交棒权限不隐含 HDMI 权限");
        a.game = true;
        check(desk.canGame(a, 5300), "只有唯一持棒端允许固定 HDMI 1");
        check(desk.holder(12000) == null, "过期不推断");
        Scenes.Report b = new Scenes.Report("mac", "win", 14, 5010);
        b.holding = true;
        desk.received(b);
        check(desk.holder(5300) == null, "双持棒冲突");
        check(!desk.canGame(a, 5300), "冲突时禁止 HDMI 1");
        b.holding = false;
        a.busy = true;
        check(desk.holder(5300) == null, "切换中不可同步");
        a.busy = false;
        check(desk.auto(a, "mac", 1, 5500, 5480, 5000) == BLUETOOTH, "首次发射");
        check(desk.auto(a, "mac", 1, 5510, 5490, 5000) == null, "去重");
        desk.manual(5900);
        check(desk.auto(a, "mac", 2, 6100, 6070, 5700) == null, "手动选源优先");
        check(desk.auto(a, "mac", 3, 8100, 6010, 6000) == null, "旧包不重放");
        check(desk.auto(a, "mac", 4, 8200, 8190, 8010) == BLUETOOTH, "下一轮自动恢复");
        check(desk.auto(a, "win", 5, 8250, 8210, 8010) == null, "不能给错误目标发码");
        check(desk.auto(a, "other", 6, 8300, 8240, 8010) == null, "未配对拒绝");
        desk.disconnected("win");
        check(desk.holder(8510) == null && desk.auto(a, "mac", 7, 8510, 8500, 8300) == null, "退后台或断线");
        check(!desk.canSwitch(a, "mac", 8510), "不接受旧会话");
        check(desk.key("win") == LINE1 && desk.key("mac") == BLUETOOTH, "本地映射");
        Scenes.Report game = new Scenes.Report("win", "mac", 21, 9200);
        game.game = true;
        game.control = true;
        game.run = "test";
        game.phase = "hdmi1_requested";
        desk.received(game);
        check(!desk.canGame(game, 9300), "已离开电脑，不重复触发");
        desk.armGame(game, 6, 9000);
        check(desk.gameResult(game, 6, "failed", 9300) == null, "写入失败绝不选源");
        desk.armGame(game, 7, 9000);
        check(desk.gameResult(game, 8, "hdmi1_requested", 9300) == null, "其他请求不发");
        check(desk.gameResult(game, 7, "hdmi1_requested", 9300) == LINE2, "成功写入只允许 LINE 2");
        check(desk.gameResult(game, 7, "hdmi1_requested", 9400) == null, "不重复");
        desk.armGame(game, 8, 9200);
        desk.manual(9250);
        check(desk.gameResult(game, 8, "hdmi1_requested", 9500) == null, "尊重用户手动选源");
        desk.armGame(game, 9, 9600);
        desk.clear();
        desk.received(game);
        check(desk.gameResult(game, 9, "hdmi1_requested", 9800) == null, "退后台只展示历史，不能补发");
        check(desk.hdmiRequested(9800), "未确认电脑时保留返回提示");
        desk.armGame(game, 10, 5000);
        check(desk.gameResult(game, 10, "hdmi1_requested", 9900) == null, "超时不发");
        desk.armGame(game, 11, 9800);
        game.run = "another";
        check(desk.gameResult(game, 11, "hdmi1_requested", 9900) == null, "进程变化不发");
        desk.armGame(game, 12, 9800);
        desk.disconnected("win");
        desk.received(game);
        check(desk.gameResult(game, 12, "hdmi1_requested", 9900) == null, "重连不发");
        desk.armGame(game, 13, 9800);
        game.holding = true;
        check(!desk.hdmiRequested(9900) && desk.gameResult(game, 13, "hdmi1_requested", 9900) == null,
            "已返回电脑时忽略旧 HDMI 回包");
        try {
            desk.bind("x", "macos", UP);
            throw new AssertionError("音量不允许自动联动");
        } catch (IllegalArgumentException expected) {
        }
        System.out.println("Android 场景、操作提示、协议帧、重连与手动选源测试通过");
    }
}
