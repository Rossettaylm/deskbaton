package org.deskbaton.clipboardprobe;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.os.Bundle;

public final class ProbeRunner extends Instrumentation {
    private boolean lock, assisted;

    @Override public void onCreate(Bundle arguments) {
        super.onCreate(arguments);
        lock = arguments != null && "lock".equals(arguments.getString("scenario"));
        assisted = arguments != null && "shizuku".equals(arguments.getString("mode"));
        start();
    }

    @Override public void onStart() {
        Intent intent = new Intent(getTargetContext(), ProbeActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        ProbeActivity activity = (ProbeActivity) startActivitySync(intent);
        runOnMainSync(() -> activity.start(lock, assisted, line -> {
            Bundle event = new Bundle();
            int split = line.indexOf('=');
            event.putString(line.substring(0, split), line.substring(split + 1));
            sendStatus(1, event);
        }, ok -> {
            Bundle result = new Bundle();
            result.putString("trial", ok ? "complete" : "incomplete");
            activity.finish();
            finish(ok ? Activity.RESULT_OK : Activity.RESULT_CANCELED, result);
        }));
    }
}
