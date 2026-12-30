package org.deskbaton.irprobe;

import static org.deskbaton.irprobe.Feedback.*;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONObject;

final class Connections implements Link.Listener {
    private final MainActivity app;
    private final Panel panel;
    private final SharedPreferences prefs;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final boolean ir;
    private final Map<String, Computer> paired = new LinkedHashMap<>();
    private final Map<String, Computer> nearby = new LinkedHashMap<>();
    private final Map<String, Link> links = new LinkedHashMap<>();
    private final Map<String, String> errors = new LinkedHashMap<>();
    private final Scenes scenes;
    private Discovery discovery;
    private Link pairing;
    private DeskDialog dialog;
    private boolean running;

    Connections(MainActivity app, Scenes scenes, boolean ir, Panel panel) {
        this.panel = panel;
        this.app = app;
        this.scenes = scenes;
        this.ir = ir;
        prefs = app.getSharedPreferences("desktop", Context.MODE_PRIVATE);
        for (String slot : new String[] {"macos", "windows"}) {
            Computer pc = Computer.decode(prefs.getString(slot, ""));
            if (pc != null && pc.platform.equals(slot))
                remember(pc);
        }
    }

    private void remember(Computer pc) {
        paired.put(pc.id, pc);
        scenes.bind(pc.id, pc.platform, pc.defaultKey());
    }

    int size() {
        return paired.size();
    }
    Link get(String id) {
        return links.get(id);
    }

    Computer computer(String id) {
        return paired.get(id);
    }

    String wakeAddress(String id) {
        return paired.containsKey(id) ? prefs.getString("wol." + id, "") : "";
    }

    boolean canWake(String id) {
        return !wakeAddress(id).isEmpty();
    }

    boolean requestedSleep(String id) {
        return id != null && prefs.contains("slept." + id);
    }

    private String lastOnline(String id) {
        long time = prefs.getLong("online." + id, 0);
        if (time == 0)
            return "";
        String stamp = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                           .format(new java.util.Date(time));
        return "\n上次在线 · " + stamp + (requestedSleep(id) ? " · 已请求睡眠" : "");
    }

    void confirmSleep(Computer pc, Runnable confirm) {
        DeskDialog page = new DeskDialog(app);
        page.header(R.drawable.sleep, "让 " + pc.label() + " 睡眠？", pc.name);
        page.message("只让这台电脑睡眠，画面可能消失。\n不会主动切屏或切换音箱。");
        if (!canWake(pc.id))
            page.warning("未保存唤醒地址，之后可能需要手动唤醒。");
        page.actions("取消", null, "睡眠", confirm);
        show(page);
    }

    void reconnect(String id) {
        Computer pc = paired.get(id);
        if (pc != null)
            connect(pc);
    }

    void start() {
        running = true;
        if (!paired.isEmpty())
            discover();
        for (Computer pc : paired.values()) connect(pc);
    }

    void stop() {
        running = false;
        ui.removeCallbacksAndMessages(null);
        dismiss();
        if (discovery != null) {
            discovery.close();
            discovery = null;
        }
        nearby.clear();
        if (pairing != null)
            pairing.finish();
        pairing = null;
        for (Link link : links.values()) link.finish();
        links.clear();
        scenes.clear();
    }

    private void discover() {
        if (discovery != null)
            return;
        discovery = new Discovery(app, pc -> {
            if (!running)
                return;
            nearby.put(pc.id, pc);
            Computer old = paired.get(pc.id);
            if (old != null && !links.containsKey(pc.id))
                connect(old);
            if (dialog instanceof Panel.DeviceMenu)
                devices();
        });
        discovery.start();
    }

    private void connect(Computer pc) {
        if (!running || links.containsKey(pc.id) || !paired.containsKey(pc.id))
            return;
        Computer found = nearby.get(pc.id);
        if (found != null)
            pc = new Computer(pc.id, pc.name, found.address, found.port, pc.platform);
        Link link = new Link(pc, false, this);
        links.put(pc.id, link);
        link.start();
    }

