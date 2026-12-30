package org.deskbaton.speakerble

import android.Manifest.permission.BLUETOOTH_CONNECT
import android.Manifest.permission.BLUETOOTH_SCAN
import android.app.Activity
import android.app.KeyguardManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.PowerManager
import android.os.SystemClock.elapsedRealtime as now
import android.view.WindowInsets
import android.widget.FrameLayout
import java.io.IOException
import org.deskbaton.speakerble.Check.Phase.*

class MainActivity : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private val check = Check<BluetoothDevice>()
    private lateinit var panel: Panel
    private var shown: Check.Phase? = null
    private lateinit var profile: Profile
    private var adapter: BluetoothAdapter? = null
    private var scanner: BluetoothLeScanner? = null
    private var scan: ScanCallback? = null
    private var connection: BluetoothGatt? = null
    private var timer: Runnable? = null
    private var resumed = false

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        try {
            profile = assets.open("r1700bt.properties").use { Profile(it) }
            if (packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)) {
                adapter = getSystemService(BluetoothManager::class.java)?.adapter
            }
        } catch (_: IOException) {
            adapter = null
        } catch (_: RuntimeException) {
            adapter = null
        }
        val frame = FrameLayout(this)
        frame.setBackgroundColor(0xff121315.toInt())
        if (Build.VERSION.SDK_INT >= 35) {
            frame.setOnApplyWindowInsetsListener { v, insets ->
                val safe = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(safe.left, safe.top, safe.right, safe.bottom)
                insets
            }
        }
        panel = Panel(this, ::primary, ::cancel)
        frame.addView(panel)
        setContentView(frame)
    }

    private fun readiness(): Check.Phase {
        val adapter = adapter ?: return UNSUPPORTED
        if (checkSelfPermission(BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            return if (check.phase == DENIED) DENIED else PERMISSION
        }
        return try {
            if (adapter.isEnabled) READY else OFF
        } catch (_: SecurityException) {
            DENIED
        }
    }

    private fun foreground(): Boolean {
        val keys = getSystemService(KeyguardManager::class.java) ?: return false
        return resumed && hasWindowFocus() && getSystemService(PowerManager::class.java)?.isInteractive == true &&
            !keys.isKeyguardLocked && !keys.isDeviceLocked
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        val state = readiness()
        if (state != READY || check.phase == DENIED || check.phase == PERMISSION || check.phase == OFF) {
            check.reset(state)
        }
        render()
    }

    override fun onPause() {
        resumed = false
        cancel()
        super.onPause()
    }

    override fun onWindowFocusChanged(focused: Boolean) {
        super.onWindowFocusChanged(focused)
        if (!focused) cancel()
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != 1) return
        val state = readiness()
        check.reset(if (state == PERMISSION) DENIED else state)
        render()
    }

    private fun primary() {
        if (!foreground()) return
        val state = readiness()
        if (state != READY || shown == PERMISSION || shown == DENIED || shown == OFF) {
            val request = (shown == PERMISSION || shown == DENIED) && (state == PERMISSION || state == DENIED)
            check.reset(state)
            render()
            if (request) requestPermissions(arrayOf(BLUETOOTH_SCAN, BLUETOOTH_CONNECT), 1)
        } else if (shown == FOUND) {
            val device = check.select(check.id, now())
            render()
            if (device != null) connect(check.id, device)
        } else if (!check.active()) {
            val run = check.start(now())
            render()
            if (run >= 0) startScan(run)
        }
    }

    private fun cancel() {
        if (!check.active()) return
        check.reset(CANCELLED)
        render()
    }

    private fun current(run: Int): Boolean {
        if (run != check.id || !check.active()) return false
        if (!foreground()) {
            cancel()
            return false
        }
        val state = readiness()
        if (state == READY) return true
        check.reset(state)
        render()
        return false
    }

    private fun render() {
        if (check.phase != SCANNING) stopScan()
        if (!check.connecting()) closeConnection()
        if (shown != check.phase) {
            shown = check.phase
            panel.show(check.phase)
        }
        timer?.let { main.removeCallbacks(it) }
        timer = null
        if (check.active()) {
            val run = check.id
            val tick = Runnable {
                if (!current(run)) return@Runnable
                check.tick(run, now())
                render()
            }
            timer = tick
            main.postDelayed(tick, maxOf(0L, check.deadline - now()))
        }
    }

    private fun startScan(run: Int) {
        try {
            val scanner = adapter?.bluetoothLeScanner ?: return fail(run)
            this.scanner = scanner
            val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(profile.advertisement)).build()
            val callback = object : ScanCallback() {
                override fun onScanResult(type: Int, result: ScanResult) {
                    if (scan !== this || !filter.matches(result) || !current(run)) return
                    check.hit(run, result.device, now())
                    if (check.phase != SCANNING) render()
                }

                override fun onBatchScanResults(results: List<ScanResult>) {
                    for (result in results) onScanResult(0, result)
                }

                override fun onScanFailed(error: Int) {
                    if (scan === this) fail(run)
                }
            }
            scan = callback
            val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
            scanner.startScan(listOf(filter), settings, callback)
        } catch (_: RuntimeException) {
            fail(run)
        }
    }

    private fun stopScan() {
        val old = scan ?: return
        scan = null
        try {
            scanner?.stopScan(old)
        } catch (_: RuntimeException) {
            // 撤权或蓝牙关闭时，系统可能已经回收本次扫描。
        }
        scanner = null
    }

    private fun fail(run: Int) {
        if (run != check.id) return
        check.failed(run, now())
        render()
    }

    private fun connect(run: Int, device: BluetoothDevice) {
        val listener = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, state: Int) {
                main.post {
                    if (connection !== gatt || !current(run)) return@post
                    if (status != BluetoothGatt.GATT_SUCCESS) {
                        fail(run)
                    } else if (state == BluetoothProfile.STATE_DISCONNECTED) {
                        check.lost(run, now())
                        render()
                    } else if (state == BluetoothProfile.STATE_CONNECTED && check.phase == CONNECTING) {
                        check.connected(run, now())
                        render()
                        if (check.phase != DISCOVERING) return@post
                        try {
                            if (!gatt.discoverServices()) fail(run)
                        } catch (_: RuntimeException) {
                            fail(run)
                        }
                    }
                }
            }

            override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
                main.post {
                    if (connection !== gatt || !current(run) || check.phase != DISCOVERING) return@post
                    if (status != BluetoothGatt.GATT_SUCCESS) return@post fail(run)
                    check.services(run, gatt.getService(profile.service) != null, now())
                    render()
                }
            }
        }
        try {
            connection = device.connectGatt(this, false, listener, BluetoothDevice.TRANSPORT_LE)
            if (connection == null) fail(run)
        } catch (_: RuntimeException) {
            fail(run)
        }
    }

    private fun closeConnection() {
        val old = connection ?: return
        connection = null
        try {
            old.disconnect()
        } catch (_: RuntimeException) {
            // 即使断开请求被系统拒绝也要关闭本地句柄。
        }
        try {
            old.close()
        } catch (_: RuntimeException) {
            // 撤权后不重试连接。
        }
    }
}
