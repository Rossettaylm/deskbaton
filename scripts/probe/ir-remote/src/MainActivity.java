package org.deskbaton.irprobe;

import android.app.Activity;
import android.app.KeyguardManager;
import android.hardware.ConsumerIrManager;
import android.os.Build;
import android.os.Bundle;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity implements Panel.Action {
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private Remote remote;
    private Trial trial;
    private ConsumerIrManager ir;
    private Panel panel;
    private boolean ready;
    private boolean resumed;

    private String prepare() {
        try (InputStream config = getAssets().open("edifier.properties")) {
            remote = new Remote(config);
        } catch (IOException | IllegalArgumentException e) {
            return "音箱按键配置不可用";
        }
        try (InputStream config = getAssets().open("rc12b.properties")) {
            trial = new Trial(remote, config);
        } catch (IOException e) {
            Log.w("DeskBatonIR", "候选按键不可用", e);
        }
        try {
            ir = getSystemService(ConsumerIrManager.class);
            if (ir == null || !ir.hasIrEmitter()) return "手机没有红外发射器";
            ConsumerIrManager.CarrierFrequencyRange[] ranges = ir.getCarrierFrequencies();
            if (ranges == null || ranges.length == 0) return "无法确认红外频率";
            for (ConsumerIrManager.CarrierFrequencyRange r : ranges) {
                if (r.getMinFrequency() <= Nec.HZ && r.getMaxFrequency() >= Nec.HZ) return null;
            }
            return "手机不支持 38 kHz 红外";
        } catch (RuntimeException e) {
            return "红外服务暂不可用";
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String issue = prepare();
        ready = issue == null;
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        panel = new Panel(this, issue, trial, this);
        if (Build.VERSION.SDK_INT >= 30) {
            panel.setOnApplyWindowInsetsListener((v, i) -> {
                android.graphics.Insets safe = i.getInsets(
                    WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return i;
            });
        }
        setContentView(panel);
        Log.i("DeskBatonIR", issue == null ? "红外就绪 38 kHz" : issue);
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        updateSession(hasWindowFocus());
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        updateSession(focused);
    }

    private void updateSession(boolean focused) {
        boolean active = ready && resumed && focused;
        if (remote != null) remote.setForeground(active);
        if (!active && panel != null) panel.cancelTrial();
    }

    @Override protected void onPause() {
        resumed = false;
        updateSession(false);
        super.onPause();
    }

    @Override protected void onDestroy() {
        sender.shutdownNow();
        super.onDestroy();
    }

    private boolean unlocked() {
        return getSystemService(PowerManager.class).isInteractive()
            && !getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    @Override public void send(Remote.Key key, View button) {
        if (!ready || !resumed || !hasWindowFocus() || !unlocked()) return;
        long ticket = remote.press(key, SystemClock.elapsedRealtime());
        if (ticket < 0) return;
        transmit(ticket, remote.pattern(key), key.label, button, false);
    }

    @Override public void confirm(Trial.Choice choice, View button) {
        if (!ready || !resumed || !hasWindowFocus() || !unlocked()) return;
        long ticket = trial.confirm(choice, SystemClock.elapsedRealtime());
        if (ticket < 0) {
            panel.report("未发送 · 请稍后重新选择按键", true, true);
            return;
        }
        String label = choice.key.label + " · " + trial.code(choice.key);
        // 一次性确认按钮在接受点按时已经移除。
        transmit(ticket, trial.pattern(choice.key), label, panel, true);
    }

    private void transmit(long ticket, int[] pulse, String label, View button, boolean candidate) {
        button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        sender.execute(() -> {
            try {
                if (!unlocked() || !remote.current(ticket)) return;
                ir.transmit(Nec.HZ, pulse);
                Log.i("DeskBatonIR", "已发送 " + label);
                runOnUiThread(() -> {
                    if (remote.current(ticket)) panel.report("已发送 · " + label, false, candidate);
                });
            } catch (RuntimeException e) {
                Log.w("DeskBatonIR", "红外发送失败", e);
                runOnUiThread(() -> {
                    if (remote.current(ticket)) panel.report("发送失败 · " + label, true, candidate);
                });
            } finally {
                remote.finish();
            }
        });
    }
}
