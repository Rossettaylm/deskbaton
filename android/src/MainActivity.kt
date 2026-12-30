package org.deskbaton.irprobe

import android.app.KeyguardManager
import android.content.SharedPreferences
import android.hardware.ConsumerIrManager
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.SystemClock.elapsedRealtime
import android.view.HapticFeedbackConstants
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.deskbaton.irprobe.Feedback.Companion.error as failure
import org.deskbaton.irprobe.Feedback.Companion.info
import org.deskbaton.irprobe.Feedback.Companion.sleepBlocked
import org.deskbaton.irprobe.Feedback.Companion.success
import org.deskbaton.irprobe.ReturnPlan.Stage
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.concurrent.thread

internal class MainActivity : ComponentActivity(), HomeActions {
    private val scenes = Scenes()
    private val ui = Handler(Looper.getMainLooper())
    private val sender = Executors.newSingleThreadExecutor()
    private lateinit var computers: Connections
    private lateinit var prefs: SharedPreferences
    private var remote: Remote? = null
    private var ir: ConsumerIrManager? = null
    private var irError: String? = null
    private val infrared get() = irError == null
    private var active = false
    private var home by mutableStateOf(HomeState())
    private var toast by mutableStateOf<ToastEvent?>(null)
    private var speaker: SpeakerState? = null

    private data class Pending(
        val link: Link, val command: String, val sequence: Long, val revision: Long, val until: Long,
    )
    private data class Miss(val target: String, val token: String, val source: String)

