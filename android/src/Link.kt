package org.deskbaton.irprobe

import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocket
import org.json.JSONObject

internal class Link(
    val endpoint: Computer,
    val pair: Boolean,
    private val listener: Listener,
) : Thread("DeskBaton-link") {
    interface Listener {
        fun compare(link: Link, name: String, code: String, fingerprint: String, platform: String)
        fun approved(link: Link, pc: Computer): Boolean
        fun state(link: Link, report: Scenes.Report, data: JSONObject, sentAt: Long)
        fun closed(link: Link, message: String, forgotten: Boolean)
    }

    private class Fault(override val message: String) : IOException(message)
    private class Command(val body: JSONObject, val queued: Long = SystemClock.elapsedRealtime())

    private val ui = Handler(Looper.getMainLooper())
    private val confirmation = ArrayBlockingQueue<Boolean>(1)
    private val outgoing = ArrayBlockingQueue<Command>(1)
    private val raw = Socket()
    private lateinit var tls: SSLSocket
    @Volatile private var stopped = false
    @Volatile private var follow = false
    @Volatile private var wakeSaved = false
    private var revoked = false
    private var serial = 0L

    fun confirm(accept: Boolean) {
        confirmation.offer(accept)
    }

    fun follow(enabled: Boolean) {
        follow = enabled
    }

    fun wakeSaved(saved: Boolean) {
        wakeSaved = saved
    }

    fun revoked(): Boolean = revoked

    fun finish() {
        stopped = true
        interrupt()
        closeSocket()
    }

    private fun closeSocket() {
        try {
            raw.close()
        } catch (_: IOException) {
        }
    }

    private fun postIfActive(action: () -> Unit) {
        ui.post { if (!stopped) action() }
    }

    fun request(type: String, target: String?, revision: Long): Long {
        if (stopped || pair || !isAlive) return 0
        return try {
            val action = if (type == "return") "switch" else type
            val cmd = JSONObject().put("type", action)
            if (type == "return") cmd.put("wait_for_target", true)
            val seq = ++serial
            if (action != "forget") cmd.put("seq", seq)
            if (action == "switch") cmd.put("target", target)
            when (action) {
                "switch", "game", "activate", "sleep" -> cmd.put("revision", revision)
            }
            if (outgoing.offer(Command(cmd))) seq else 0L
        } catch (_: Exception) {
            0L
        }
    }

    private fun send(msg: JSONObject) {
        if (stopped) throw InterruptedException()
        Wire.send(tls.outputStream, msg.toString())
    }

    private fun read(): JSONObject {
        val msg = JSONObject(Wire.read(tls.inputStream))
        return when (msg.getString("type")) {
            "version" -> throw Fault("版本不一致，请同步更新电脑和手机")
            "unpaired" -> {
                revoked = true
                throw Fault("电脑已解除配对")
            }
            "occupied" -> throw Fault("电脑已绑定手机，请先在电脑端解除配对")
            else -> msg
        }
    }

    private fun JSONObject.platform(): String {
        val platform = getString("platform")
        if (platform != "macos" && platform != "windows") throw Fault("只支持 Mac 和 Windows")
        return platform
    }

    private fun hello(): JSONObject {
        val identity = Identity.get()
        if (!Wire.local(endpoint.address) || endpoint.port !in 1..65535) throw Fault("请使用局域网地址")
        raw.tcpNoDelay = true
        raw.connect(InetSocketAddress(endpoint.address, endpoint.port), 2600)
        raw.soTimeout = 5000
        tls = identity.connect(raw, endpoint.id, pair)
        val server = Wire.hash(tls.session.peerCertificates[0].encoded)
        val fingerprint = Wire.hex(server)
        if (!pair && endpoint.id != fingerprint) throw Fault("电脑身份已更改，请重新配对")
        val nonce = ByteArray(32).also(SecureRandom()::nextBytes)
        val phone = if (Build.MODEL == "PLZ110") "一加 15T" else Build.MODEL
        send(
            JSONObject()
                .put("type", "open")
                .put("version", Wire.VERSION)
                .put("name", phone)
                .put("pair", pair)
                .put("commit", if (pair) Wire.hex(Wire.hash(nonce)) else ""),
        )
        var next = read()
        var expectedPlatform = endpoint.platform
        if (pair) {
            if (next.getString("type") != "challenge" || next.getInt("version") != Wire.VERSION) {
                throw Fault("配对协议不一致")
            }
            val pc = next.getString("name")
            val proposed = next.platform()
            expectedPlatform = proposed
            val code = Wire.code(identity.fingerprint, server, nonce, Wire.bytes(next.getString("nonce")))
            send(JSONObject().put("type", "reveal").put("nonce", Wire.hex(nonce)))
            if (read().getString("type") != "pending") throw Fault("电脑未允许配对")
            postIfActive { listener.compare(this, pc, code, fingerprint, proposed) }
            val accepted = confirmation.poll(115, TimeUnit.SECONDS) == true
            send(JSONObject().put("type", "confirm").put("accept", accepted))
            if (!accepted) throw Fault("配对已取消")
            tls.soTimeout = 125_000
            next = read()
        }
        if (next.optString("type") != "ready" || next.getInt("version") != Wire.VERSION) {
            throw Fault("连接版本不一致")
        }
        val platform = next.platform()
        if (expectedPlatform != platform) throw Fault("设备平台已改变，请重新配对")
        if (pair) {
            val computer = Computer(fingerprint, next.getString("name"), endpoint.address, endpoint.port, platform)
            postIfActive { listener.approved(this, computer) }
        }
        return next
    }

    private fun JSONObject.optionalString(key: String): String = if (isNull(key)) "" else getString(key)

    private fun JSONObject.report(runId: String, sleepTicket: String): Scenes.Report {
        val peerData = optJSONObject("peer")
        val fingerprint = peerData?.getString("fingerprint").orEmpty()
        return Scenes.Report(endpoint.id, fingerprint, getLong("revision"), SystemClock.elapsedRealtime()).apply {
            phase = getString("phase")
            holding = getBoolean("holding")
            conflict = getBoolean("conflict")
            control = getBoolean("control")
            game = getBoolean("game")
            wake = getBoolean("wake") && control
            sleep = getBoolean("sleep")
            sleepReady = sleepTicket.isNotEmpty()
            sleepFailed = getBoolean("sleep_failed")
            sleepBlock = optionalString("sleep_block")
            shareStatus = getBoolean("share_status")
            val device = optJSONObject("device")
            if (shareStatus && device != null) {
                if (!device.isNull("locked")) locked = device.getBoolean("locked")
                if (!device.isNull("ac")) ac = device.getBoolean("ac")
                if (!device.isNull("charging")) charging = device.getBoolean("charging")
                if (!device.isNull("battery")) battery = device.getInt("battery")
            }
            peerOnline = peerData?.getBoolean("online") == true
            following = getBoolean("following")
            request = getLong("request")
            busy = getBoolean("busy")
            own = getBoolean("own")
            output = optionalString("output")
            run = runId
        }
    }

    private fun pollUntilForgotten(runId: String): Boolean {
        tls.soTimeout = 4800
        var first = true
        var sleepTicket = ""
        while (!stopped) {
            val pending = if (first) null else outgoing.poll(430, TimeUnit.MILLISECONDS)
            first = false
            val sent = SystemClock.elapsedRealtime()
            if (pending != null && sent - pending.queued >= 2000) throw Fault("请求已过期，请确认画面后再试")
            val cmd = pending?.body ?: JSONObject()
                .put("type", "poll")
                .put("follow", follow)
                .put("wake_saved", wakeSaved)
            if (cmd.optString("type") == "sleep") cmd.put("ticket", sleepTicket)
            send(cmd)
            val reply = read()
            if (reply.getString("type") == "forgotten" && cmd.optString("type") == "forget") return true
            if (reply.getString("type") != "state" || cmd.optLong("seq") != reply.getLong("seq")) {
                throw Fault("电脑回复与请求不匹配")
            }
            sleepTicket = reply.optionalString("sleep_ticket")
            val report = reply.report(runId, sleepTicket)
            postIfActive { listener.state(this, report, reply, sent) }
        }
        return false
    }

    override fun run() {
        var message = "连接已断开"
        var forgot = false
        try {
            val ready = hello()
            if (!pair) {
                forgot = pollUntilForgotten(ready.getString("run"))
                if (forgot) message = "已解除配对"
            }
        } catch (e: Fault) {
            message = e.message
        } catch (_: SSLHandshakeException) {
            message = "无法验证电脑身份或 TLS 连接"
        } catch (_: SecurityException) {
            message = "请允许 DeskBaton 访问局域网"
        } catch (e: Exception) {
            message = if (pair) "请检查电脑地址、版本和配对请求" else "未连接，等待重试"
            if (!stopped) Log.d("DeskBaton", "连接结束 · ${e.javaClass.simpleName}")
        } finally {
            closeSocket()
            postIfActive { listener.closed(this, message, forgot || revoked) }
        }
    }
}