    @Override
    public void state(Link link, Scenes.Report report, JSONObject data, long sentAt) {
        if (!running || links.get(report.id) != link)
            return;
        boolean fresh = scenes.get(report.id, SystemClock.elapsedRealtime()) == null;
        scenes.received(report);
        long now = System.currentTimeMillis();
        String online = "online." + report.id, slept = "slept." + report.id;
        if (fresh || Math.abs(now - prefs.getLong(online, 0)) >= 30000)
            prefs.edit().putLong(online, now).apply();
        if ("sleep_queued".equals(data.optString("result")))
            prefs.edit().putLong(slept, now).putLong(online, now).apply();
        else if (requestedSleep(report.id) && (fresh || report.sleepFailed
                     || Math.abs(now - prefs.getLong(slept, 0)) >= 12000)) {
            prefs.edit().remove(slept).apply();
            if (!fresh)
                app.sleepUnconfirmed(link.endpoint, report.sleepFailed);
        }
        // 只有通过原证书校验的状态可更新地址。发现广播只用于尝试建立连接。
        String address = report.wake && !data.isNull("wol_mac") ? data.optString("wol_mac") : "";
        String saved = wakeAddress(report.id);
        if (!saved.equals(address)) {
            if (WakePacket.magic(address) == null)
                address = "";
            SharedPreferences.Editor edit = prefs.edit();
            if (address.isEmpty())
                edit.remove("wol." + report.id);
            else
                edit.putString("wol." + report.id, address);
            edit.apply();
        }
        link.wakeSaved(!address.isEmpty());
        link.follow(ir && scenes.key(report.peer) != null && !report.id.equals(report.peer));
        errors.remove(report.id);
        if (fresh) {
            Computer old = paired.get(report.id);
            if (old != null
                && (!link.endpoint.address.equals(old.address) || link.endpoint.port != old.port)) {
                paired.put(report.id, link.endpoint);
                prefs.edit().putString(old.platform, link.endpoint.encode()).apply();
            }
            if (dialog instanceof Panel.DeviceMenu)
                devices();
        }
        app.onState(link, report, data, sentAt);
    }

    @Override
    public void closed(Link link, String message, boolean forgotten) {
        if (!running)
            return;
        if (link == pairing) {
            pairing = null;
            dismiss();
            app.feedback(error("配对未完成", message));
            return;
        }
        String id = link.endpoint.id;
        if (links.get(id) != link)
            return;
        links.remove(id);
        scenes.disconnected(id);
        if (forgotten) {
            remove(link.endpoint);
            app.feedback(link.revoked() ? info(link.endpoint.label() + " 已解除配对")
                                        : success("已解除与 " + link.endpoint.label() + " 的配对"));
        } else {
            errors.put(id, message);
            app.onDisconnected(id);
            if (!message.contains("解除配对") && !message.contains("版本不一致")) {
                ui.postDelayed(() -> {
                    Computer c = paired.get(id);
                    if (c != null)
                        connect(c);
                }, 3200);
            }
        }
        if (dialog instanceof Panel.DeviceMenu)
            devices();
    }

    private void dismiss() {
        if (dialog != null)
            dialog.dismiss();
        dialog = null;
    }

    private void show(DeskDialog page) {
        dismiss();
        panel.clearToast();
        dialog = page;
        page.show(() -> {
            if (dialog == page)
                dialog = null;
        });
    }

    DeskView foreground() {
        return dialog != null && dialog.isShowing() ? dialog : panel;
    }

    void devices() {
        if (!running || pairing != null)
            return;
        if (!(dialog instanceof Panel.DeviceMenu)) {
            discover();
            show(panel.new DeviceMenu(this::dismiss));
        }
        Panel.DeviceMenu menu = (Panel.DeviceMenu)dialog;
        menu.clear();
        LinearLayout known = paired.isEmpty() ? null : menu.group("已配对");
        long now = SystemClock.elapsedRealtime();
        for (Computer pc : paired.values()) {
            Scenes.Report s = scenes.get(pc.id, now);
            String status = s == null ? errors.getOrDefault(pc.id, "正在连接")
                : s.holding           ? "当前电脑"
                : s.busy              ? "切换中"
                                      : "在线";
            menu.item(known, "macos".equals(pc.platform) ? R.drawable.mac : R.drawable.win,
                pc.name, status, () -> detail(pc));
        }
        LinearLayout found = null;
        for (Computer candidate : nearby.values()) {
            if (paired.containsKey(candidate.id))
                continue;
            if (found == null)
                found = menu.group("附近的电脑");
            menu.item(found, R.drawable.plus, candidate.name, "配对 · " + candidate.address,
                () -> pair(candidate));
        }
        LinearLayout tools = menu.group("工具");
        menu.item(tools, R.drawable.plus, "按地址添加电脑", "", this::manual);
        menu.item(tools, R.drawable.sync, "刷新画面归属", "", () -> {
            dismiss();
            app.refresh();
        });
        menu.item(tools, R.drawable.guide, "接线与独立控制", "", this::about);
    }

