package org.deskbaton.irprobe;

import static org.deskbaton.irprobe.Remote.Key.*;

import android.app.Activity;
import android.app.KeyguardManager;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.hardware.ConsumerIrManager;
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
                hint("未收到电脑确认，请核对画面后再操作");
            }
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

    boolean dark() {
        return (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK)
            == Configuration.UI_MODE_NIGHT_YES;
    }

    @Override
    protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        prefs = getSharedPreferences("desktop", MODE_PRIVATE);
        String error = prepare();
        infrared = error == null;
        computers = new Connections(this, scenes, infrared);
        panel = new Panel(this, error, this);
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
            getWindow().getInsetsController().setSystemBarsAppearance(dark() ? 0 : light, light);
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
        note = "";
        ui.removeCallbacksAndMessages(null);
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
        computers.devices();
    }

    private String info(String platform, Scenes.Report holder, long now) {
        String id = scenes.id(platform);
        if (id == null)
            return "点按配对";
        if (scenes.get(id, now) == null && !scenes.canSwitch(holder, id, now))
            return "未连接";
        String path = "macos".equals(platform) ? "USB-C · 蓝牙" : "DP · LINE 1";
        if (scenes.get(id, now) == null)
            return "macos".equals(platform) ? "离线 · 尝试唤醒" : "离线 · 直切 DP";
        return path;
    }

    private boolean enable(String platform, Scenes.Report holder, long now) {
        String id = scenes.id(platform);
        if (waiting != null || scenes.busy(now) != null)
            return false;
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
        boolean sync = holder != null && infrared && waiting == null && busy == null;
        boolean canGame = waiting == null && scenes.canGame(holder, now);
        boolean requested = scenes.hdmiRequested(now) && waiting == null;
        String gameInfo = canGame             ? (infrared ? "HDMI 1 · LINE 2" : "仅 HDMI 1")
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
        String footer = ready      ? "保持应用在前台，电脑交棒时自动切换音源"
            : computers.empty()    ? "点按电脑场景完成配对，红外遥控可独立使用"
            : computers.size() < 2 ? "请在「设备与联动」中添加另一台电脑"
            : holder == null       ? "无法确认当前电脑，仍可独立控制音箱"
                                   : "前台跟随未就绪，可在设备管理中检查授权";
        if (!infrared)
            footer = computers.size() < 2 ? "点按未配对的电脑场景，连接电脑以切换画面和键鼠"
                : holder == null          ? "暂时无法确认当前电脑，请在「设备与联动」中刷新画面归属"
                                          : "可切换画面和键鼠，音箱请用原遥控器选源";
        if (missed)
            footer = "对准主音箱，同步时只切换音源";
        if (requested) {
            route = "已请求 HDMI 1";
            footer = "返回时在显示器选择 USB-C 或 DP，再到「设备与联动」刷新画面归属";
        }
        String pending = "game".equals(operation) ? "正在请求 HDMI 1…"
            : "check".equals(operation)           ? "正在复核当前画面…"
                                                    : "正在请求交棒…";
        String message = busy != null ? progress(busy)
            : waiting != null         ? pending
            : now < noteUntil         ? note
            : missed                  ? "当前为 " + (mac ? "Mac" : "Windows") + "，音源指令尚未发送。"
                                      : "";
        panel.render(platform, info("macos", holder, now), info("windows", holder, now),
            enable("macos", holder, now), enable("windows", holder, now), canGame, gameInfo, badge, route,
            sync, message, footer);
    }

    private void hint(String text) {
        note = text;
        noteUntil = SystemClock.elapsedRealtime() + 5500;
        render();
    }

    void refresh() {
        if (waiting != null)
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
        if (holder == null || waiting != null)
            return;
        if (holder.id.equals(target)) {
            sync();
            return;
        }
        if (scenes.canSwitch(holder, target, now))
            submit(holder, target, "switch");
    }

    @Override
    public void sync() {
        Scenes.Report holder = scenes.holder(SystemClock.elapsedRealtime());
        if (holder != null && waiting == null && infrared)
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
        if (waiting != null && waiting.endpoint.id.equals(id)) {
            waiting = null;
            hint("连接已中断，请根据实际画面确认结果");
        }
        generation++;
        render();
    }

    void onState(Link link, Scenes.Report r, JSONObject data, long sentAt) {
        long now = SystemClock.elapsedRealtime();
        if (waiting == link && data.optLong("seq") == sequence) {
            waiting = null;
            String result = data.optString("result");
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
                    if (automatic && !"game".equals(target))
                        prefs.edit().putString("seen." + source, token).apply();
                    else
                        prefs.edit().putLong("manualTime", System.currentTimeMillis()).apply();
                    if ("game".equals(target))
                        hint("已请求 HDMI 1，已发 LINE 2。请确认画面和声音。");
                    else if (!automatic)
                        hint("仅发送音源，请听声音确认");
                } else if (!sent && automatic) {
                    if ("game".equals(target))
                        hint("已请求 HDMI 1，红外发送失败，可单独点 LINE 2");
                    else
                        markMiss(target, token, source);
                }
                render();
            });
        });
        return true;
    }
}
