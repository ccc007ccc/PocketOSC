package io.pocketosc.sharing

import io.pocketosc.network.DeviceTls
import org.conscrypt.Conscrypt
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager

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

    fun identity(profile: String): Identity {
        val device = DeviceTls.identity("$ALIAS.$profile", "CN=PocketOSC Models", rotate = true)
        return Identity(device.keys, device.certificate)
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
