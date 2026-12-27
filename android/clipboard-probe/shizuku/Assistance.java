package org.deskbaton.clipboardprobe;

import android.content.ComponentName;
import android.content.ServiceConnection;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.RemoteException;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

import rikka.shizuku.Shizuku;

final class Assistance implements ServiceConnection {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private Shizuku.UserServiceArgs args;
    private ITrial service;
    private String token;
    private Consumer<String> done;
    private TextView status;
    private final Shizuku.OnRequestPermissionResultListener permission = (request, grant) ->
            status.setText(grant == PackageManager.PERMISSION_GRANTED
                    ? "已授权。开始试验后才会监听。" : "未授权，不会启动辅助服务。");
    private final Shizuku.OnBinderDeadListener dead = () -> disconnected("binder_died");

    void controls(ProbeActivity activity, LinearLayout layout, TextView status) {
        this.status = status;
        Shizuku.addRequestPermissionResultListener(permission);
        Shizuku.addBinderDeadListener(dead);
        TextView warning = new TextView(activity);
        warning.setText("\n可选 · Shizuku 允许以调试用户身份运行，权限超出剪贴板。"
                + "仅在隔离环境授权。每轮结束即停止，测完请在 Shizuku 撤权。");
        layout.addView(warning);
        activity.button(layout, "单独授权 Shizuku", this::authorize);
        activity.button(layout, "对照辅助读取", () -> activity.manual(false, true));
        activity.button(layout, "辅助读取并手动锁屏", () -> activity.manual(true, true));
    }

    private static boolean supported() {
        return Shizuku.pingBinder() && Shizuku.getVersion() >= 13 && Shizuku.getUid() == 2000;
    }

    private static boolean allowed() {
        return supported() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
    }

    private void authorize() {
        try {
            if (!supported()) status.setText("请先以非 root 模式启动 Shizuku 13 或更高版本。");
            else if (allowed()) status.setText("已授权。开始试验后才会监听。");
            else if (Shizuku.shouldShowRequestPermissionRationale()) status.setText("已拒绝，请在 Shizuku 中管理授权。");
            else Shizuku.requestPermission(1);
        } catch (RuntimeException denied) {
            status.setText("辅助服务暂不可用。");
        }
    }

    void connect(ProbeActivity activity, String token, Consumer<String> done) {
        this.token = token;
        this.done = done;
        handler.postDelayed(() -> {
            try {
                if (!supported()) done.accept("not_running_or_unsupported");
                else if (!allowed()) done.accept("not_authorized");
                else {
                    args = new Shizuku.UserServiceArgs(new ComponentName(activity, TrialService.class))
                            .daemon(false).processNameSuffix("clipboard_trial").version(1);
                    Shizuku.bindUserService(args, this);
                }
            } catch (RuntimeException denied) {
                done.accept("bind_failed");
            }
        }, 500);
    }

    @Override public void onServiceConnected(ComponentName name, IBinder binder) {
        if (done == null) return;
        try {
            if (!allowed()) {
                disconnected("authorization_lost");
                return;
            }
            service = ITrial.Stub.asInterface(binder);
            String result = service.watch(token);
            done.accept(result);
        } catch (RemoteException | RuntimeException failure) {
            disconnected("service_unavailable_" + failure.getClass().getSimpleName());
        }
    }

    @Override public void onServiceDisconnected(ComponentName name) {
        disconnected("service_disconnected");
    }

    private void disconnected(String reason) {
        if (done != null) done.accept(reason);
    }

    void begin(Clips.Step step) {
        try {
            if (!allowed() || service == null) throw new SecurityException();
            service.begin(step.ordinal());
        } catch (RemoteException | RuntimeException failure) {
            handler.post(() -> disconnected("service_lost"));
        }
    }

    String report(long start) {
        try {
            if (!allowed() || service == null) throw new SecurityException();
            return service.report(start);
        } catch (RemoteException | RuntimeException failure) {
            handler.post(() -> disconnected("service_lost"));
            return "unavailable";
        }
    }

    void close() {
        done = null;
        handler.removeCallbacksAndMessages(null);
        try {
            if (service != null) service.stop();
        } catch (RemoteException | RuntimeException ignored) {
            // 服务可能先于观察端退出。
        }
        try {
            if (args != null) Shizuku.unbindUserService(args, this, true);
        } catch (RuntimeException ignored) {
            // 非驻留服务另有固定的退出时限。
        }
        args = null;
        service = null;
        token = null;
    }

    void destroy() {
        Shizuku.removeRequestPermissionResultListener(permission);
        Shizuku.removeBinderDeadListener(dead);
    }
}
