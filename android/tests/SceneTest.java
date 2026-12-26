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
    public static void main(String[] args) throws Exception {
        check("956131".equals(Wire.code(filled(1), filled(2), filled(3), filled(4))), "配对协议");
        check(Wire.VERSION == 10, "HDMI 1 版本");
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
        System.out.println("Android 场景、协议帧、重连与手动选源测试通过");
    }
}
