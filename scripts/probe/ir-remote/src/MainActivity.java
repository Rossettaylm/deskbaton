package org.deskbaton.irprobe;

import android.app.Activity;
import android.hardware.ConsumerIrManager;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.util.Log;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import java.io.IOException;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private final ExecutorService sender = Executors.newSingleThreadExecutor();
    private Remote remote;
    private ConsumerIrManager ir;
    private Panel panel;

    private String prepare() {
        try (InputStream config = getAssets().open("edifier.properties")) {
            remote = new Remote(config);
        } catch (IOException | IllegalArgumentException e) {
            return "音箱按键配置不可用";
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
        if (Build.VERSION.SDK_INT >= 30) getWindow().setDecorFitsSystemWindows(false);
        panel = new Panel(this, issue, this::send);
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
        if (remote != null) remote.setForeground(true);
    }

    @Override protected void onPause() {
        if (remote != null) remote.setForeground(false);
        super.onPause();
    }

    @Override protected void onDestroy() {
        sender.shutdownNow();
        super.onDestroy();
    }

    private void send(Remote.Key key, View button) {
        if (!hasWindowFocus()) return;
        long ticket = remote.press(key, SystemClock.elapsedRealtime());
        if (ticket < 0) return;
        button.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
        sender.execute(() -> {
            try {
                int[] pulse = remote.pattern(key);
                if (!remote.current(ticket)) return;
                ir.transmit(Nec.HZ, pulse);
                Log.i("DeskBatonIR", "sent " + key.name());
                runOnUiThread(() -> {
                    if (remote.current(ticket)) panel.report("已发送 · " + key.label, false);
                });
            } catch (RuntimeException e) {
                Log.w("DeskBatonIR", "红外发送失败", e);
                runOnUiThread(() -> {
                    if (remote.current(ticket)) panel.report("发送失败 · " + key.label, true);
                });
            } finally {
                remote.finish();
            }
        });
    }
}
