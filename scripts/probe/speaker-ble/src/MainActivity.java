package org.deskbaton.speakerble;

import android.app.Activity;
import android.app.KeyguardManager;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCallback;
import android.bluetooth.BluetoothManager;
import android.bluetooth.BluetoothProfile;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanFilter;
import android.bluetooth.le.ScanResult;
import android.bluetooth.le.ScanSettings;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.ParcelUuid;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.WindowInsets;
import android.widget.FrameLayout;

import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.List;

import static android.Manifest.permission.BLUETOOTH_CONNECT;
import static android.Manifest.permission.BLUETOOTH_SCAN;
import static org.deskbaton.speakerble.Check.Phase.*;

public final class MainActivity extends Activity {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Check<BluetoothDevice> check = new Check<>();
    private Panel panel;
    private Check.Phase shown;
    private Profile profile;
    private BluetoothAdapter adapter;
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private BluetoothGatt connection;
    private Runnable timer;
    private boolean resumed;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        try (InputStream in = getAssets().open("r1700bt.properties")) {
            profile = new Profile(in);
            BluetoothManager manager = getSystemService(BluetoothManager.class);
            if (manager != null && getPackageManager().hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE))
                adapter = manager.getAdapter();
        } catch (IOException | RuntimeException unavailable) {
            adapter = null;
        }
        FrameLayout frame = new FrameLayout(this);
        frame.setBackgroundColor(0xff121315);
        if (Build.VERSION.SDK_INT >= 35) {
            frame.setOnApplyWindowInsetsListener((v, insets) -> {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        panel = new Panel(this, this::primary, this::cancel);
        frame.addView(panel);
        setContentView(frame);
    }

    private Check.Phase readiness() {
        if (adapter == null) return UNSUPPORTED;
        if (checkSelfPermission(BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED)
            return check.phase() == DENIED ? DENIED : PERMISSION;
        try {
            return adapter.isEnabled() ? READY : OFF;
        } catch (SecurityException denied) {
            return DENIED;
        }
    }

    private boolean foreground() {
        KeyguardManager keys = getSystemService(KeyguardManager.class);
        return resumed && hasWindowFocus() && getSystemService(PowerManager.class).isInteractive()
                && !keys.isKeyguardLocked() && !keys.isDeviceLocked();
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        Check.Phase state = readiness();
        if (state != READY || check.phase() == DENIED || check.phase() == PERMISSION
                || check.phase() == OFF) check.reset(state);
        render();
    }

    @Override protected void onPause() {
        resumed = false;
        cancel();
        super.onPause();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (!focused) cancel();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != 1) return;
        Check.Phase state = readiness();
        check.reset(state == PERMISSION ? DENIED : state);
        render();
    }

    private void primary() {
        if (!foreground()) return;
        Check.Phase state = readiness();
        if (state != READY || shown == PERMISSION || shown == DENIED || shown == OFF) {
            boolean request = (shown == PERMISSION || shown == DENIED)
                    && (state == PERMISSION || state == DENIED);
            check.reset(state);
            render();
            if (request) requestPermissions(new String[]{BLUETOOTH_SCAN, BLUETOOTH_CONNECT}, 1);
        } else if (shown == FOUND) {
            BluetoothDevice device = check.select(check.id(), now());
            render();
            if (device != null) connect(check.id(), device);
        } else if (!check.active()) {
            int run = check.start(now());
            render();
            if (run >= 0) startScan(run);
        }
    }

    private static long now() { return SystemClock.elapsedRealtime(); }

    private void cancel() {
        if (!check.active()) return;
        check.reset(CANCELLED);
        render();
    }

    private boolean current(int run) {
        if (run != check.id() || !check.active()) return false;
        if (!foreground()) {
            cancel();
            return false;
        }
        Check.Phase state = readiness();
        if (state == READY) return true;
        check.reset(state);
        render();
        return false;
    }

    private void render() {
        if (check.phase() != SCANNING) stopScan();
        if (!check.connecting()) closeConnection();
        if (shown != check.phase()) {
            shown = check.phase();
            panel.show(shown);
        }
        if (timer != null) main.removeCallbacks(timer);
        if (check.active()) {
            int run = check.id();
            timer = () -> {
                if (!current(run)) return;
                check.tick(run, now());
                render();
            };
            main.postDelayed(timer, Math.max(0, check.deadline() - now()));
        }
    }

    private void startScan(int run) {
        try {
            scanner = adapter.getBluetoothLeScanner();
            if (scanner == null) {
                fail(run);
                return;
            }
            ScanFilter filter = new ScanFilter.Builder()
                    .setServiceUuid(new ParcelUuid(profile.advertisement)).build();
            scan = new ScanCallback() {
                @Override public void onScanResult(int type, ScanResult result) {
                    if (scan != this || !filter.matches(result) || !current(run)) return;
                    check.hit(run, result.getDevice(), now());
                    if (check.phase() != SCANNING) render();
                }

                @Override public void onBatchScanResults(List<ScanResult> results) {
                    for (ScanResult r : results) onScanResult(0, r);
                }

                @Override public void onScanFailed(int error) {
                    if (scan == this) fail(run);
                }
            };
            scanner.startScan(Collections.singletonList(filter), new ScanSettings.Builder()
                    .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), scan);
        } catch (RuntimeException failure) {
            fail(run);
        }
    }

    private void stopScan() {
        ScanCallback old = scan;
        scan = null;
        if (old == null) return;
        try {
            scanner.stopScan(old);
        } catch (RuntimeException ignored) {
            // 撤权或蓝牙关闭时，系统可能已经回收本次扫描。
        }
        scanner = null;
    }

    private void fail(int run) {
        if (run != check.id()) return;
        check.failed(run, now());
        render();
    }

    private void connect(int run, BluetoothDevice device) {
        BluetoothGattCallback listener = new BluetoothGattCallback() {
            @Override public void onConnectionStateChange(BluetoothGatt gatt, int status, int state) {
                main.post(() -> {
                    if (connection != gatt || !current(run)) return;
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        fail(run);
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        check.lost(run, now());
                        render();
                    } else if (state == BluetoothProfile.STATE_CONNECTED && check.phase() == CONNECTING) {
                        check.connected(run, now());
                        render();
                        if (check.phase() != DISCOVERING) return;
                        try {
                            if (!gatt.discoverServices()) fail(run);
                        } catch (RuntimeException failure) {
                            fail(run);
                        }
                    }
                });
            }

            @Override public void onServicesDiscovered(BluetoothGatt gatt, int status) {
                main.post(() -> {
                    if (connection != gatt || !current(run) || check.phase() != DISCOVERING) return;
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        fail(run);
                        return;
                    }
                    check.services(run, gatt.getService(profile.service) != null, now());
                    render();
                });
            }
        };
        try {
            connection = device.connectGatt(this, false, listener, BluetoothDevice.TRANSPORT_LE);
            if (connection == null) fail(run);
        } catch (RuntimeException failure) {
            fail(run);
        }
    }

    private void closeConnection() {
        BluetoothGatt old = connection;
        connection = null;
        if (old == null) return;
        try {
            old.disconnect();
        } catch (RuntimeException ignored) {
            // 即使断开请求被系统拒绝也要关闭本地句柄。
        }
        try {
            old.close();
        } catch (RuntimeException ignored) {
            // 撤权后不重试连接。
        }
    }
}