    private void about() {
        DeskDialog page = new DeskDialog(app);
        page.header(R.drawable.guide, "接线与独立控制", "").addView(page.closeButton(page::dismiss));
        LinearLayout routes = page.group(page.body, "");
        page.item(routes, R.drawable.mac, "Mac", "USB-C  ·  蓝牙", null);
        page.item(routes, R.drawable.win, "Windows", "DP  ·  光纤转 LINE 1", null);
        page.item(routes, R.drawable.switch_logo, "Switch", "HDMI 1  ·  3.5 mm 转 LINE 2", null);
        page.message("点电脑联动画面和音箱，音源和音量可单独控制。");
        page.message("先用手柄唤醒 Switch，再点「Switch」。返回时先点电脑，再让 Switch 休眠。若未自动返回，用显示器按键选源。");
        long now = SystemClock.elapsedRealtime();
        boolean available = false;
        for (Computer pc : paired.values()) {
            Scenes.Report state = scenes.get(pc.id, now);
            if (state == null ? !canWake(pc.id) : !state.wake)
                continue;
            available = true;
            page.option("只唤醒 " + pc.label(), false, () -> app.wakeOnly(pc));
        }
        if (!available)
            page.warning("在电脑上开启「允许手机唤醒本机」并连接一次，即可单独唤醒电脑。");
        show(page);
    }

    private final class Detail extends DeskDialog {
        final Computer pc;
        final TextView status, power, sleep, wake, access, audio;

        Detail(Computer pc) {
            super(app);
            this.pc = pc;
            header("macos".equals(pc.platform) ? R.drawable.mac : R.drawable.win, pc.name,
                pc.label() + " · " + pc.address);
            LinearLayout data = group(body, "");
            status = value(data, "连接");
            power = value(data, "电源");
            sleep = value(data, "睡眠");
            wake = value(data, "唤醒");
            access = value(data, "权限");
            audio = value(data, "音箱");
            fingerprint(pc.id);
            actions("返回", Connections.this::devices, "重新连接", () -> {
                Link link = links.remove(pc.id);
                if (link != null)
                    link.finish();
                scenes.disconnected(pc.id);
                app.onDisconnected(pc.id);
                connect(pc);
                app.feedback(info("正在重新连接 " + pc.label() + "…"));
            });
            option("解除配对", true, () -> unpair(pc));
            refresh();
        }

        private void update(TextView field, String text) {
            if (!text.contentEquals(field.getText()))
                field.setText(text);
        }

        void refresh() {
            long now = SystemClock.elapsedRealtime();
            Scenes.Report s = scenes.get(pc.id, now);
            update(status, s == null ? errors.getOrDefault(pc.id, "等待连接") + lastOnline(pc.id)
                : s.busy ? "交棒中" : s.holding ? "在线 · 当前电脑" : "在线");
            update(power, s == null ? "未知" : s.powerDetails());
            update(sleep, s == null ? "未连接" : requestedSleep(pc.id) ? "已请求睡眠"
                : !s.sleep ? "未授权" : s.canSleep(now) ? "已授权，可睡眠" : "已授权 · " + s.sleepState(now).label);
            update(wake, canWake(pc.id) ? "已保存局域网唤醒地址"
                : s == null ? "未保存唤醒地址" : s.wake ? "可点亮屏幕，暂无唤醒地址" : "未开启手机唤醒");
            update(access, s == null ? "未连接" : (s.control ? "允许交棒" : "未授权交棒") + " · "
                + (s.following ? "前台跟随中" : "未跟随") + " · "
                + (s.game ? "允许 HDMI 1" : "未授权 HDMI 1"));
            update(audio, pc.label() + " 对应 " + pc.defaultKey().label
                + (s == null || s.output.isEmpty() ? "" : "\n系统输出 · " + s.output));
        }
    }

