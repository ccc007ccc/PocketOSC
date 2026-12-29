package io.pocketosc.sharing

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.conscrypt.Conscrypt
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Principal
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

/** Each endpoint proves possession of its own key over TLS 1.3. The selected
 * DNS-SD record also binds a discovered address to its advertised certificate.
 * The LAN itself is trusted. A discovery record is not a user identity. */
internal object ModelTls {
    private const val MAGIC = 0x504d4c02
    private const val ALIAS = "io.pocketosc.model-sharing.v2"
    private val provider by lazy { Conscrypt.newProvider() }
    private fun context() = SSLContext.getInstance("TLS", provider)

    internal class Identity(val keys: X509ExtendedKeyManager, val certificate: ByteArray) {
        val fingerprint = fingerprint(certificate)
    }

    private fun fingerprint(certificate: ByteArray) =
        Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(certificate))

    @Synchronized fun identity(profile: String): Identity {
        val alias = "$ALIAS.$profile"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        createKey(alias)
        val entry = store.getEntry(alias, null) as KeyStore.PrivateKeyEntry
        val certificate = entry.certificate as X509Certificate
        return Identity(DeviceKeys(entry, certificate), certificate.encoded)
    }

    private fun createKey(alias: String) {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            .setCertificateSubject(X500Principal("CN=PocketOSC Models"))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec)
        }.generateKeyPair()
    }

    private class DeviceKeys(private val entry: KeyStore.PrivateKeyEntry, private val cert: X509Certificate) :
        X509ExtendedKeyManager() {
        override fun getPrivateKey(alias: String?) = entry.privateKey.takeIf { alias == ALIAS }
        override fun getCertificateChain(alias: String?) = if (alias == ALIAS) arrayOf(cert) else null
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?) =
            if (type == "EC") arrayOf(ALIAS) else null
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) =
            ALIAS.takeIf { type == "EC" }
        override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            chooseServerAlias(type, issuers, null)
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = getServerAliases(type, issuers)
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
            ALIAS.takeIf { types?.contains("EC") == true }
        override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            ALIAS.takeIf { types?.contains("EC") == true }
    }

    private fun bootstrap(encoded: ByteArray, local: Identity): SSLContext {
        val cert = CertificateFactory.getInstance("X.509")
            .generateCertificate(encoded.inputStream()) as X509Certificate
        require(cert.encoded.contentEquals(encoded) && cert.subjectX500Principal == cert.issuerX500Principal)
        cert.checkValidity()
        cert.verify(cert.publicKey)
        val anchors = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null)
            setCertificateEntry("sharing", cert)
        }
        val factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        factory.init(anchors)
        return context().apply { init(arrayOf(local.keys), factory.trustManagers, null) }
    }

    /** The caller owns the underlying socket and its cancellation deadline. */
    fun open(raw: Socket, local: Identity, hosting: Boolean, expectedFingerprint: String? = null): SSLSocket {
        raw.tcpNoDelay = true
        raw.soTimeout = 8_000
        val input = DataInputStream(raw.getInputStream())
        val output = DataOutputStream(raw.getOutputStream())
        if (hosting) require(input.readInt() == MAGIC)
        output.writeInt(MAGIC)
        output.writeInt(local.certificate.size)
        output.write(local.certificate)
        output.flush()
        if (!hosting) require(input.readInt() == MAGIC)
        val size = input.readInt()
        require(size in 128..4096)
        val certificate = ByteArray(size).also(input::readFully)
        if (expectedFingerprint != null) require(fingerprint(certificate) == expectedFingerprint)
        val context = bootstrap(certificate, local)
        val tls = context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
        try {
            tls.useClientMode = !hosting
            if (hosting) tls.needClientAuth = true
            tls.enabledProtocols = arrayOf("TLSv1.3")
            tls.startHandshake()
            val peer = tls.session.peerCertificates.single()
            require(peer.encoded.contentEquals(certificate))
            return tls
        } catch (failure: Throwable) {
            runCatching { tls.close() }
            throw failure
        }
    }

    fun offer(tls: SSLSocket, models: ModelOffer) {
        with(DataOutputStream(tls.outputStream)) {
            for (label in listOf(models.speech, models.text)) {
                val bytes = label.encodeToByteArray()
                writeShort(bytes.size)
                write(bytes)
            }
            flush()
        }
    }

    fun offered(tls: SSLSocket): ModelOffer {
        val input = DataInputStream(tls.inputStream)
        fun field(): String {
            val length = input.readUnsignedShort()
            require(length <= 384)
            return ByteArray(length).also { input.readFully(it) }.decodeToString(throwOnInvalidSequence = true)
        }
        return ModelOffer(field(), field())
    }
}
