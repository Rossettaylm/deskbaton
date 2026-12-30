package org.deskbaton.irprobe

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

internal class Identity private constructor() : X509ExtendedKeyManager() {
    companion object {
        private const val ALIAS = "deskbaton.controller.tls.v1"
        private val instance by lazy { Identity() }

        fun get(): Identity = instance
    }

    private val key: PrivateKey
    private val cert: X509Certificate
    val fingerprint: ByteArray

    init {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            val generator = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore")
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                // Conscrypt 已完成 TLS 消息摘要，交给密钥库的只是签名输入。
                .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                .setCertificateSubject(X500Principal("CN=DeskBaton Controller"))
                .build()
            generator.initialize(spec)
            generator.generateKeyPair()
        }
        key = store.getKey(ALIAS, null) as PrivateKey
        cert = store.getCertificate(ALIAS) as X509Certificate
        fingerprint = Wire.hash(cert.encoded)
    }

    override fun getClientAliases(type: String?, issuers: Array<out Principal>?): Array<String>? =
        if ("EC".equals(type, ignoreCase = true)) arrayOf(ALIAS) else null

    override fun chooseClientAlias(
        types: Array<out String>?,
        issuers: Array<out Principal>?,
        socket: Socket?,
    ): String? = if (types?.any { it.equals("EC", ignoreCase = true) } == true) ALIAS else null

    override fun getPrivateKey(alias: String?): PrivateKey? = if (alias == ALIAS) key else null

    override fun getCertificateChain(alias: String?): Array<X509Certificate>? =
        if (alias == ALIAS) arrayOf(cert) else null

    override fun getServerAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = null

    override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null

    private class ComputerTrust(private val pin: String) : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>?, type: String?) {
            throw CertificateException("手机不接受入站连接")
        }

        override fun checkServerTrusted(chain: Array<out X509Certificate>?, type: String?) {
            val server = chain?.firstOrNull() ?: throw CertificateException("电脑没有提供证书")
            val presented = Wire.hex(Wire.hash(server.encoded))
            if (pin.isNotEmpty() && pin != presented) throw CertificateException("电脑身份已变化")
            // 手动输入地址进行首次配对时，双方仍须核对由 TLS 证书和随机数计算的配对码。
            try {
                server.checkValidity()
                server.verify(server.publicKey)
            } catch (e: Exception) {
                throw CertificateException("电脑身份证书无效", e)
            }
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun connect(raw: Socket, pin: String, pairing: Boolean): SSLSocket {
        if (pin.isEmpty() && !pairing) throw CertificateException("没有保存电脑指纹")
        val context = SSLContext.getInstance("TLSv1.3")
        context.init(arrayOf(this), arrayOf(ComputerTrust(pin)), null)
        val socket = context.socketFactory.createSocket(raw, "deskbaton", raw.port, true) as SSLSocket
        socket.enabledProtocols = arrayOf("TLSv1.3")
        socket.startHandshake()
        return socket
    }
}