    void refreshDetail() {
        if (dialog instanceof Detail && dialog.isShowing())
            ((Detail)dialog).refresh();
    }

    void detail(Computer pc) {
        show(new Detail(pc));
    }

    private void unpair(Computer pc) {
        boolean connected = scenes.get(pc.id, SystemClock.elapsedRealtime()) != null;
        DeskDialog page = new DeskDialog(app, DeskDialog.Style.DANGER);
        page.header(R.drawable.unlink, "解除配对？", pc.name);
        if (connected)
            page.message("手机和电脑都会删除配对记录。\n再次连接需要重新配对。");
        else
            page.warning("电脑离线，只能删除手机上的配对记录。请在这台电脑的设备管理中解除原有授权。");
        page.actions("取消", null, "解除配对", () -> {
            if (!connected) {
                remove(pc);
                app.feedback(info("已从手机移除 " + pc.label(), "请在电脑的设备管理中解除原有授权"));
                return;
            }
            Link link = links.get(pc.id);
            if (link == null || link.request("forget", null, 0) == 0)
                app.feedback(error("未能解除配对", "连接已变化，请重试"));
        });
        show(page);
    }

    private void remove(Computer pc) {
        if (dialog instanceof Detail && ((Detail)dialog).pc.id.equals(pc.id))
            dismiss();
        paired.remove(pc.id);
        Link old = links.remove(pc.id);
        if (old != null)
            old.finish();
        scenes.unbind(pc.id);
        for (Link other : links.values()) other.follow(false);
        errors.remove(pc.id);
        prefs.edit().remove(pc.platform).remove("seen." + pc.id).remove("wol." + pc.id)
            .remove("online." + pc.id).remove("slept." + pc.id).apply();
        app.onDisconnected(pc.id);
    }

    private void manual() {
        show(new AddressDialog(app, target -> pair(new Computer("", target.getHostString(),
            target.getHostString(), target.getPort(), ""))));
    }

    private void pair(Computer pc) {
        if (paired.size() >= 2) {
            app.feedback(info("已配对两台电脑", "请先解除与旧电脑的配对"));
            return;
        }
        pairing = new Link(pc, true, this);
        DeskDialog page = new DeskDialog(app);
        page.header(0, "正在核对电脑身份", pc.name);
        page.requireChoice();
        page.actions("取消", this::cancelPair, null, null);
        show(page);
        pairing.start();
    }

    private void cancelPair() {
        if (pairing != null)
            pairing.finish();
        pairing = null;
        dismiss();
    }

    @Override
    public void compare(Link link, String name, String code, String fingerprint, String platform) {
        if (!running || pairing != link)
            return;
        if (scenes.id(platform) != null || paired.containsKey(fingerprint)) {
            cancelPair();
            app.feedback(info("已配对同平台电脑", "请先解除与旧电脑的配对"));
            return;
        }
        DeskDialog page = new DeskDialog(app);
        page.header(R.drawable.devices, "核对配对码", name);
        page.requireChoice();
        page.code(code);
        page.message("请核对电脑上的六位数字。\n两边一致后，在电脑和手机上分别确认。");
        page.fingerprint(fingerprint.substring(0, 12));
        page.actions("取消", this::cancelPair, "一致，配对", () -> {
            link.confirm(true);
            DeskDialog wait = new DeskDialog(app);
            wait.header(0, "等待电脑确认", name);
            wait.requireChoice();
            wait.code(code);
            wait.actions("取消", this::cancelPair, null, null);
            show(wait);
        });
        show(page);
    }

    @Override
    public boolean approved(Link link, Computer pc) {
        if (!running || pairing != link)
            return false;
        pairing = null;
        dismiss();
        String previous = scenes.id(pc.platform);
        if (previous != null && !previous.equals(pc.id)) {
            app.feedback(info("已配对同平台电脑", "请先解除与旧电脑的配对"));
            return false;
        }
        remember(pc);
        prefs.edit().putString(pc.platform, pc.encode()).apply();
        connect(pc);
        app.feedback(success("已配对 · " + pc.name));
        return true;
    }
}
