package org.deskbaton.irprobe;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import java.net.Socket;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509ExtendedKeyManager;
import javax.net.ssl.X509TrustManager;
import javax.security.auth.x500.X500Principal;

final class Identity extends X509ExtendedKeyManager {
    private static final String ALIAS = "deskbaton.controller.tls.v1";
    private final PrivateKey key;
    private final X509Certificate cert;
    final byte[] fingerprint;
    private static Identity instance;

    static synchronized Identity get() throws Exception {
        if (instance == null)
            instance = new Identity();
        return instance;
    }

    private Identity() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (!store.containsAlias(ALIAS)) {
            KeyPairGenerator generator =
                KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec
                    .Builder(ALIAS, KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                    .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1"))
                    // Conscrypt 已完成 TLS 消息摘要，交给密钥库的只是签名输入。
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
                    .setCertificateSubject(new X500Principal("CN=DeskBaton Controller"))
                    .build());
            generator.generateKeyPair();
        }
        key = (PrivateKey) store.getKey(ALIAS, null);
        cert = (X509Certificate) store.getCertificate(ALIAS);
        fingerprint = Wire.hash(cert.getEncoded());
    }

    @Override
    public String[] getClientAliases(String type, Principal[] issuers) {
        return "EC".equalsIgnoreCase(type) ? new String[] {ALIAS} : null;
    }
    @Override
    public String chooseClientAlias(String[] types, Principal[] issuers, Socket s) {
        for (String type : types)
            if ("EC".equalsIgnoreCase(type))
                return ALIAS;
        return null;
    }
    @Override
    public PrivateKey getPrivateKey(String alias) {
        return ALIAS.equals(alias) ? key : null;
    }
    @Override
    public X509Certificate[] getCertificateChain(String alias) {
        return ALIAS.equals(alias) ? new X509Certificate[] {cert} : null;
    }
    @Override
    public String[] getServerAliases(String type, Principal[] issuers) {
        return null;
    }
    @Override
    public String chooseServerAlias(String type, Principal[] issuers, Socket socket) {
        return null;
    }

    SSLSocket connect(Socket raw, String pin, boolean pairing) throws Exception {
        if (pin.isEmpty() && !pairing)
            throw new CertificateException("没有保存电脑指纹");
        X509TrustManager trust = new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String type) throws CertificateException {
                throw new CertificateException("手机不接受入站连接");
            }
            @Override
            public void checkServerTrusted(X509Certificate[] chain, String type) throws CertificateException {
                if (chain == null || chain.length == 0)
                    throw new CertificateException("电脑没有提供证书");
                String presented = Wire.hex(Wire.hash(chain[0].getEncoded()));
                if (!pin.isEmpty() && !pin.equals(presented))
                    throw new CertificateException("电脑身份已变化");
                // 手动输入地址进行首次配对时，双方仍须核对由 TLS 证书和随机数计算的配对码。
                try {
                    chain[0].checkValidity();
                    chain[0].verify(chain[0].getPublicKey());
                } catch (Exception e) {
                    throw new CertificateException("电脑身份证书无效", e);
                }
            }
            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        };
        SSLContext context = SSLContext.getInstance("TLSv1.3");
        context.init(new KeyManager[] {this}, new TrustManager[] {trust}, null);
        SSLSocket socket =
            (SSLSocket) context.getSocketFactory().createSocket(raw, "deskbaton", raw.getPort(), true);
        socket.setEnabledProtocols(new String[] {"TLSv1.3"});
        socket.startHandshake();
        return socket;
    }
}
