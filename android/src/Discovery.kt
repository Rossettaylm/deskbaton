package org.deskbaton.irprobe

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper

@Suppress("DEPRECATION")
internal class Discovery(context: Context, private val listener: Listener) : NsdManager.DiscoveryListener {
    fun interface Listener {
        fun found(computer: Computer)
    }

    private val nsd = context.getSystemService(NsdManager::class.java)
    private val ui = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var active = false
    private var busy = false

    fun start() {
        if (active || nsd == null) return
        try {
            active = true
            nsd.discoverServices("_deskbaton._tcp.", NsdManager.PROTOCOL_DNS_SD, this)
        } catch (_: RuntimeException) {
            active = false
        }
    }

    fun close() {
        if (active) {
            try {
                nsd?.stopServiceDiscovery(this)
            } catch (_: RuntimeException) {
            }
        }
        active = false
        queue.clear()
    }

    private fun next() {
        if (busy || !active || queue.isEmpty() || nsd == null) return
        busy = true
        try {
            nsd.resolveService(queue.removeFirst(), object : NsdManager.ResolveListener {
                override fun onResolveFailed(service: NsdServiceInfo, error: Int) = finish(null)
                override fun onServiceResolved(service: NsdServiceInfo) = finish(service)
            })
        } catch (_: RuntimeException) {
            finish(null)
        }
    }

    private fun finish(service: NsdServiceInfo?) {
        ui.post {
            busy = false
            if (!active) return@post
            service?.computer()?.let(listener::found)
            next()
        }
    }

    private fun NsdServiceInfo.computer(): Computer? {
        val address = if (Build.VERSION.SDK_INT >= 34) {
            hostAddresses.firstOrNull { Wire.local(it.hostAddress) }?.hostAddress
        } else {
            host?.hostAddress
        } ?: return null
        val pin = attributes["fp"]?.toString(Charsets.US_ASCII) ?: return null
        if (!Wire.validHash(pin) || !Wire.local(address) || port !in 1..65535) return null
        return Computer(pin, serviceName, address, port, "")
    }

    override fun onServiceFound(service: NsdServiceInfo) {
        ui.post {
            if (active && queue.size < 16) {
                queue.addLast(service)
                next()
            }
        }
    }

    override fun onStartDiscoveryFailed(type: String, code: Int) {
        ui.post(::close)
    }

    override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
    override fun onServiceLost(service: NsdServiceInfo) = Unit
    override fun onDiscoveryStarted(type: String) = Unit
    override fun onDiscoveryStopped(type: String) = Unit
}
