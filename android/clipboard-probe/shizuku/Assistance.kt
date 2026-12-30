package org.deskbaton.clipboardprobe

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.LinearLayout
import android.widget.TextView
import rikka.shizuku.Shizuku

class Assistance : ServiceConnection {
    private val handler = Handler(Looper.getMainLooper())
    private var args: Shizuku.UserServiceArgs? = null
    private var service: ITrial? = null
    private var token: String? = null
    private var done: ((String) -> Unit)? = null
    private lateinit var status: TextView
    private val permission = Shizuku.OnRequestPermissionResultListener { _, grant ->
        status.text = if (grant == PackageManager.PERMISSION_GRANTED) {
            "已授权。开始试验后才会监听。"
        } else {
            "未授权，不会启动辅助服务。"
        }
    }
    private val dead = Shizuku.OnBinderDeadListener { disconnected("binder_died") }

    fun controls(activity: ProbeActivity, layout: LinearLayout, status: TextView) {
        this.status = status
        Shizuku.addRequestPermissionResultListener(permission)
        Shizuku.addBinderDeadListener(dead)
        layout.addView(TextView(activity).apply {
            text = "\n可选 · Shizuku 允许以调试用户身份运行，权限超出剪贴板。" +
                "仅在隔离环境授权。每轮结束即停止，测完请在 Shizuku 撤权。"
        })
        activity.button(layout, "单独授权 Shizuku", ::authorize)
        activity.button(layout, "对照辅助读取") { activity.manual(false, true) }
        activity.button(layout, "辅助读取并手动锁屏") { activity.manual(true, true) }
    }

    private fun supported() = Shizuku.pingBinder() && Shizuku.getVersion() >= 13 && Shizuku.getUid() == 2000

    private fun allowed() = supported() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED

    private fun authorize() {
        try {
            when {
                !supported() -> status.text = "请先以非 root 模式启动 Shizuku 13 或更高版本。"
                allowed() -> status.text = "已授权。开始试验后才会监听。"
                Shizuku.shouldShowRequestPermissionRationale() -> status.text = "已拒绝，请在 Shizuku 中管理授权。"
                else -> Shizuku.requestPermission(1)
            }
        } catch (_: RuntimeException) {
            status.text = "辅助服务暂不可用。"
        }
    }

    fun connect(activity: ProbeActivity, token: String, done: (String) -> Unit) {
        this.token = token
        this.done = done
        handler.postDelayed({
            try {
                when {
                    !supported() -> done("not_running_or_unsupported")
                    !allowed() -> done("not_authorized")
                    else -> {
                        val options = Shizuku.UserServiceArgs(ComponentName(activity, TrialService::class.java))
                            .daemon(false).processNameSuffix("clipboard_trial").version(1)
                        args = options
                        Shizuku.bindUserService(options, this)
                    }
                }
            } catch (_: RuntimeException) {
                done("bind_failed")
            }
        }, 500)
    }

    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        val done = done ?: return
        val token = token ?: return
        try {
            if (!allowed()) return disconnected("authorization_lost")
            val trial = ITrial.Stub.asInterface(binder)
            service = trial
            done(trial.watch(token))
        } catch (failure: Exception) {
            disconnected("service_unavailable_${failure.javaClass.simpleName}")
        }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        disconnected("service_disconnected")
    }

    private fun disconnected(reason: String) {
        done?.invoke(reason)
    }

    private fun authorized(): ITrial {
        if (!allowed()) throw SecurityException()
        return service ?: throw SecurityException()
    }

    fun begin(step: Clips.Step) {
        try {
            authorized().begin(step.ordinal)
        } catch (_: Exception) {
            handler.post { disconnected("service_lost") }
        }
    }

    fun report(start: Long): String = try {
        authorized().report(start)
    } catch (_: Exception) {
        handler.post { disconnected("service_lost") }
        "unavailable"
    }

    fun close() {
        done = null
        handler.removeCallbacksAndMessages(null)
        try {
            service?.stop()
        } catch (_: Exception) {
            // 服务可能先于观察端退出。
        }
        try {
            args?.let { Shizuku.unbindUserService(it, this, true) }
        } catch (_: RuntimeException) {
            // 非驻留服务另有固定的退出时限。
        }
        args = null
        service = null
        token = null
    }

    fun destroy() {
        Shizuku.removeRequestPermissionResultListener(permission)
        Shizuku.removeBinderDeadListener(dead)
    }
}
