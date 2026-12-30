package org.deskbaton.irprobe

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress

internal object LanWake {
    fun send(cm: ConnectivityManager?, address: String, mac: String?, current: () -> Boolean): Boolean {
        val bytes = WakePacket.magic(mac) ?: return false
        val network = cm?.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        val links = cm.getLinkProperties(network) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) ||
            !(caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
        ) return false
        val broadcast = links.linkAddresses.firstNotNullOfOrNull {
            WakePacket.broadcast(it.address.address, it.prefixLength, address)
        } ?: return false
        val destinations = listOf(
            InetAddress.getByAddress(broadcast),
            InetAddress.getByAddress(byteArrayOf(-1, -1, -1, -1)),
            InetAddress.getByName(address),
        )
        var sent = false
        DatagramSocket().use { socket ->
            network.bindSocket(socket)
            socket.broadcast = true
            repeat(3) { attempt ->
                if (attempt != 0) Thread.sleep(500)
                if (network != cm.activeNetwork) return sent
                for (to in destinations) {
                    if (!current()) return sent
                    try {
                        socket.send(DatagramPacket(bytes, bytes.size, to, 9))
                        sent = true
                    } catch (_: IOException) {
                        // 有的接入点只允许其中一种广播或单播。
                    }
                }
            }
        }
        return sent
    }
}
