package org.deskbaton.irprobe

import java.nio.ByteBuffer

internal object WakePacket {
    private val macPattern = Regex("([0-9a-f]{2}:){5}[0-9a-f]{2}")

    fun magic(mac: String?): ByteArray? {
        if (mac == null || !macPattern.matches(mac) || mac == "00:00:00:00:00:00") return null
        val address = ByteArray(6) { mac.substring(it * 3, it * 3 + 2).toInt(16).toByte() }
        if ((address[0].toInt() and 1) != 0) return null
        return ByteArray(102) { if (it < 6) -1 else address[it % 6] }
    }

    fun broadcast(local: ByteArray, prefix: Int, target: String): ByteArray? {
        if (local.size != 4 || !Wire.local(target) || prefix !in 8..30) return null
        val minimum = when {
            target.startsWith("10.") -> 8
            target.startsWith("172.") -> 12
            else -> 16
        }
        if (prefix < minimum) return null
        val host = target.split('.').fold(0) { ip, part -> (ip shl 8) or part.toInt() }
        val ip = ByteBuffer.wrap(local).int
        val mask = -1 shl (32 - prefix)
        val network = ip and mask
        val broadcast = ip or mask.inv()
        if ((host and mask) != network || host == ip || host == network || host == broadcast) return null
        return ByteBuffer.allocate(4).putInt(broadcast).array()
    }
}
