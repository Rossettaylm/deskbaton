package org.deskbaton.clipboardprobe;

import android.app.KeyguardManager;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.PersistableBundle;
import android.os.Parcel;
import android.os.PowerManager;
import android.os.ResultReceiver;
import android.os.SystemClock;

import java.util.function.BiFunction;

import static org.deskbaton.clipboardprobe.Policy.*;

final class Clips {
    // 对端 APK 没有匿名回调子类，跨进程只发送系统 ResultReceiver。
    static ResultReceiver endpoint(ResultReceiver receiver) {
        Parcel parcel = Parcel.obtain();
        try {
            receiver.writeToParcel(parcel, 0);
            parcel.setDataPosition(0);
            return ResultReceiver.CREATOR.createFromParcel(parcel);
        } finally {
            parcel.recycle();
        }
    }

    enum Step {
        CONTROL, SENSITIVE, MARKED, LOCAL, REPLAY, REMOTE, PRIVATE, WRITE, CONFLICT, LOCK;

        boolean sensitive() { return this == SENSITIVE || this == PRIVATE; }
        boolean remote() { return this == MARKED || this == REMOTE; }

        String text() {
            if (this == WRITE) return "离线试验 · 到达";
            if (this == CONFLICT) return "离线试验 · 新复制";
            return "离线试验 · 样本";
        }
    }

    final String token;
    final ClipboardManager manager;
    private final KeyguardManager keyguard;
    private final PowerManager power;
    private final BiFunction<Step, Header, Writer> checkWriter;
    Writer writer = Writer.SKIPPED;
    private String problem = "";

    Clips(Context context, String token) {
        this(context, token, context.getSystemService(ClipboardManager.class), null);
    }

    Clips(Context context, String token, ClipboardManager manager, BiFunction<Step, Header, Writer> checkWriter) {
        this.token = token;
        this.manager = manager;
        this.checkWriter = checkWriter;
        keyguard = context.getSystemService(KeyguardManager.class);
        power = context.getSystemService(PowerManager.class);
    }

    boolean unlocked() {
        return power.isInteractive() && !keyguard.isKeyguardLocked() && !keyguard.isDeviceLocked();
    }

    String screen() {
        return "interactive=" + power.isInteractive() + " keyguard=" + keyguard.isKeyguardLocked()
                + " device_locked=" + keyguard.isDeviceLocked() + " secure=" + keyguard.isDeviceSecure();
    }

    long write(Step step) {
        if (!unlocked()) throw new IllegalStateException();
        ClipData data = ClipData.newPlainText(token, step.text());
        if (step.sensitive() || step.remote()) {
            PersistableBundle flags = new PersistableBundle();
            flags.putBoolean(step.sensitive() ? ClipDescription.EXTRA_IS_SENSITIVE
                    : ClipDescription.EXTRA_IS_REMOTE_DEVICE, true);
            data.getDescription().setExtras(flags);
        }
        long started = SystemClock.elapsedRealtime();
        manager.setPrimaryClip(data);
        return started;
    }

    private static Header header(ClipDescription description) {
        if (description == null) return null;
        PersistableBundle flags = description.getExtras();
        return new Header(description.getLabel(), description.getTimestamp(),
                description.getMimeTypeCount() == 1
                        && ClipDescription.MIMETYPE_TEXT_PLAIN.equals(description.getMimeType(0)),
                flags != null && flags.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE),
                flags != null && flags.getBoolean(ClipDescription.EXTRA_IS_REMOTE_DEVICE));
    }

    Header header() {
        return header(manager.getPrimaryClipDescription());
    }

    Result read(Step step) {
        String stage = "screen";
        problem = "";
        writer = Writer.SKIPPED;
        try {
            if (!unlocked()) return Result.PAUSED;
            stage = "description";
            Header before = header();
            stage = "body";
            return inspect(token, before, () -> {
                if (step.sensitive() || step.remote()) return Result.MISMATCH;
                if (checkWriter != null) {
                    if (!unlocked()) return Result.PAUSED;
                    writer = checkWriter.apply(step, before);
                    if (writer == Writer.CHANGED) return Result.CHANGED;
                    if (writer == Writer.OTHER) return Result.WRONG_WRITER;
                }
                if (!unlocked()) return Result.PAUSED;
                ClipData data = manager.getPrimaryClip();
                if (data == null) return Result.NO_BODY;
                if (!sameSample(token, before, header(data.getDescription()))) return Result.CHANGED;
                if (data.getItemCount() != 1) return Result.NOT_PLAIN_TEXT;
                ClipData.Item item = data.getItemAt(0);
                if (item.getUri() != null || item.getIntent() != null || item.getHtmlText() != null
                        || item.getText() == null) return Result.NOT_PLAIN_TEXT;
                if (!step.text().contentEquals(item.getText())) return Result.MISMATCH;
                return unlocked() ? Result.MATCH_UNKNOWN : Result.PAUSED;
            });
        } catch (RuntimeException denied) {
            problem = " failed_at=" + stage + " exception=" + denied.getClass().getSimpleName();
            return Result.DENIED;
        }
    }

    String report(Step step) {
        return read(step) + problem + (checkWriter == null ? "" : " writer=" + writer);
    }

    String description() {
        try {
            return describe(token, header()).name();
        } catch (RuntimeException denied) {
            return "DENIED failed_at=description exception=" + denied.getClass().getSimpleName();
        }
    }

    Header baseline() {
        try {
            return unlocked() ? header() : null;
        } catch (RuntimeException denied) {
            return null;
        }
    }
}
