package org.deskbaton.irprobe;

import android.app.AlertDialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.Toast;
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
    private AlertDialog dialog;
    private boolean running;
    private Panel.DeviceMenu menu;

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
            if (menu != null)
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
            if (menu != null)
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
            say(message);
            return;
        }
        String id = link.endpoint.id;
        if (links.get(id) != link)
            return;
        links.remove(id);
        scenes.disconnected(id);
        if (forgotten) {
            remove(link.endpoint);
            say(message);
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
        if (menu != null)
            devices();
    }

    private void dismiss() {
        menu = null;
        if (dialog != null)
            dialog.dismiss();
        dialog = null;
    }
    private AlertDialog.Builder builder() {
        return new AlertDialog.Builder(app,
            app.dark() ? android.R.style.Theme_Material_Dialog_Alert
                       : android.R.style.Theme_Material_Light_Dialog_Alert);
    }
    private void say(String text) {
        Toast.makeText(app, text, Toast.LENGTH_SHORT).show();
    }

    void devices() {
        if (!running || pairing != null)
            return;
        if (menu == null) {
            dismiss();
            discover();
            menu = panel.new DeviceMenu(this::dismiss);
            dialog = builder().setView(menu).setOnCancelListener(d -> menu = null).create();
            android.view.Window window = dialog.getWindow();
            window.setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
            window.setGravity(android.view.Gravity.BOTTOM);
            dialog.show();
            window.setLayout(Math.min(app.getResources().getDisplayMetrics().widthPixels,
                                 Math.round(480 * app.getResources().getDisplayMetrics().density)),
                android.view.ViewGroup.LayoutParams.WRAP_CONTENT);
        }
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
        dismiss();
        AlertDialog.Builder page =
            builder()
                .setTitle("接线与独立控制")
                .setMessage("Mac　USB-C　·　蓝牙\nWindows　DP　·　光纤转 LINE 1\nSwitch　HDMI 1　·　3.5 mm "
                            + "转 LINE 2\n\n"
                    + "首页点电脑会联动画面和音箱。用手柄先唤醒 Switch 再点「玩 "
                      + "Switch」。返回时先点电脑，再让 Switch 休眠。未自动返回时按显示器按键选源。\n\n"
                    + "在电脑上开启「允许手机唤醒本机」，连接后这里会出现只唤醒按钮。首页的音源和音量可独立遥"
                      + "控。")
                .setPositiveButton("关闭", null);
        long now = SystemClock.elapsedRealtime();
        for (Computer pc : paired.values()) {
            Scenes.Report state = scenes.get(pc.id, now);
            if (state == null ? !canWake(pc.id) : !state.wake)
                continue;
            if ("macos".equals(pc.platform))
                page.setNeutralButton("只唤醒 Mac", (d, i) -> app.wakeOnly(pc));
            else
                page.setNegativeButton("只唤醒 Windows", (d, i) -> app.wakeOnly(pc));
        }
        dialog = page.show();
    }

    private void detail(Computer pc) {
        dismiss();
        Scenes.Report s = scenes.get(pc.id, SystemClock.elapsedRealtime());
        String output = s == null || s.output.isEmpty() ? "" : "\n系统输出 · " + s.output;
        String status = s == null
            ? errors.getOrDefault(pc.id, "等待连接")
            : ((s.control ? "已授权交棒" : "未授权交棒") + " · " + (s.following ? "前台跟随中" : "未跟随")
                  + " · " + (s.game ? "已授权 HDMI 1" : "未授权 HDMI 1"));
        dialog = builder()
                     .setTitle(pc.name)
                     .setMessage(status + "\n"
                         + (canWake(pc.id)             ? "已保存局域网唤醒地址"
                                 : s != null && s.wake ? "可点亮输出，未获得唤醒地址"
                                                       : "未开启手机唤醒")
                         + "\n" + pc.address + " · " + pc.label() + " 对应 " + pc.defaultKey().label
                         + output + "\n\n电脑指纹\n" + pc.id)
                     .setNegativeButton("返回", (d, i) -> devices())
                     .setNeutralButton("解除配对", (d, i) -> unpair(pc))
                     .setPositiveButton("重新连接",
                         (d, i) -> {
                             Link link = links.remove(pc.id);
                             if (link != null)
                                 link.finish();
                             scenes.disconnected(pc.id);
                             app.onDisconnected(pc.id);
                             connect(pc);
                         })
                     .show();
    }

    private void unpair(Computer pc) {
        dismiss();
        boolean connected = scenes.get(pc.id, SystemClock.elapsedRealtime()) != null;
        String warning = connected ? "同时撤销电脑对本机的授权。"
                                   : "仅删除手机上的配对记录。电脑离线，请在电脑的设备管理中解除原有授权。";
        dialog = builder()
                     .setTitle("解除与 " + pc.name + " 的配对？")
                     .setMessage(warning)
                     .setPositiveButton("解除配对",
                         (d, i) -> {
                             if (!connected) {
                                 remove(pc);
                                 return;
                             }
                             Link link = links.get(pc.id);
                             if (link == null || link.request("forget", null, 0) == 0)
                                 say("连接已变化，请重试");
                         })
                     .setNegativeButton("取消", null)
                     .show();
    }

    private void remove(Computer pc) {
        paired.remove(pc.id);
        Link old = links.remove(pc.id);
        if (old != null)
            old.finish();
        scenes.unbind(pc.id);
        for (Link other : links.values()) other.follow(false);
        errors.remove(pc.id);
        prefs.edit().remove(pc.platform).remove("seen." + pc.id).remove("wol." + pc.id).apply();
        app.onDisconnected(pc.id);
    }

    private void manual() {
        dismiss();
        EditText ip = new EditText(app);
        ip.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ip.setSingleLine(true);
        ip.setHint("局域网 IPv4 或 IPv4:端口");
        dialog = builder()
                     .setTitle("添加电脑")
                     .setView(ip)
                     .setNegativeButton("取消", null)
                     .setPositiveButton("连接",
                         (d, i) -> {
                             String[] split = ip.getText().toString().trim().split(":", -1);
                             int port = 47800;
                             try {
                                 if (split.length == 2)
                                     port = Integer.parseInt(split[1]);
                             } catch (NumberFormatException ex) {
                                 port = -1;
                             }
                             if (split.length > 2 || !Wire.local(split[0]) || port < 1 || port > 65535) {
                                 say("请检查局域网 IPv4 和端口");
                                 return;
                             }
                             pair(new Computer("", split[0], split[0], port, ""));
                         })
                     .show();
    }

    private void pair(Computer pc) {
        dismiss();
        if (paired.size() >= 2) {
            say("已绑定两台电脑，请先解除要替换的电脑");
            return;
        }
        pairing = new Link(pc, true, this);
        dialog = builder()
                     .setTitle("连接 " + pc.name)
                     .setMessage("正在核对电脑身份…")
                     .setCancelable(false)
                     .setNegativeButton("取消", (d, i) -> cancelPair())
                     .show();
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
            say("已绑定同平台电脑，需先解除旧设备");
            return;
        }
        dismiss();
        dialog =
            builder()
                .setTitle("核对配对码 · " + name)
                .setMessage(code.substring(0, 3) + " " + code.substring(3)
                    + "\n\n请核对电脑面板上的六位数字。两边一致后，分别在电脑和本机确认。\n\n电脑指纹 · "
                    + fingerprint.substring(0, 12))
                .setCancelable(false)
                .setNegativeButton("取消", (d, i) -> cancelPair())
                .setPositiveButton("一致，配对",
                    (d, i) -> {
                        link.confirm(true);
                        dialog = builder()
                                     .setTitle("等待 " + name + " 确认")
                                     .setMessage("配对码  " + code)
                                     .setCancelable(false)
                                     .setNegativeButton("取消", (a, b) -> cancelPair())
                                     .show();
                    })
                .show();
    }

    @Override
    public boolean approved(Link link, Computer pc) {
        if (!running || pairing != link)
            return false;
        pairing = null;
        dismiss();
        String previous = scenes.id(pc.platform);
        if (previous != null && !previous.equals(pc.id)) {
            say("已绑定同平台电脑，需先解除旧设备");
            return false;
        }
        remember(pc);
        prefs.edit().putString(pc.platform, pc.encode()).apply();
        connect(pc);
        say("已与 " + pc.name + " 配对");
        app.render();
        return true;
    }
}
