package io.pocketosc.quest

import android.annotation.SuppressLint
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.tananaev.adblib.AdbCrypto
import org.conscrypt.Conscrypt
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedKeyManager
import javax.net.ssl.X509TrustManager
import javax.security.auth.x500.X500Principal

/** The device authorizes this app's public key. Keep the wireless key non-exportable
 * and independent of previous TCP authorizations, which still use the original files. */
internal object AdbTls {
    internal const val ALIAS = "io.pocketosc.wireless-adb.v1"
    private val provider by lazy { Conscrypt.newProvider() }

    private val identity by lazy {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!store.containsAlias(ALIAS)) {
            val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setKeySize(2048)
                .setCertificateSubject(X500Principal("CN=PocketOSC"))
                // Conscrypt prepares the TLS 1.3 RSA-PSS signature block before handing
                // it to Android Keystore. Only this ADB signing key serves that callback.
                .setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PSS, KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore").apply {
                initialize(spec)
            }.generateKeyPair()
        }
        val entry = store.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        ClientIdentity(entry.privateKey, entry.certificate as X509Certificate)
    }

    fun pair(socket: Socket, code: ByteArray): String = connect(socket).use { tls ->
        val exported = checkNotNull(Conscrypt.exportKeyingMaterial(tls, "adb-label\u0000", null, 64))
        try {
            AdbPairing.exchange(tls.inputStream, tls.outputStream, code, exported, identity.adbPublicKey())
        } finally { exported.fill(0) }
    }

    fun connect(socket: Socket): SSLSocket {
        // Scope the TLS provider and trust policy to this one ADB socket, including on Android 9–11.
        val context = SSLContext.getInstance("TLS", provider)
        context.init(arrayOf(identity), arrayOf(DeviceCertificate), null)
        val tls = context.socketFactory.createSocket(socket, socket.inetAddress.hostAddress, socket.port, true) as SSLSocket
        tls.enabledProtocols = arrayOf("TLSv1.3")
        tls.startHandshake()
        return tls
    }

    // Pairing and adbd generate separate self-signed certificates with no shared CA.
    // Only the ADB socket above uses this policy. The code authenticates pairing;
    // a valid self-signature alone cannot identify a device on the LAN.
    @SuppressLint("CustomX509TrustManager")
    private object DeviceCertificate : X509TrustManager {
        private const val SERVER_AUTH = "1.3.6.1.5.5.7.3.1"
        private const val ANY_USAGE = "2.5.29.37.0"

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("Client certificates not accepted")
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val cert = chain.singleOrNull() ?: throw CertificateException("Expected a device certificate")
            if (cert.issuerX500Principal != cert.subjectX500Principal) throw CertificateException("Unexpected issuer")
            cert.checkValidity()
            if (cert.hasUnsupportedCriticalExtension()) throw CertificateException("Unknown critical extension")

            // TLS 1.3 requires digitalSignature when keyUsage is present. AOSP's
            // self-signed ADB certificate also sets CA:TRUE and has no extendedKeyUsage.
            val usage = cert.keyUsage
            if (usage != null && usage.firstOrNull() != true) throw CertificateException("Signing not permitted")
            val purposes = cert.extendedKeyUsage
            if (purposes != null && SERVER_AUTH !in purposes && ANY_USAGE !in purposes) {
                throw CertificateException("Server authentication not permitted")
            }
            try {
                cert.verify(cert.publicKey)
            } catch (e: GeneralSecurityException) {
                throw CertificateException("Invalid device certificate signature", e)
            }
        }
    }

    // adbd lists authorized key fingerprints as acceptable issuers rather than X.509 CA names.
    private class ClientIdentity(private val key: PrivateKey, private val cert: X509Certificate) : X509ExtendedKeyManager() {
        fun adbPublicKey(): ByteArray {
            val adb = AdbCrypto.loadAdbKeyPair({ Base64.getEncoder().encodeToString(it) }, KeyPair(cert.publicKey, key))
            val encoded = adb.adbPublicKeyPayload.toString(Charsets.US_ASCII).substringBefore(' ')
            return (encoded + " PocketOSC@Android\u0000").toByteArray(Charsets.US_ASCII)
        }

        override fun getPrivateKey(alias: String?) = key.takeIf { alias == ALIAS }
        override fun getCertificateChain(alias: String?) = if (alias == ALIAS) arrayOf(cert) else null
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) =
            if (type == "RSA") arrayOf(ALIAS) else null
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
            ALIAS.takeIf { types?.contains("RSA") == true }
        override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            chooseClientAlias(types, issuers, null)
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }
}
