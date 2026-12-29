package org.deskbaton.irprobe;

import static org.deskbaton.irprobe.Remote.Key.*;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.SharedPreferences;
import android.hardware.ConsumerIrManager;
import android.net.ConnectivityManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

public final class MainActivity extends Activity implements Panel.Actions {
    private final Scenes scenes = new Scenes();
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private Remote remote;
    private ConsumerIrManager ir;
    private boolean infrared, active;
    private Panel panel;
    private Connections computers;
    private SharedPreferences prefs;
    private String note = "", missTarget = "", missId = "", missSource = "";
    private long noteUntil;
    private Link waiting;
    private ReturnPlan returning;
    private Thread wakeWorker;
    private boolean wakeSent;
    private long sequence, until;
    private String operation = "";
    private long expectedRevision;
    private volatile long manual;
    private volatile long generation;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!active)
                return;
            if (waiting != null && SystemClock.elapsedRealtime() > until) {
                waiting = null;
                hint("sleep".equals(operation) ? "未收到睡眠回执，请核对电脑状态" : "未收到电脑确认，请核对画面后再操作");
            }
            advanceReturn();
            render();
            ui.postDelayed(this, 600);
        }
    };

    private String prepare() {
        try (InputStream config = getAssets().open("edifier.properties")) {
            remote = new Remote(config);
        } catch (Exception e) {
            return "音箱配置不可用";
        }
        try {
            ir = getSystemService(ConsumerIrManager.class);
            if (ir == null || !ir.hasIrEmitter())
                return "手机没有红外发射器";
            ConsumerIrManager.CarrierFrequencyRange[] ranges = ir.getCarrierFrequencies();
            if (ranges != null)
                for (ConsumerIrManager.CarrierFrequencyRange r : ranges)
                    if (r.getMinFrequency() <= Nec.HZ && r.getMaxFrequency() >= Nec.HZ)
                        return null;
            return "无法使用 38 kHz 红外";
        } catch (RuntimeException e) {
            return "红外服务暂不可用";
        }
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("desktop", MODE_PRIVATE);
        String error = prepare();
        infrared = error == null;
        panel = new Panel(this, error, this);
        computers = new Connections(this, scenes, infrared, panel);
        setContentView(panel);
        if (Build.VERSION.SDK_INT >= 30) {
            getWindow().setDecorFitsSystemWindows(false);
            panel.setOnApplyWindowInsetsListener((v, i) -> {
                android.graphics.Insets safe =
                    i.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return i;
            });
            int light = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                | WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
            getWindow().getInsetsController().setSystemBarsAppearance(panel.dark ? 0 : light, light);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        active = true;
        generation++;
        if (remote != null)
            remote.setForeground(true);
        computers.start();
        tick.run();
    }
    @Override
    protected void onPause() {
        active = false;
        generation++;
        if (remote != null)
            remote.setForeground(false);
        waiting = null;
        stopReturn();
        note = "";
        ui.removeCallbacksAndMessages(null);
        panel.resetFeedback();
        computers.stop();
        super.onPause();
    }
    @Override
    protected void onDestroy() {
        sender.shutdownNow();
        super.onDestroy();
    }
    private boolean unlocked() {
        return getSystemService(PowerManager.class).isInteractive()
            && !getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    @Override
    public void devices() {
        stopReturn();
        render();
        computers.devices();
    }

    private boolean enable(String platform, Scenes.Report holder, long now) {
        String id = scenes.id(platform);
        if (returning != null)
            return returning.target.equals(id);
        if (waiting != null || scenes.busy(now) != null)
            return false;
        if (holder == null && id != null) {
            Scenes.Report pc = scenes.get(id, now);
            return computers.size() == 2 && (pc != null ? pc.control : computers.canWake(id));
        }
        return id == null
            || (holder != null && (holder.id.equals(id) ? infrared : scenes.canSwitch(holder, id, now)));
    }

    private String progress(Scenes.Report r) {
        switch (r.phase) {
            case "waking":
                return "正在唤醒目标电脑…";
            case "reconnecting":
                return "等待目标电脑重新连接…";
            case "preparing":
                return "正在准备交接键鼠…";
            case "switching":
                return "正在切换显示器…";
            case "selecting_hdmi1":
                return "正在请求 HDMI 1…";
            case "confirming":
            case "receiving":
                return "等待目标电脑确认画面…";
            default:
                return "正在确认当前电脑…";
        }
    }

    void render() {
        if (!active)
            return;
        long now = SystemClock.elapsedRealtime();
        Scenes.Report holder = scenes.holder(now), busy = scenes.busy(now);
        boolean mac = holder != null && holder.id.equals(scenes.id("macos"));
        String platform = holder == null ? "" : mac ? "macos" : "windows";
        boolean ready = holder != null && holder.following && scenes.key(holder.peer) != null && infrared;
        boolean missed = holder != null && holder.id.equals(missTarget) && infrared;
        boolean sync = holder != null && infrared && waiting == null && busy == null && returning == null;
        boolean canGame = returning == null && waiting == null && scenes.canGame(holder, now);
        boolean requested = scenes.hdmiRequested(now) && waiting == null;
        String gameInfo = canGame             ? "先用手柄唤醒"
            : requested                       ? "已请求 HDMI 1"
            : waiting != null || busy != null ? "请稍候"
            : computers.size() < 2            ? "请先配对电脑"
            : holder == null                  ? "等待画面确认"
                                              : "需授权 HDMI 1";
        String badge = missed ? "音箱待同步" : ready ? "联动就绪" : "独立控制";
        String route = holder == null ? (infrared ? "离线红外遥控" : "红外不可用")
            : mac                     ? "Mac 对应蓝牙"
                                      : "Windows 对应 LINE 1";
        if (busy != null || waiting != null)
            route = "等待画面确认";
        if (requested) {
            route = "已请求 HDMI 1";
            badge = "已请求切换";
        } else if (holder == null && busy == null && computers.size() == 2) {
            boolean online =
                scenes.get(scenes.id("macos"), now) != null || scenes.get(scenes.id("windows"), now) != null;
            boolean available =
                computers.canWake(scenes.id("macos")) || computers.canWake(scenes.id("windows"));
            badge = online ? "画面待确认" : available ? "可唤醒电脑" : "独立控制";
            route = online ? "尚未确认当前电脑" : "电脑未连接";
        }
        String pending = "sleep".equals(operation) ? "正在请求电脑睡眠…"
            : "game".equals(operation) ? "正在请求 HDMI 1…"
            : "check".equals(operation)           ? "正在复核当前画面…"
                                                    : "正在请求交棒…";
        String message = busy != null ? progress(busy)
            : waiting != null         ? pending
            : now < noteUntil         ? note
            : missed                  ? "当前为 " + (mac ? "Mac" : "Windows") + "，音源指令尚未发送。"
                                      : "";
        if (returning != null) {
            String name = targetName();
            badge = returning.stage == ReturnPlan.Stage.CONNECTING ? "正在唤醒"
                : submitted()                                      ? "正在交棒"
                                                                   : "等待画面";
            route = returning.onlyWake() ? "保留当前音源" : "等待 " + name + " 接管";
            gameInfo = returning.onlyWake() ? "正在唤醒电脑" : "等待返回电脑";
            message = returnMessage(name);
            if (returning.onlyWake())
                badge = "正在唤醒";
        }
        panel.render(platform, canGame, gameInfo, badge, route, sync, message);
        boolean available = waiting == null && busy == null && returning == null;
        showComputer(panel.mac, holder, now, available);
        showComputer(panel.win, holder, now, available);
        computers.refreshDetail();
    }

    private void showComputer(Panel.SceneCard card, Scenes.Report holder, long now, boolean available) {
        String id = scenes.id(card.platform);
        boolean enabled = enable(card.platform, holder, now);
        if (id == null) {
            card.singleAction(enabled, "未配对", R.drawable.plus, "去配对");
            return;
        }
        Scenes.Report pc = scenes.get(id, now);
        boolean current = pc != null && pc == holder;
        boolean requested = computers.requestedSleep(id);
        boolean pending = returning != null && returning.target.equals(id);
        String detail = card.path;
        String status;
        int tone, icon;
        String operationLabel;
        if (pc == null) {
            boolean wake = computers.canWake(id);
            detail = Scenes.offlinePower(wake, requested);
            if (enabled && !pending) {
                status = wake ? "唤醒并切换" : "windows".equals(card.platform) ? "直切 DP" : "尝试唤醒并切换";
            } else {
                status = wake ? "可单独唤醒" : "唤醒地址未保存";
            }
            tone = enabled ? panel.accent : panel.sub;
            icon = wake ? R.drawable.wake : R.drawable.guide;
            operationLabel = wake ? "仅唤醒" : "设备详情";
        } else {
            boolean locked = Boolean.TRUE.equals(pc.locked);
            status = current ? "当前画面" : locked ? "已锁屏" : "在线";
            if (current && locked)
                detail = "已锁屏";
            if (pc.battery != null)
                status += " · " + pc.battery + "%";
            else if (!current && enabled && !pending)
                status += " · 点击切换";
            tone = current ? panel.accent : panel.green;
            Scenes.SleepState sleep = pc.sleepState(now);
            icon = sleep == Scenes.SleepState.READY && !requested ? R.drawable.sleep : R.drawable.guide;
            operationLabel = requested ? "已请求睡眠" : sleep.label;
        }
        if (pending) {
            long seconds = Math.max(0, (returning.expires - now + 999) / 1000);
            status = seconds + " 秒 · " + (submitted() ? "停止跟随" : "点此取消");
            tone = panel.accent;
        }
        card.computer(current, enabled, detail, status, tone);
        card.power(icon, operationLabel, available && !(requested && pc != null));
    }

    @Override
    public void power(String platform) {
        long now = SystemClock.elapsedRealtime();
        if (!active || !unlocked() || waiting != null || returning != null || scenes.busy(now) != null)
            return;
        String id = scenes.id(platform);
        Computer pc = computers.computer(id);
        if (pc == null)
            return;
        Scenes.Report initial = scenes.get(id, now);
        if (initial == null) {
            if (computers.canWake(id))
                wakeOnly(pc);
            else
                computers.detail(pc);
            return;
        }
        if (computers.requestedSleep(id))
            return;
        if (!initial.canSleep(now)) {
            hint(pc.label() + " · " + initial.sleepState(now).hint);
            return;
        }
        Link connection = computers.get(id);
        computers.confirmSleep(pc, () -> {
            long at = SystemClock.elapsedRealtime();
            Scenes.Report current = scenes.get(id, at);
            if (!active || !unlocked() || waiting != null || returning != null || scenes.busy(at) != null
                || current == null || connection != computers.get(id)
                || !current.mayConfirmSleep(initial, at) || at - now >= 30000) {
                hint("电脑状态已变化或确认已超时，请重新操作");
                return;
            }
            submit(current, null, "sleep");
        });
    }

    void sleepUnconfirmed(Computer pc, boolean failed) {
        hint(pc.label() + (failed ? " 未能进入睡眠，请检查权限或正在进行的操作" : " 仍在线，未确认睡眠"));
    }

    private void hint(String text) {
        note = text;
        noteUntil = SystemClock.elapsedRealtime() + 5500;
        render();
    }

    void refresh() {
        if (waiting != null || returning != null)
            return;
        boolean any = false;
        for (String platform : new String[] {"macos", "windows"}) {
            Link l = computers.get(scenes.id(platform));
            if (l != null && l.request("check", null, 0) > 0)
                any = true;
        }
        hint(any ? "正在读取显示器输入源…" : "当前没有已连接的电脑");
    }

    @Override
    public void scene(String platform) {
        long now = SystemClock.elapsedRealtime();
        Scenes.Report holder = scenes.holder(now);
        if (!active || !unlocked())
            return;
        if (returning != null) {
            if (returning.target.equals(scenes.id(platform))) {
                boolean accepted = submitted();
                stopReturn();
                hint(accepted ? "已停止音箱跟随，电脑继续处理交棒" : "已取消等待");
            }
            return;
        }
        if ("game".equals(platform)) {
            if (waiting == null && scenes.canGame(holder, now))
                submit(holder, null, "game");
            return;
        }
        String target = scenes.id(platform);
        if (target == null) {
            devices();
            return;
        }
        if (waiting != null || scenes.busy(now) != null || !enable(platform, holder, now))
            return;
        if (holder == null || (scenes.get(target, now) == null && computers.canWake(target))) {
            startReturn(platform, target, now);
            return;
        }
        if (holder.id.equals(target)) {
            sync();
            return;
        }
        if (scenes.canSwitch(holder, target, now))
            submit(holder, target, "switch");
    }

    private String targetName() {
        return returning.target.equals(scenes.id("macos")) ? "Mac" : "Windows";
    }

    private boolean submitted() {
        return returning.stage == ReturnPlan.Stage.HANDOFF || returning.stage == ReturnPlan.Stage.VERIFYING;
    }

    private String returnMessage(String name) {
        switch (returning.stage) {
            case CONNECTING:
                return (wakeSent ? "已发唤醒信号，等待 " : "正在唤醒 ") + name + (wakeSent ? " 上线…" : "…");
            case PREPARING:
                return "正在准备 " + name + " 的显示输出…";
            case HANDOFF:
                return "已找到另一台电脑，正在交给 " + name + "…";
            case VERIFYING:
                return "正在确认 " + name + " 的画面…";
            default:
                if (scenes.holder(SystemClock.elapsedRealtime()) != null)
                    return name + " 已在线，正在核对显示器输入…";
                return name + " 已在线，请让 Switch 休眠。未自动切回时，按显示器按键选 "
                    + ("Mac".equals(name) ? "USB-C" : "DP") + "。";
        }
    }

    private void startReturn(String platform, String target, long now) {
        String other = scenes.id("macos".equals(platform) ? "windows" : "macos");
        Scenes.Report pc = scenes.get(target, now);
        if (other == null)
            return;
        begin(new ReturnPlan(target, other, pc == null || pc.wake, now), pc);
    }

    void wakeOnly(Computer device) {
        long now = SystemClock.elapsedRealtime();
        if (!active || !unlocked() || returning != null || waiting != null || scenes.busy(now) != null)
            return;
        Scenes.Report pc = scenes.get(device.id, now);
        if (computers.computer(device.id) == null
            || (pc == null ? !computers.canWake(device.id) : !pc.wake)) {
            hint("请在这台电脑开启唤醒权限，保持手机前台完成连接");
            return;
        }
        begin(ReturnPlan.wakeOnly(device.id, now), pc);
    }

    private void begin(ReturnPlan plan, Scenes.Report pc) {
        String target = plan.target;
        returning = plan;
        wakeSent = false;
        noteUntil = 0;
        if (pc == null) {
            Computer device = computers.computer(target);
            String address = computers.wakeAddress(target);
            computers.reconnect(target);
            wakeWorker = new Thread(() -> wake(device, address), "DeskBaton-wake");
            wakeWorker.start();
        }
        advanceReturn();
        render();
    }

    private void wake(Computer pc, String address) {
        Thread worker = Thread.currentThread();
        boolean success = false;
        try {
            success = LanWake.send(getSystemService(ConnectivityManager.class), pc.address, address,
                () -> !worker.isInterrupted() && unlocked());
        } catch (InterruptedException e) {
            return;
        } catch (java.io.IOException | RuntimeException ignored) {
        }
        boolean sent = success;
        ui.post(() -> {
            if (wakeWorker != worker || !active)
                return;
            wakeWorker = null;
            if (sent) {
                wakeSent = true;
                computers.reconnect(pc.id);
                render();
            } else {
                stopReturn();
                hint("未能发送唤醒信号，请连接与电脑相同的 Wi-Fi 或手动唤醒");
            }
        });
    }

    private void stopWake() {
        if (wakeWorker != null)
            wakeWorker.interrupt();
        wakeWorker = null;
    }

    private void stopReturn() {
        stopWake();
        if (returning != null)
            returning.cancel();
        returning = null;
    }

    private void advanceReturn() {
        ReturnPlan p = returning;
        if (p == null)
            return;
        if (!active || !unlocked()) {
            stopReturn();
            return;
        }
        p.advance(scenes, SystemClock.elapsedRealtime(), (pc, action, target) -> {
            Link l = computers.get(pc.id);
            return l == null ? 0 : l.request(action, target, pc.revision);
        });
        if (p.stage != ReturnPlan.Stage.CONNECTING)
            stopWake();
        if (!p.finished())
            return;
        String name = targetName();
        stopReturn();
        if (p.stage == ReturnPlan.Stage.PREPARED) {
            hint(name + " 已在线，已请求点亮输出。未切屏或发送音源");
        } else if (p.stage == ReturnPlan.Stage.DONE) {
            Remote.Key sound = scenes.key(p.target);
            if (!infrared)
                hint(name + " 画面已确认，请用遥控器选" + sound.label);
            else if (transmit(sound, true, p.target, "", ""))
                hint(name + " 已接管，请听声音确认");
            else
                hint(name + " 已接管，未发红外，可点「同步音箱」");
        } else if (p.stage == ReturnPlan.Stage.TIMEOUT) {
            hint(p.onlyWake() ? "等待超时，请确认 " + name + " 是否已唤醒"
                              : "等待超时，未确认 " + name + "。请检查电脑和显示器输入源");
        } else {
            hint("连接、授权或画面已变化，已停止等待");
        }
    }

    @Override
    public void sync() {
        Scenes.Report holder = scenes.holder(SystemClock.elapsedRealtime());
        if (holder != null && returning == null && waiting == null && infrared)
            submit(holder, null, "check");
    }

    private void submit(Scenes.Report holder, String target, String command) {
        Link link = computers.get(holder.id);
        if (link == null || !active || !unlocked())
            return;
        long now = SystemClock.elapsedRealtime();
        long seq = link.request(command, target, holder.revision);
        if (seq == 0) {
            hint("操作进行中，请稍后再试");
            return;
        }
        operation = command;
        if ("game".equals(command))
            scenes.armGame(holder, seq, now);
        expectedRevision = holder.revision;
        sequence = seq;
        waiting = link;
        until = now + 5200;
        noteUntil = 0;
        render();
    }

    void onDisconnected(String id) {
        if (returning != null) {
            returning.disconnected(id);
            advanceReturn();
        }
        if (waiting != null && waiting.endpoint.id.equals(id)) {
            waiting = null;
            hint("sleep".equals(operation) ? "连接已中断，未确认睡眠" : "连接已中断，请根据实际画面确认结果");
        }
        generation++;
        render();
    }

    void onState(Link link, Scenes.Report r, JSONObject data, long sentAt) {
        long now = SystemClock.elapsedRealtime();
        if (returning != null) {
            returning.reply(r, data.optLong("seq"), data.optString("result"), now);
            advanceReturn();
        }
        if (waiting == link && data.optLong("seq") == sequence) {
            waiting = null;
            String result = data.optString("result");
            if ("sleep".equals(operation)) {
                hint("sleep_queued".equals(result) ? "已请求 " + link.endpoint.label() + " 睡眠"
                                                   : r.sleepState(now).hint);
                return;
            }
            if ("game".equals(operation)) {
                Remote.Key sound = scenes.gameResult(r, sequence, result, now);
                if (!"hdmi1_requested".equals(result))
                    hint("未确认 HDMI 1 写入，未发 LINE 2，请核对画面");
                else if (!infrared)
                    hint("已请求 HDMI 1，请用遥控器选 LINE 2");
                else if (sound == null || now >= until || !transmit(sound, true, "game", "", ""))
                    hint("已请求 HDMI 1，未发红外，可单独点 LINE 2");
                render();
                return;
            } else if ("changed".equals(result)) {
                hint("电脑状态已变化或正在切换，请确认后再试");
            } else if ("check".equals(operation)) {
                if (scenes.holder(now) == r && r.revision == expectedRevision && now < until) {
                    press(scenes.key(r.id));
                } else
                    hint("画面归属已变化，请重新确认");
            }
        }
        if (r.own && !r.busy) {
            String history = "result." + r.id;
            String token = r.run + "-" + r.request;
            if (!token.equals(prefs.getString(history, ""))) {
                prefs.edit().putString(history, token).apply();
                if ("failed".equals(r.phase))
                    hint("未能确认交棒，请检查目标电脑和实际画面");
                else if ("offline_requested".equals(r.phase))
                    hint("已请求切换到 Windows，等待电脑上线");
            }
        }
        JSONObject change = data.optJSONObject("change");
        if (change != null && infrared) {
            String target = change.optString("target", "");
            long request = change.optLong("request");
            String token = r.run + "-" + request;
            if (!target.equals(r.peer) || scenes.key(target) == null)
                return;
            if (change.optBoolean("live") && request == r.request) {
                long age = change.optLong("age_ms", 3000);
                long started = change.optLong("started_ms", age);
                Remote.Key key = scenes.auto(r, target, request, now, sentAt - age, sentAt - started);
                if (key != null) {
                    if (!transmit(key, true, target, token, r.id))
                        markMiss(target, token, r.id);
                }
            } else if (change.optBoolean("missed") && !token.equals(prefs.getString("seen." + r.id, ""))) {
                long age = change.optLong("started_ms", 0);
                if (prefs.getLong("manualTime", 0) < System.currentTimeMillis() - age - 500)
                    markMiss(target, token, r.id);
                else
                    prefs.edit().putString("seen." + r.id, token).apply();
            }
        }
        render();
    }

    private void markMiss(String target, String token, String source) {
        missTarget = target;
        missId = token;
        missSource = source;
    }

    private void clearMiss() {
        if (!missSource.isEmpty())
            prefs.edit().putString("seen." + missSource, missId).apply();
        missTarget = missId = missSource = "";
    }

    @Override
    public void press(Remote.Key key) {
        if (!active || !unlocked())
            return;
        if (!infrared) {
            hint("请用原遥控器选择 " + key.label);
            return;
        }
        if (key == LINE1 || key == LINE2 || key == BLUETOOTH) {
            stopReturn();
            manual++;
            scenes.manual(SystemClock.elapsedRealtime());
            if ("check".equals(operation))
                waiting = null;
            noteUntil = 0;
        }
        if (transmit(key, false, "", "", ""))
            render();
    }

    private boolean transmit(Remote.Key key, boolean automatic, String target, String token, String source) {
        if (!infrared || !active || !unlocked() || (!automatic && !hasWindowFocus()))
            return false;
        long ticket = remote.press(key, SystemClock.elapsedRealtime());
        if (ticket < 0)
            return false;
        long selection = manual, session = generation;
        if (!automatic)
            panel.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        sender.execute(() -> {
            boolean success = false;
            try {
                int[] pulse = remote.pattern(key);
                if (!remote.current(ticket) || !unlocked()
                    || (automatic && (selection != manual || session != generation)))
                    return;
                ir.transmit(Nec.HZ, pulse);
                success = true;
            } catch (RuntimeException ignored) {
            } finally {
                remote.finish();
            }
            boolean sent = success;
            ui.post(() -> {
                if (!remote.current(ticket) || !active)
                    return;
                panel.report((sent ? "已发送 · " : "发送失败 · ") + key.label, !sent);
                if (sent && (key == LINE1 || key == LINE2 || key == BLUETOOTH)) {
                    clearMiss();
                    if (automatic && !source.isEmpty())
                        prefs.edit().putString("seen." + source, token).apply();
                    else
                        prefs.edit().putLong("manualTime", System.currentTimeMillis()).apply();
                    if ("game".equals(target))
                        hint("已请求 HDMI 1，已发 LINE 2。请确认画面和声音。");
                } else if (!sent && automatic) {
                    if ("game".equals(target))
                        hint("已请求 HDMI 1，红外发送失败，可单独点 LINE 2");
                    else if (source.isEmpty())
                        hint("画面已确认，音箱未发送，可点「同步音箱」");
                    else
                        markMiss(target, token, source);
                }
                render();
            });
        });
        return true;
    }
}
