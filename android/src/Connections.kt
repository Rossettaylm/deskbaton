package org.deskbaton.irprobe

import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.os.SystemClock.elapsedRealtime
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.deskbaton.irprobe.Feedback.Companion.error as failure
import org.deskbaton.irprobe.Feedback.Companion.info
import org.deskbaton.irprobe.Feedback.Companion.success
import org.json.JSONObject
import java.net.InetSocketAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

internal sealed interface Page {
    data class Devices(val known: List<Pair<Computer, String>>, val nearby: List<Computer>) : Page
    data class Detail(val pc: Computer, val fields: List<Pair<String, String>>) : Page
    data class About(val wakeable: List<Computer>) : Page
    data class Sleep(val pc: Computer, val canWake: Boolean, val confirm: () -> Unit) : Page
    data class Forget(val pc: Computer, val connected: Boolean) : Page
    data object Address : Page
    data class Pairing(val name: String, val code: String = "", val fingerprint: String = "") : Page
}

internal class Connections(
    private val app: MainActivity,
    private val scenes: Scenes,
    private val ir: Boolean,
    private val prefs: SharedPreferences,
) : Link.Listener {
    private val ui = Handler(Looper.getMainLooper())
    private val paired = linkedMapOf<String, Computer>()
    private val nearby = linkedMapOf<String, Computer>()
    private val links = mutableMapOf<String, Link>()
    private val errors = mutableMapOf<String, String>()
    private var discovery: Discovery? = null
    private var pairing: Link? = null
    private var running = false
    var page by mutableStateOf<Page?>(null)
        private set

    init {
        for (slot in listOf("macos", "windows")) {
            val pc = Computer.decode(prefs.getString(slot, "")) ?: continue
            if (pc.platform == slot) remember(pc)
        }
    }

    private fun remember(pc: Computer) {
        paired[pc.id] = pc
        scenes.bind(pc.id, pc.platform, pc.defaultKey())
    }

    val size get() = paired.size
    operator fun get(id: String?) = links[id]
    fun computer(id: String) = paired[id]
    fun wakeAddress(id: String) = if (id in paired) prefs.getString("wol.$id", "").orEmpty() else ""
    fun canWake(id: String?) = id != null && wakeAddress(id).isNotEmpty()
    fun requestedSleep(id: String) = prefs.contains("slept.$id")

    private fun lastOnline(id: String): String {
        val time = prefs.getLong("online.$id", 0)
        if (time == 0L) return ""
        val stamp = SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(Date(time))
        return "\n上次在线 · $stamp" + if (requestedSleep(id)) " · 已请求睡眠" else ""
    }

    fun start() {
        running = true
        if (paired.isNotEmpty()) discover()
        paired.values.forEach(::connect)
    }

    fun stop() {
        running = false
        ui.removeCallbacksAndMessages(null)
        dismiss()
        discovery?.close()
        discovery = null
        nearby.clear()
        pairing?.finish()
        pairing = null
        links.values.forEach(Link::finish)
        links.clear()
        scenes.clear()
    }

    private fun discover() {
        if (discovery != null) return
        discovery = Discovery(app) { pc ->
            if (running) {
                nearby[pc.id] = pc
                reconnect(pc.id)
                if (page is Page.Devices) devices()
            }
        }.also { it.start() }
    }

    fun reconnect(id: String) {
        paired[id]?.let(::connect)
    }

    private fun connect(pc: Computer) {
        if (!running || pc.id in links || pc.id !in paired) return
        val endpoint = nearby[pc.id]?.let { Computer(pc.id, pc.name, it.address, it.port, pc.platform) } ?: pc
        val link = Link(endpoint, false, this)
        links[pc.id] = link
        link.start()
    }

    override fun state(link: Link, report: Scenes.Report, data: JSONObject, sentAt: Long) {
        val id = report.id
        if (!running || links[id] !== link) return
        val fresh = scenes.get(id, elapsedRealtime()) == null
        scenes.received(report)
        val now = System.currentTimeMillis()
        val online = "online.$id"
        val slept = "slept.$id"
        if (fresh || abs(now - prefs.getLong(online, 0)) >= 30_000) {
            prefs.edit().putLong(online, now).apply()
        }
        if (data.optString("result") == "sleep_queued") {
            prefs.edit().putLong(slept, now).putLong(online, now).apply()
        } else if (requestedSleep(id) && (fresh || report.sleepFailed || abs(now - prefs.getLong(slept, 0)) >= 12_000)) {
            prefs.edit().remove(slept).apply()
            if (!fresh) app.sleepUnconfirmed(link.endpoint, report.sleepFailed)
        }
        // 只有通过原证书校验的状态可更新地址。发现广播只用于尝试建立连接。
        val mac = if (report.wake && !data.isNull("wol_mac")) data.optString("wol_mac") else ""
        val saved = wakeAddress(id)
        val address = if (mac != saved && WakePacket.magic(mac) == null) "" else mac
        if (saved != address) {
            prefs.edit().putString("wol.$id", address.ifEmpty { null }).apply()
        }
        link.wakeSaved(address.isNotEmpty())
        link.follow(ir && scenes.key(report.peer) != null && id != report.peer)
        errors.remove(id)
        if (fresh) {
            val old = paired[id]
            if (old != null && (link.endpoint.address != old.address || link.endpoint.port != old.port)) {
                paired[id] = link.endpoint
                prefs.edit().putString(old.platform, link.endpoint.encode()).apply()
            }
        }
        app.onState(link, report, data, sentAt)
    }

    override fun closed(link: Link, message: String, forgotten: Boolean) {
        if (!running) return
        if (link === pairing) {
            pairing = null
            dismiss()
            app.feedback(failure("配对未完成", message))
            return
        }
        val pc = link.endpoint
        if (links[pc.id] !== link) return
        links.remove(pc.id)
        scenes.disconnected(pc.id)
        if (forgotten) {
            remove(pc)
            app.feedback(if (link.revoked()) info("${pc.label()} 已解除配对")
                         else success("已解除与 ${pc.label()} 的配对"))
        } else {
            errors[pc.id] = message
            app.onDisconnected(pc.id)
            if ("解除配对" !in message && "版本不一致" !in message) {
                ui.postDelayed({ reconnect(pc.id) }, 3200)
            }
        }
    }

    private fun show(next: Page?) {
        if (next != null && !running) return
        app.clearToast()
        page = next
    }

    fun dismiss() = show(null)

    fun refreshPage(now: Long) {
        when (val visible = page) {
            is Page.Devices -> page = menu(now)
            is Page.Detail -> page = details(visible.pc, now)
            else -> Unit
        }
    }

    fun confirmSleep(pc: Computer, confirm: () -> Unit) = show(Page.Sleep(pc, canWake(pc.id), confirm))

    fun devices() {
        if (!running || pairing != null) return
        discover()
        if (page is Page.Devices) refreshPage(elapsedRealtime()) else show(menu(elapsedRealtime()))
    }

    private fun menu(now: Long): Page.Devices {
        val known = paired.values.map { pc ->
            val state = scenes.get(pc.id, now)
            pc to when {
                state == null -> errors[pc.id] ?: "正在连接"
                state.holding -> "当前电脑"
                state.busy -> "切换中"
                else -> "在线"
            }
        }
        return Page.Devices(known, nearby.values.filter { it.id !in paired })
    }

    fun refresh() {
        dismiss()
        app.refresh()
    }

    fun about() {
        val now = elapsedRealtime()
        show(Page.About(paired.values.filter { scenes.get(it.id, now)?.wake ?: canWake(it.id) }))
    }

    fun wakeOnly(pc: Computer) {
        dismiss()
        app.wakeOnly(pc)
    }

    fun detail(pc: Computer) = show(details(pc, elapsedRealtime()))

    private fun details(pc: Computer, now: Long): Page.Detail {
        val s = scenes.get(pc.id, now)
        val status = when {
            s == null -> (errors[pc.id] ?: "等待连接") + lastOnline(pc.id)
            s.busy -> "交棒中"
            s.holding -> "在线 · 当前电脑"
            else -> "在线"
        }
        val sleep = when {
            s == null -> "未连接"
            requestedSleep(pc.id) -> "已请求睡眠"
            !s.sleep -> "未授权"
            s.canSleep(now) -> "已授权，可睡眠"
            else -> "已授权 · ${s.sleepState(now).label}"
        }
        val wake = when {
            canWake(pc.id) -> "已保存局域网唤醒地址"
            s == null -> "未保存唤醒地址"
            s.wake -> "可点亮屏幕，暂无唤醒地址"
            else -> "未开启手机唤醒"
        }
        val access = if (s == null) "未连接" else listOf(
            if (s.control) "允许交棒" else "未授权交棒",
            if (s.following) "前台跟随中" else "未跟随",
            if (s.game) "允许 HDMI 1" else "未授权 HDMI 1"
        ).joinToString(" · ")
        val audio = "${pc.label()} 对应 ${pc.defaultKey().label}" +
            (s?.output?.takeIf(String::isNotEmpty)?.let { "\n系统输出 · $it" } ?: "")
        return Page.Detail(pc, listOf("连接" to status, "电源" to (s?.powerDetails() ?: "未知"),
            "睡眠" to sleep, "唤醒" to wake, "权限" to access, "音箱" to audio))
    }

    fun restart(pc: Computer) {
        dismiss()
        links.remove(pc.id)?.finish()
        scenes.disconnected(pc.id)
        app.onDisconnected(pc.id)
        reconnect(pc.id)
        app.feedback(info("正在重新连接 ${pc.label()}…"))
    }

    fun unpair(pc: Computer) = show(Page.Forget(pc, scenes.get(pc.id, elapsedRealtime()) != null))

    fun forget(request: Page.Forget) {
        if (page !== request) return
        dismiss()
        val pc = request.pc
        if (!request.connected) {
            remove(pc)
            app.feedback(info("已从手机移除 ${pc.label()}", "请在电脑的设备管理中解除原有授权"))
            return
        }
        if ((links[pc.id]?.request("forget", null, 0) ?: 0L) == 0L) {
            app.feedback(failure("未能解除配对", "连接已变化，请重试"))
        }
    }

    private fun remove(pc: Computer) {
        val visible = page
        if ((visible is Page.Detail && visible.pc.id == pc.id) ||
            (visible is Page.Forget && visible.pc.id == pc.id)) dismiss()
        paired.remove(pc.id)
        links.remove(pc.id)?.finish()
        scenes.unbind(pc.id)
        links.values.forEach { it.follow(false) }
        errors.remove(pc.id)
        prefs.edit().remove(pc.platform).remove("seen.${pc.id}").remove("wol.${pc.id}")
            .remove("online.${pc.id}").remove("slept.${pc.id}").apply()
        app.onDisconnected(pc.id)
    }

    fun manual() = show(Page.Address)

    fun connectAddress(target: InetSocketAddress) {
        dismiss()
        pair(Computer("", target.hostString, target.hostString, target.port, ""))
    }

    fun pair(pc: Computer) {
        if (!running || pairing != null) return
        if (paired.size >= 2) {
            app.feedback(info("已配对两台电脑", "请先解除与旧电脑的配对"))
            return
        }
        pairing = Link(pc, true, this)
        show(Page.Pairing(pc.name))
        pairing?.start()
    }

    fun cancelPair() {
        pairing?.finish()
        pairing = null
        dismiss()
    }

    override fun compare(link: Link, name: String, code: String, fingerprint: String, platform: String) {
        if (!running || pairing !== link) return
        if (scenes.id(platform) != null || fingerprint in paired) {
            cancelPair()
            app.feedback(info("已配对同平台电脑", "请先解除与旧电脑的配对"))
            return
        }
        show(Page.Pairing(name, code, fingerprint.take(12)))
    }

    fun acceptPair(request: Page.Pairing) {
        if (page !== request || request.fingerprint.isEmpty()) return
        pairing?.confirm(true)
        show(request.copy(fingerprint = ""))
    }

    override fun approved(link: Link, pc: Computer): Boolean {
        if (!running || pairing !== link) return false
        pairing = null
        dismiss()
        val previous = scenes.id(pc.platform)
        if (previous != null && previous != pc.id) {
            app.feedback(info("已配对同平台电脑", "请先解除与旧电脑的配对"))
            return false
        }
        remember(pc)
        prefs.edit().putString(pc.platform, pc.encode()).apply()
        connect(pc)
        app.feedback(success("已配对 · ${pc.name}"))
        return true
    }
}