    private var missed: Miss? = null
    private var waiting: Pending? = null
    private var returning: ReturnPlan? = null
    private var wakeWorker: Thread? = null
    private var wakeSent = false
    @Volatile private var manual = 0L
    @Volatile private var generation = 0L

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            val pending = waiting
            if (pending != null && elapsedRealtime() > pending.until) {
                waiting = null
                feedback(if (pending.command == "sleep") failure("未收到睡眠回执", "请核对电脑状态")
                         else failure("未收到电脑确认", "请核对画面后再操作"))
            }
            advanceReturn()
            render()
            ui.postDelayed(this, 600)
        }
    }

    private fun prepare(): String? {
        try {
            remote = assets.open("edifier.properties").use { Remote(it) }
        } catch (_: Exception) {
            return "音箱配置不可用"
        }
        return try {
            val emitter = getSystemService(ConsumerIrManager::class.java)
            ir = emitter
            when {
                emitter == null || !emitter.hasIrEmitter() -> "手机没有红外发射器"
                emitter.carrierFrequencies?.any { Nec.HZ in it.minFrequency..it.maxFrequency } == true -> null
                else -> "无法使用 38 kHz 红外"
            }
        } catch (_: RuntimeException) {
            "红外服务暂不可用"
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        prefs = getSharedPreferences("desktop", MODE_PRIVATE)
        irError = prepare()
        computers = Connections(this, scenes, infrared, prefs)
        setContent {
            DeskApp(home, this, computers, toast) { event ->
                if (toast === event) clearToast()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        active = true
        generation++
        remote?.setForeground(true)
        computers.start()
        tick.run()
    }

    override fun onPause() {
        active = false
        generation++
        remote?.setForeground(false)
        waiting = null
        stopReturn()
        clearToast()
        speaker = null
        home = home.copy(checking = false, speaker = null)
        ui.removeCallbacksAndMessages(null)
        computers.stop()
        super.onPause()
    }

    override fun onDestroy() {
        sender.shutdownNow()
        super.onDestroy()
    }

    private fun unlocked() = getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false

    override fun devices() {
        stopReturn()
        render()
        computers.devices()
    }

    private fun projection(now: Long) = HomeProjection(scenes, computers, irError, now, returning)

    fun render() {
        if (!active) return
        val now = elapsedRealtime()
        home = projection(now).state(waiting?.command, missed?.target, wakeSent, speaker)
        computers.refreshPage(now)
    }

    private fun idle(now: Long) = active && unlocked() && waiting == null &&
        returning == null && scenes.busy(now) == null

    override fun power(platform: String) {
        val now = elapsedRealtime()
        if (!idle(now)) return
        val id = scenes.id(platform) ?: return
        val pc = computers.computer(id) ?: return
        val initial = scenes.get(id, now)
        if (initial == null) {
            if (computers.canWake(id)) wakeOnly(pc) else computers.detail(pc)
            return
        }
        if (computers.requestedSleep(id)) return
        if (!initial.canSleep(now)) {
            feedback(sleepBlocked(pc.label(), initial.sleepState(now)))
            return
        }
        val connection = computers[id]
        computers.confirmSleep(pc) {
            val at = elapsedRealtime()
            val current = scenes.get(id, at)
            if (!idle(at) || current == null || connection !== computers[id] ||
                !current.mayConfirmSleep(initial, at) || at - now >= 30_000) {
                feedback(failure("无法请求睡眠", "电脑状态已变化或确认已超时，请重试"))
            } else {
                submit(current, null, "sleep")
            }
        }
    }

    fun sleepUnconfirmed(pc: Computer, failed: Boolean) {
        feedback(if (failed) failure("${pc.label()} 未能进入睡眠", "请检查权限或正在进行的操作")
                 else info("${pc.label()} 仍在线，未确认睡眠"))
    }

    fun clearToast() { toast = null }

    fun feedback(message: Feedback) {
        if (!active) return
        if (message.kind != Feedback.Kind.RECEIPT) toast = ToastEvent(message)
        render()
    }

    fun refresh() {
        if (waiting != null || returning != null) return
        val sent = listOf("macos", "windows").count { platform ->
            (computers[scenes.id(platform)]?.request("check", null, 0) ?: 0) > 0
        }
        feedback(info(if (sent > 0) "正在读取显示器输入源…" else "当前没有已连接的电脑"))
    }

    override fun scene(platform: String) {
        if (!active || !unlocked()) return
        val now = elapsedRealtime()
        val holder = scenes.holder(now)
        returning?.let { plan ->
            if (plan.target == scenes.id(platform)) {
                val accepted = plan.submitted()
                stopReturn()
                feedback(info(if (accepted) "已停止音箱跟随，电脑继续处理交棒" else "已取消等待"))
            }
            return
        }
        if (waiting != null) return
        if (platform == "game") {
            if (holder != null && scenes.canGame(holder, now)) submit(holder, null, "game")
            return
        }
        val target = scenes.id(platform) ?: return devices()
        if (scenes.busy(now) != null || !projection(now).enabled(platform)) return
        val pc = scenes.get(target, now)
        when {
            holder == null || (pc == null && computers.canWake(target)) -> {
                val other = scenes.id(if (platform == "macos") "windows" else "macos") ?: return
                begin(ReturnPlan(target, other, pc == null || pc.wake, now), pc)
            }
            holder.id == target -> sync()
            scenes.canSwitch(holder, target, now) -> submit(holder, target, "switch")
        }
    }

    fun wakeOnly(device: Computer) {
        val now = elapsedRealtime()
        if (!idle(now)) return
        val pc = scenes.get(device.id, now)
        if (computers.computer(device.id) == null || !(pc?.wake ?: computers.canWake(device.id))) {
            feedback(info("请在 ${device.label()} 开启唤醒权限", "保持手机应用在前台，等待连接"))
            return
        }
        begin(ReturnPlan.wakeOnly(device.id, now), pc)
    }

    private fun begin(plan: ReturnPlan, pc: Scenes.Report?) {
        val device = computers.computer(plan.target) ?: return
        returning = plan
        wakeSent = false
        clearToast()
        if (pc == null) {
            val address = computers.wakeAddress(plan.target)
            computers.reconnect(plan.target)
            wakeWorker = thread(name = "DeskBaton-wake") { wake(device, address) }
        }
        advanceReturn()
        render()
    }

    private fun wake(pc: Computer, address: String) {
        val worker = Thread.currentThread()
        val sent = try {
            LanWake.send(getSystemService(ConnectivityManager::class.java), pc.address, address) {
                !worker.isInterrupted && unlocked()
            }
        } catch (_: InterruptedException) {
            return
        } catch (_: IOException) {
            false
        } catch (_: RuntimeException) {
            false
        }
        ui.post {
            if (wakeWorker !== worker || !active) return@post
            wakeWorker = null
            if (sent) {
                wakeSent = true
                computers.reconnect(pc.id)
                render()
            } else {
                stopReturn()
                feedback(failure("未能发送唤醒信号", "请连接与电脑相同的 Wi-Fi，或手动唤醒"))
            }
        }
    }

    private fun stopWake() {
        wakeWorker?.interrupt()
        wakeWorker = null
    }

    private fun stopReturn() {
        stopWake()
        returning?.cancel()
        returning = null
    }

    private fun advanceReturn() {
        val plan = returning ?: return
        if (!active || !unlocked()) return stopReturn()
        plan.advance(scenes, elapsedRealtime()) { pc, action, target ->
            computers[pc.id]?.request(action, target, pc.revision) ?: 0L
        }
        if (plan.stage != Stage.CONNECTING) stopWake()
        if (!plan.finished()) return
        val name = if (plan.target == scenes.id("macos")) "Mac" else "Windows"
        stopReturn()
        when (plan.stage) {
            Stage.PREPARED -> feedback(info("$name 已在线，已请求点亮输出", "未切屏或切换音源"))
            Stage.DONE -> {
                val sound = scenes.key(plan.target) ?: return
                if (!infrared) feedback(info("$name 画面已确认", "请用遥控器选择 ${sound.label}"))
                else if (!transmit(sound, automatic = true, target = plan.target)) {
                    feedback(info("$name 已接管，未发送红外", "可点「同步音箱」重试"))
                }
            }
            Stage.TIMEOUT -> feedback(if (plan.onlyWake()) failure("等待唤醒超时", "请确认 $name 是否已唤醒")
                                      else failure("未能确认 $name 画面", "等待超时，请检查电脑和显示器输入源"))
            else -> feedback(info("已停止等待", "连接、授权或画面已变化"))
        }
    }

    override fun sync() {
        val now = elapsedRealtime()
        val holder = scenes.holder(now) ?: return
        if (idle(now) && infrared) submit(holder, null, "check")
    }

    private fun submit(holder: Scenes.Report, target: String?, command: String) {
        val link = computers[holder.id] ?: return
        if (!active || !unlocked()) return
        val now = elapsedRealtime()
        val seq = link.request(command, target, holder.revision)
        if (seq == 0L) {
            feedback(info("操作进行中，请稍后再试"))
            return
        }
        if (command == "game") scenes.armGame(holder, seq, now)
        waiting = Pending(link, command, seq, holder.revision, now + 5200)
        clearToast()
        render()
    }

    fun onDisconnected(id: String) {
        returning?.let {
            it.disconnected(id)
            advanceReturn()
        }
        val pending = waiting
        if (pending != null && pending.link.endpoint.id == id) {
            waiting = null
            feedback(failure("连接已中断", if (pending.command == "sleep") "未确认睡眠，请核对电脑状态" else "请核对实际画面"))
        }
        generation++
        render()
    }

    fun onState(link: Link, r: Scenes.Report, data: JSONObject, sentAt: Long) {
        val now = elapsedRealtime()
        val seq = data.optLong("seq")
        val result = data.optString("result")
        returning?.let {
            it.reply(r, seq, result, now)
            advanceReturn()
        }
        val pending = waiting
        if (pending != null && pending.link === link && pending.sequence == seq) {
            waiting = null
            when {
                pending.command == "sleep" -> {
                    val name = link.endpoint.label()
                    feedback(if (result == "sleep_queued") success("已请求 $name 睡眠")
                             else sleepBlocked(name, r.sleepState(now)))
                    return
                }
                pending.command == "game" -> {
                    val key = scenes.gameResult(r, seq, result, now)
                    when {
                        result != "hdmi1_requested" -> feedback(failure("未确认 HDMI 1 写入", "未发送 LINE 2，请核对画面"))
                        !infrared -> feedback(info("已请求 HDMI 1", "请用遥控器选择 LINE 2"))
                        key == null || now >= pending.until || !transmit(key, true, "game") ->
                            feedback(info("已请求 HDMI 1，未发送红外", "可单独点 LINE 2"))
                    }
                    render()
                    return
                }
                result == "changed" -> feedback(info("电脑状态已变化或正在切换", "请确认后再试"))
                pending.command == "check" -> {
                    if (scenes.holder(now) === r && r.revision == pending.revision && now < pending.until) {
                        scenes.key(r.id)?.let(::press)
                    } else {
                        feedback(info("画面归属已变化，请重新确认"))
                    }
                }
            }
        }
        if (r.own && !r.busy) {
            val history = "result.${r.id}"
            val token = "${r.run}-${r.request}"
            if (token != prefs.getString(history, "")) {
                prefs.edit().putString(history, token).apply()
                when (r.phase) {
                    "failed" -> feedback(failure("未能确认交棒", "请检查目标电脑和实际画面"))
                    "offline_requested" -> feedback(info("已请求切换到 Windows", "等待电脑上线"))
                }
            }
        }
        if (infrared) data.optJSONObject("change")?.let { follow(r, it, now, sentAt) }
        render()
    }

    private fun follow(r: Scenes.Report, change: JSONObject, now: Long, sentAt: Long) {
        val target = change.optString("target", "")
        if (target != r.peer || scenes.key(target) == null) return
        val request = change.optLong("request")
        val token = "${r.run}-$request"
        val seen = "seen.${r.id}"
        if (change.optBoolean("live") && request == r.request) {
            val age = change.optLong("age_ms", 3000)
            val started = change.optLong("started_ms", age)
            val key = scenes.auto(r, target, request, now, sentAt - age, sentAt - started) ?: return
            if (!transmit(key, true, target, token, r.id)) missed = Miss(target, token, r.id)
        } else if (change.optBoolean("missed") && token != prefs.getString(seen, "")) {
            val age = change.optLong("started_ms", 0)
            if (prefs.getLong("manualTime", 0) < System.currentTimeMillis() - age - 500) {
                missed = Miss(target, token, r.id)
            } else {
                prefs.edit().putString(seen, token).apply()
            }
        }
    }

    override fun press(key: Remote.Key) {
        if (!active || !unlocked()) return
        if (!infrared) return feedback(info("请用原遥控器选择 ${key.label}"))
        if (key.device.isNotEmpty()) {
            stopReturn()
            manual++
            scenes.manual(elapsedRealtime())
            if (waiting?.command == "check") waiting = null
        }
        transmit(key, false)
        render()
    }

    private fun transmit(
        key: Remote.Key, automatic: Boolean, target: String = "", token: String = "", source: String = "",
    ): Boolean {
        if (!infrared || !active || !unlocked() || (!automatic && !hasWindowFocus())) return false
        val control = remote ?: return false
        val emitter = ir ?: return false
        val ticket = control.press(key, elapsedRealtime())
        if (ticket < 0) return false
        val selection = manual
        val session = generation
        if (!automatic) window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        sender.execute {
            val sent = try {
                val pulse = control.pattern(key)
                if (!control.current(ticket) || !unlocked() ||
                    (automatic && (selection != manual || session != generation))) return@execute
                emitter.transmit(Nec.HZ, pulse)
                true
            } catch (_: RuntimeException) {
                false
            } finally {
                control.finish()
            }
            ui.post {
                if (!control.current(ticket) || !active) return@post
                if (sent && key.device.isNotEmpty()) {
                    val edit = prefs.edit()
                    missed?.let { edit.putString("seen.${it.source}", it.token) }
                    missed = null
                    if (automatic && source.isNotEmpty()) edit.putString("seen.$source", token)
                    else edit.putLong("manualTime", System.currentTimeMillis())
                    edit.apply()
                } else if (!sent && source.isNotEmpty()) {
                    missed = Miss(target, token, source)
                }
                // 电脑发起的跟随只确认红外发送，不能据此确认目标已接管。
                val message = Feedback.infrared(key, sent, if (source.isEmpty()) target else "")
                speaker = if (sent) SpeakerState(
                    SystemClock.uptimeMillis(), message.title.takeIf { message.kind == Feedback.Kind.RECEIPT }
                ) else null
                feedback(message)
            }
        }
        return true
    }
}
