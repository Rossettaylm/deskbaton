package org.deskbaton.clipboardprobe;

import android.app.Activity;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ResultReceiver;
import android.widget.TextView;

import static org.deskbaton.clipboardprobe.Clips.Step;
import static org.deskbaton.clipboardprobe.Policy.Result;

public final class SampleActivity extends Activity {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Clips clips;
    private ResultReceiver observer;
    private boolean ready;
    private int losses;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String token = getIntent().getStringExtra("run");
        observer = getIntent().getParcelableExtra("observer", ResultReceiver.class);
        if (state != null || observer == null || token == null || token.length() != 36) {
            finish();
            return;
        }
        clips = new Clips(this, token);
        TextView text = new TextView(this);
        text.setGravity(android.view.Gravity.CENTER);
        text.setTextSize(18);
        text.setText("正在复制离线样本\n请勿操作其他应用");
        setContentView(text);
        handler.postDelayed(this::finish, 15000);
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (ready && !focused) losses++;
        if (ready || !focused || clips == null) return;
        ready = true;
        Bundle data = new Bundle();
        data.putParcelable("samples", Clips.endpoint(new ResultReceiver(handler) {
            @Override protected void onReceiveResult(int command, Bundle params) {
                if (command < 0) {
                    finish();
                } else if (!isFinishing() && !isDestroyed()) {
                    sample(Step.values()[command], params != null && params.getBoolean("verify"));
                }
            }
        }));
        observer.send(-1, data);
    }

    private void sample(Step step, boolean verifyOnly) {
        if (!hasWindowFocus() || !clips.unlocked()) {
            observer.send(-2, null);
            return;
        }
        try {
            Bundle data = new Bundle();
            Step sample = step == Step.WRITE && !verifyOnly ? Step.LOCAL : step;
            if (!verifyOnly) data.putLong("time", clips.write(sample));
            Result result = clips.read(sample);
            data.putString("verify", result.name());
            data.putInt("losses", losses);
            data.putBoolean("focus", hasWindowFocus());
            observer.send(step.ordinal(), data);
        } catch (RuntimeException denied) {
            observer.send(-2, null);
        }
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
