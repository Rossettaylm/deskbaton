package org.deskbaton.clipboardprobe;

import android.content.ClipboardManager;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.pm.PackageManager;
import android.os.Binder;
import android.os.Handler;
import android.os.Looper;
import android.os.Process;

import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class TrialService extends ITrial.Stub {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Context host;
    private final int owner;
    private Watcher watcher;
    private Clips clips;
    private boolean canCheckSource;

    public TrialService(Context host) {
        this.host = host;
        owner = host.getApplicationInfo().uid;
        main.postDelayed(this::destroy, 20000);
    }

    private <T> T onMain(Callable<T> action) {
        if (Binder.getCallingUid() != owner || Process.myUid() != 2000) throw new SecurityException();
        FutureTask<T> future = new FutureTask<>(action);
        main.post(future);
        try {
            return future.get(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException();
        } catch (ExecutionException | TimeoutException failed) {
            future.cancel(false);
            throw new IllegalStateException();
        }
    }

    @Override public String watch(String token) {
        return onMain(() -> attach(token));
    }

    private String attach(String token) {
        if (watcher != null || !UUID.fromString(token).toString().equals(token)) return "bad_run";
        String stage = "context";
        String status = "";
        try {
            PackageManager packages = host.getPackageManager();
            String[] names = packages.getPackagesForUid(Process.myUid());
            if (names == null || names.length != 1) return "ambiguous_uid";
            Context shell = host.createPackageContext(names[0], 0);
            if (shell.getApplicationInfo().uid != Process.myUid() || Binder.getCallingUid() != Process.myUid()
                    || !names[0].equals(shell.getPackageName())) return "wrong_uid";
            boolean sameOp = names[0].equals(shell.getOpPackageName());
            boolean background = shell.checkSelfPermission("android.permission.READ_CLIPBOARD_IN_BACKGROUND")
                    == PackageManager.PERMISSION_GRANTED;
            canCheckSource = shell.checkSelfPermission("android.permission.SET_CLIP_SOURCE")
                    == PackageManager.PERMISSION_GRANTED;
            status = " caller_self=" + (Binder.getCallingUid() == Process.myUid())
                    + " package_matches=" + names[0].equals(shell.getPackageName())
                    + " op_matches=" + sameOp + " background_permission=" + background
                    + " source_permission=" + canCheckSource;
            if (!background) return "no_background_permission" + status;
            stage = "clipboard";
            if (sameOp) {
                clips = new Clips(shell, token, shell.getSystemService(ClipboardManager.class), this::writer);
            } else {
                // createPackageContext 会继承宿主的操作包，实际调用方是当前调试用户。
                Context self = new ContextWrapper(shell) {
                    @Override public String getOpPackageName() { return getPackageName(); }
                };
                ClipboardManager manager = ClipboardManager.class.getConstructor(Context.class, Handler.class)
                        .newInstance(self, main);
                clips = new Clips(self, token, manager, this::writer);
                status += " own_context=true";
            }
            stage = "listener";
            watcher = new Watcher(clips, () -> false);
            return "connected" + status;
        } catch (PackageManager.NameNotFoundException missing) {
            return "no_context";
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return stage + "_unavailable_" + failure.getClass().getSimpleName() + status;
        }
    }

    @Override public void begin(int step) {
        onMain(() -> {
            watcher.begin(Clips.Step.values()[step]);
            return null;
        });
    }

    @Override public String report(long started) {
        return onMain(() -> watcher == null ? "inactive" : watcher.report(started, false));
    }

    private Policy.Writer writer(Clips.Step step, Policy.Header before) {
        if (!canCheckSource) return Policy.Writer.UNAVAILABLE;
        if (step == Clips.Step.WRITE || step.sensitive() || step.remote()) return Policy.Writer.SKIPPED;
        String expected = step == Clips.Step.CONTROL ? "org.deskbaton.clipboardprobe"
                : "org.deskbaton.clipboardsamples";
        try {
            return Policy.writer(clips.token, before, expected, () -> {
                try {
                    return (String) ClipboardManager.class.getMethod("getPrimaryClipSource")
                            .invoke(clips.manager);
                } catch (ReflectiveOperationException unsupported) {
                    throw new IllegalStateException(unsupported);
                }
            }, clips::baseline);
        } catch (RuntimeException failure) {
            canCheckSource = false;
            return Policy.Writer.UNAVAILABLE;
        }
    }

    @Override public void stop() {
        onMain(() -> {
            close();
            return null;
        });
    }

    private void close() {
        if (watcher != null) watcher.close();
        watcher = null;
    }

    @Override public void destroy() {
        main.post(() -> {
            try {
                close();
            } finally {
                System.exit(0);
            }
        });
    }
}
