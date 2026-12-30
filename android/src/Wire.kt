package org.deskbaton.irprobe

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.security.MessageDigest

internal object Wire {
    const val VERSION = 12
    private const val CHANNEL = 4
    private const val MAX = 4096
    private const val HEX = "0123456789abcdef"
    private val ipPattern = Regex("""[0-9]{1,3}(\.[0-9]{1,3}){3}""")
    private val portPattern = Regex("[0-9]{1,5}")
    private val hashPattern = Regex("[0-9a-f]{64}")

    fun local(address: String?): Boolean {
        if (address == null || !ipPattern.matches(address)) return false
        val parts = address.split('.')
        if (parts.any { it.toInt() > 255 || (it.length > 1 && it.startsWith('0')) }) return false
        val a = parts[0].toInt()
        val b = parts[1].toInt()
        return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254)
    }

    fun manualAddress(input: String): InetSocketAddress? {
        val parts = input.trim { it <= ' ' }.split(':')
        if (parts.size > 2 || !local(parts[0])) return null
        val port = parts.getOrNull(1)?.let {
            if (!portPattern.matches(it)) return null
            it.toInt()
        } ?: 47800
        if (port !in 1..65535) return null
        return InetSocketAddress.createUnresolved(parts[0], port)
    }

    fun hex(bytes: ByteArray): String = buildString(bytes.size * 2) {
        for (byte in bytes) {
            val value = byte.toInt() and 0xff
            append(HEX[value ushr 4])
            append(HEX[value and 15])
        }
    }

    fun validHash(text: String): Boolean = hashPattern.matches(text)

    fun bytes(text: String): ByteArray {
        if (!validHash(text)) throw IOException("配对数据格式错误")
        return ByteArray(32) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    }

    fun hash(vararg blocks: ByteArray): ByteArray {
        val sha = MessageDigest.getInstance("SHA-256")
        blocks.forEach(sha::update)
        return sha.digest()
    }

    fun code(client: ByteArray, server: ByteArray, nonce: ByteArray, theirs: ByteArray): String {
        val hash = hash("deskbaton-pair-v1".toByteArray(), client, server, nonce, theirs)
        val number = ByteBuffer.wrap(hash).int.toLong() and 0xffffffffL
        return (number % 1_000_000).toString().padStart(6, '0')
    }

    fun send(output: OutputStream, value: String) {
        val data = value.toByteArray()
        if (data.size > MAX) throw IOException("手机请求过长")
        with(DataOutputStream(output)) {
            writeInt(data.size + 2)
            writeByte(CHANNEL)
            writeByte(0)
            write(data)
            flush()
        }
    }

    fun read(input: InputStream): String {
        val stream = DataInputStream(input)
        val size = stream.readInt()
        if (size !in 2..MAX + 2 || stream.readUnsignedShort() != (CHANNEL shl 8)) {
            throw IOException("电脑返回了无效控制帧")
        }
        val bytes = ByteArray(size - 2)
        stream.readFully(bytes)
        return String(bytes, Charsets.UTF_8)
    }
}
