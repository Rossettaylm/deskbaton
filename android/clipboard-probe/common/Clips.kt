package org.deskbaton.clipboardprobe

import android.app.KeyguardManager
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Parcel
import android.os.PersistableBundle
import android.os.PowerManager
import android.os.ResultReceiver
import android.os.SystemClock
import org.deskbaton.clipboardprobe.Policy.Header
import org.deskbaton.clipboardprobe.Policy.Result
import org.deskbaton.clipboardprobe.Policy.Writer

class Clips(
    context: Context,
    val token: String,
    val manager: ClipboardManager = checkNotNull(context.getSystemService(ClipboardManager::class.java)),
    private val checkWriter: ((Step, Header) -> Writer)? = null
) {
    companion object {
        // 对端 APK 没有匿名回调子类，跨进程只发送系统 ResultReceiver。
        fun endpoint(receiver: ResultReceiver): ResultReceiver {
            val parcel = Parcel.obtain()
            try {
                receiver.writeToParcel(parcel, 0)
                parcel.setDataPosition(0)
                return ResultReceiver.CREATOR.createFromParcel(parcel)
            } finally {
                parcel.recycle()
            }
        }
    }

    enum class Step {
        CONTROL, SENSITIVE, MARKED, LOCAL, REPLAY, REMOTE, PRIVATE, WRITE, CONFLICT, LOCK;

        fun sensitive() = this == SENSITIVE || this == PRIVATE
        fun remote() = this == MARKED || this == REMOTE
        fun text() = when (this) {
            WRITE -> "离线试验 · 到达"
            CONFLICT -> "离线试验 · 新复制"
            else -> "离线试验 · 样本"
        }
    }

    private val keyguard = checkNotNull(context.getSystemService(KeyguardManager::class.java))
    private val power = checkNotNull(context.getSystemService(PowerManager::class.java))
    var writer = Writer.SKIPPED
        private set
    private var problem = ""

    fun unlocked() = power.isInteractive && !keyguard.isKeyguardLocked && !keyguard.isDeviceLocked

    fun screen() = "interactive=${power.isInteractive} keyguard=${keyguard.isKeyguardLocked}" +
        " device_locked=${keyguard.isDeviceLocked} secure=${keyguard.isDeviceSecure}"

    fun write(step: Step): Long {
        check(unlocked())
        val data = ClipData.newPlainText(token, step.text())
        if (step.sensitive() || step.remote()) {
            val flag = if (step.sensitive()) ClipDescription.EXTRA_IS_SENSITIVE else ClipDescription.EXTRA_IS_REMOTE_DEVICE
            data.description.extras = PersistableBundle().apply { putBoolean(flag, true) }
        }
        val started = SystemClock.elapsedRealtime()
        manager.setPrimaryClip(data)
        return started
    }

    private fun header(description: ClipDescription?): Header? {
        if (description == null) return null
        val flags = description.extras
        return Header(
            description.label, description.timestamp,
            description.mimeTypeCount == 1 && description.getMimeType(0) == ClipDescription.MIMETYPE_TEXT_PLAIN,
            flags?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE) == true,
            flags?.getBoolean(ClipDescription.EXTRA_IS_REMOTE_DEVICE) == true
        )
    }

    private fun header() = header(manager.primaryClipDescription)

    fun read(step: Step): Result {
        var stage = "screen"
        problem = ""
        writer = Writer.SKIPPED
        try {
            if (!unlocked()) return Result.PAUSED
            stage = "description"
            val before = header()
            stage = "body"
            return Policy.inspect(token, before) { checked -> readBody(step, checked) }
        } catch (denied: RuntimeException) {
            problem = " failed_at=$stage exception=${denied.javaClass.simpleName}"
            return Result.DENIED
        }
    }

    private fun readBody(step: Step, before: Header): Result {
        if (step.sensitive() || step.remote()) return Result.MISMATCH
        if (checkWriter != null) {
            if (!unlocked()) return Result.PAUSED
            writer = checkWriter(step, before)
            if (writer == Writer.CHANGED) return Result.CHANGED
            if (writer == Writer.OTHER) return Result.WRONG_WRITER
        }
        if (!unlocked()) return Result.PAUSED
        val data = manager.primaryClip ?: return Result.NO_BODY
        if (!Policy.sameSample(token, before, header(data.description))) return Result.CHANGED
        if (data.itemCount != 1) return Result.NOT_PLAIN_TEXT
        val item = data.getItemAt(0)
        if (item.uri != null || item.intent != null || item.htmlText != null || item.text == null) {
            return Result.NOT_PLAIN_TEXT
        }
        if (!step.text().contentEquals(item.text)) return Result.MISMATCH
        return if (unlocked()) Result.MATCH_UNKNOWN else Result.PAUSED
    }

    fun report(step: Step) = "${read(step)}$problem" + if (checkWriter == null) "" else " writer=$writer"

    fun description() = try {
        Policy.describe(token, header()).name
    } catch (denied: RuntimeException) {
        "DENIED failed_at=description exception=${denied.javaClass.simpleName}"
    }

    fun baseline() = try {
        if (unlocked()) header() else null
    } catch (_: RuntimeException) {
        null
    }
}
