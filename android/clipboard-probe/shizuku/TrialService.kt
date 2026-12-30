package org.deskbaton.clipboardprobe

import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.Process
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.system.exitProcess
import org.deskbaton.clipboardprobe.Policy.Writer

class TrialService(private val host: Context) : ITrial.Stub() {
    private val main = Handler(Looper.getMainLooper())
    private val owner = host.applicationInfo.uid
    private var watcher: Watcher? = null
    private lateinit var clips: Clips
    private var canCheckSource = false

    init {
        main.postDelayed(::destroy, 20_000)
    }

    private fun <T> onMain(action: () -> T): T {
        if (Binder.getCallingUid() != owner || Process.myUid() != 2000) throw SecurityException()
        val future = FutureTask<T> { action() }
        main.post(future)
        return try {
            future.get(2, TimeUnit.SECONDS)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IllegalStateException()
        } catch (_: Exception) {
            future.cancel(false)
            throw IllegalStateException()
        }
    }

    override fun watch(token: String) = onMain { attach(token) }

    private fun attach(token: String): String {
        if (watcher != null || UUID.fromString(token).toString() != token) return "bad_run"
        var stage = "context"
        var status = ""
        try {
            val uid = Process.myUid()
            val name = host.packageManager.getPackagesForUid(uid)?.singleOrNull() ?: return "ambiguous_uid"
            val shell = host.createPackageContext(name, 0)
            if (shell.applicationInfo.uid != uid || Binder.getCallingUid() != uid || name != shell.packageName) {
                return "wrong_uid"
            }
            val sameOp = name == shell.opPackageName
            val background = shell.checkSelfPermission("android.permission.READ_CLIPBOARD_IN_BACKGROUND") ==
                PackageManager.PERMISSION_GRANTED
            canCheckSource = shell.checkSelfPermission("android.permission.SET_CLIP_SOURCE") ==
                PackageManager.PERMISSION_GRANTED
            status = " caller_self=${Binder.getCallingUid() == uid} package_matches=${name == shell.packageName}" +
                " op_matches=$sameOp background_permission=$background source_permission=$canCheckSource"
            if (!background) return "no_background_permission$status"
            stage = "clipboard"
            if (sameOp) {
                clips = Clips(shell, token, checkWriter = ::writer)
            } else {
                // createPackageContext 会继承宿主的操作包，实际调用方是当前调试用户。
                val self = object : ContextWrapper(shell) {
                    override fun getOpPackageName() = packageName
                }
                val manager = ClipboardManager::class.java.getConstructor(Context::class.java, Handler::class.java)
                    .newInstance(self, main)
                clips = Clips(self, token, manager, ::writer)
                status += " own_context=true"
            }
            stage = "listener"
            watcher = Watcher(clips) { false }
            return "connected$status"
        } catch (_: PackageManager.NameNotFoundException) {
            return "no_context"
        } catch (failure: Exception) {
            return "${stage}_unavailable_${failure.javaClass.simpleName}$status"
        }
    }

    override fun begin(step: Int) = onMain {
        checkNotNull(watcher).begin(Clips.Step.entries[step])
    }

    override fun report(started: Long) = onMain { watcher?.report(started, false) ?: "inactive" }

    private fun writer(step: Clips.Step, before: Policy.Header): Writer {
        if (!canCheckSource) return Writer.UNAVAILABLE
        if (step == Clips.Step.WRITE || step.sensitive() || step.remote()) return Writer.SKIPPED
        val expected = if (step == Clips.Step.CONTROL) {
            "org.deskbaton.clipboardprobe"
        } else {
            "org.deskbaton.clipboardsamples"
        }
        return try {
            Policy.writer(clips.token, before, expected, {
                ClipboardManager::class.java.getMethod("getPrimaryClipSource").invoke(clips.manager) as String?
            }, clips::baseline)
        } catch (_: Exception) {
            canCheckSource = false
            Writer.UNAVAILABLE
        }
    }

    override fun stop() = onMain { close() }

    private fun close() {
        watcher?.close()
        watcher = null
    }

    override fun destroy() {
        main.post {
            try {
                close()
            } finally {
                exitProcess(0)
            }
        }
    }
}
