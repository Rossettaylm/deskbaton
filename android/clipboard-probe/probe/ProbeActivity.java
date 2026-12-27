package org.deskbaton.clipboardprobe;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.UUID;
import java.util.function.Consumer;

import static org.deskbaton.clipboardprobe.Clips.Step;
import static org.deskbaton.clipboardprobe.Policy.Result;

public final class ProbeActivity extends Activity {
    private static final String SAMPLES = "org.deskbaton.clipboardsamples";
    private static final long WINDOW_MS = 450;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Assistance assistance = new Assistance();
    private TextView status;
    private Clips clips;
    private Watcher watcher;
    private ResultReceiver samples;
    private Step step;
    private boolean running, lock, assisted;
    private Consumer<String> report;
    private Consumer<Boolean> completion;
    private String write;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(48, 132, 48, 100);
        scroll.addView(layout);
        TextView note = new TextView(this);
        note.setTextSize(18);
        note.setText("剪贴板离线试验\n\n仅限隔离环境。试验将覆盖系统剪贴板，不会恢复原内容。"
                + "请先关闭模拟器与电脑的剪贴板共享。\n");
        layout.addView(note);
        button(layout, "开始普通权限试验", () -> manual(false, false));
        button(layout, "复制后手动锁屏", () -> manual(true, false));
        status = new TextView(this);
        status.setTextIsSelectable(false);
        assistance.controls(this, layout, status);
        layout.addView(status);
        setContentView(scroll);
    }

    void button(LinearLayout layout, String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> { if (!running) action.run(); });
        layout.addView(button);
    }

    void manual(boolean lock, boolean assisted) {
        status.setText("");
        start(lock, assisted, line -> status.append(line + "\n"), ok ->
                status.append(ok ? "试验结束\n" : "试验未完成\n"));
    }

    void start(boolean lock, boolean assisted, Consumer<String> report, Consumer<Boolean> completion) {
        if (running) return;
        this.lock = lock;
        this.assisted = assisted;
        this.report = report;
        this.completion = completion;
        running = true;
        handler.postDelayed(() -> fail("timeout"), 18000);
        clips = new Clips(this, UUID.randomUUID().toString());
        if (getPackageManager().checkSignatures(getPackageName(), SAMPLES)
                != PackageManager.SIGNATURE_MATCH) {
            fail("samples_missing_or_wrong_signature");
            return;
        }
        if (assisted) {
            assistance.connect(this, clips.token, result -> {
                if (!running) return;
                report.accept("shizuku=" + result);
                if (result.startsWith("connected")) awaitFocus();
                else fail("assistance_unavailable");
            });
        } else {
            awaitFocus();
        }
    }

    private void awaitFocus() {
        if (!hasWindowFocus()) {
            handler.postDelayed(this::awaitFocus, 50);
            return;
        }
        if (!clips.unlocked()) {
            fail("locked_at_start");
            return;
        }
        report.accept("api=" + android.os.Build.VERSION.SDK_INT + " writer=not_public_api "
                + "window_ms=" + WINDOW_MS + " " + clips.screen());
        try {
            watcher = new Watcher(clips, this::hasWindowFocus);
            focused(Step.CONTROL);
        } catch (RuntimeException failure) {
            fail("observer_unavailable");
        }
    }

    private void begin(Step next) {
        step = next;
        watcher.begin(next);
        if (assisted) assistance.begin(next);
    }

    private void focused(Step current) {
        if (!hasWindowFocus() || !clips.unlocked()) {
            fail("control_focus_lost");
            return;
        }
        begin(current);
        long started = clips.write(current);
        handler.postDelayed(() -> {
            if (!hasWindowFocus() || !clips.unlocked()) {
                fail("control_focus_lost");
                return;
            }
            readings(started);
            if (!lock && current == Step.CONTROL) focused(Step.SENSITIVE);
            else if (!lock && current == Step.SENSITIVE) focused(Step.MARKED);
            else launchSamples();
        }, WINDOW_MS);
    }

    private void readings(long started) {
        report.accept("case=" + step + " focus=" + hasWindowFocus() + " "
                + watcher.report(started, hasWindowFocus()));
        if (assisted) report.accept("case=" + step + " shizuku " + assistance.report(started));
    }

    private void launchSamples() {
        ResultReceiver receiver = new ResultReceiver(handler) {
            @Override protected void onReceiveResult(int command, Bundle data) {
                if (!running) return;
                if (command == -1) {
                    samples = data.getParcelable("samples", ResultReceiver.class);
                    request(lock ? Step.LOCK : Step.LOCAL);
                } else if (command != step.ordinal() || data == null) {
                    fail("samples_unavailable");
                } else {
                    received(data);
                }
            }
        };
        Intent intent = new Intent().setClassName(SAMPLES, getPackageName() + ".SampleActivity")
                .putExtra("run", clips.token).putExtra("observer", Clips.endpoint(receiver));
        try {
            report.accept("phase=launch_samples");
            startActivity(intent);
        } catch (RuntimeException denied) {
            fail("samples_launch_denied");
        }
    }

    private void request(Step next) {
        if (hasWindowFocus() || !clips.unlocked()) {
            fail("invalid_background_state");
            return;
        }
        begin(next);
        samples.send(next.ordinal(), null);
    }

    private void received(Bundle data) {
        long started = data.getLong("time");
        if (step == Step.LOCK) report.accept("phase=sample_written");
        String verify = data.getString("verify");
        report.accept("sample=" + step + " focus=" + data.getBoolean("focus")
                + " losses=" + data.getInt("losses") + " verify=" + verify);
        if (step == Step.LOCK) {
            handler.postDelayed(() -> {
                readings(started);
                report.accept("after_ms=" + (SystemClock.elapsedRealtime() - started) + " " + clips.screen());
                finishRun(true);
            }, 2200);
            return;
        }
        if (hasWindowFocus() || !data.getBoolean("focus") || !clips.unlocked()) {
            fail("focus_or_screen_changed");
            return;
        }
        if (step == Step.WRITE || step == Step.CONFLICT) {
            if (started != 0) {
                if (!Result.MATCH_UNKNOWN.name().equals(verify)) {
                    fail("seed_not_verified");
                    return;
                }
                if (step == Step.CONFLICT) {
                    // 样本端已确认新复制，即使时间戳碰撞也不覆盖。
                    readings(started);
                    write = "cancel_conflict";
                } else {
                    write = tryWrite();
                }
                handler.postDelayed(() -> {
                    Bundle args = new Bundle();
                    args.putBoolean("verify", true);
                    samples.send(step.ordinal(), args);
                }, WINDOW_MS);
            } else {
                report.accept("case=" + step + " focus=false action=" + write + " verify=" + verify);
                if (step == Step.WRITE) request(Step.CONFLICT);
                else finishRun(true);
            }
            return;
        }
        handler.postDelayed(() -> {
            if (hasWindowFocus() || !clips.unlocked()) {
                fail("focus_or_screen_changed");
                return;
            }
            readings(started);
            request(Step.values()[step.ordinal() + 1]);
        }, WINDOW_MS);
    }

    private String tryWrite() {
        try {
            clips.write(Step.WRITE);
            return "write_called";
        } catch (RuntimeException denied) {
            return "denied";
        }
    }

    private void fail(String reason) {
        report.accept("error=" + reason);
        finishRun(false);
    }

    private void finishRun(boolean ok) {
        if (!running) return;
        running = false;
        handler.removeCallbacksAndMessages(null);
        if (watcher != null) watcher.close();
        if (assisted) assistance.close();
        if (samples != null) samples.send(-1, null);
        watcher = null;
        samples = null;
        clips = null;
        completion.accept(ok);
    }

    @Override protected void onDestroy() {
        if (running) report.accept("error=destroyed finishing=" + isFinishing()
                + " configuration=" + isChangingConfigurations());
        finishRun(false);
        assistance.destroy();
        super.onDestroy();
    }
}
