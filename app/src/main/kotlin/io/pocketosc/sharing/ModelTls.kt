package io.pocketosc.sharing

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.conscrypt.Conscrypt
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.Socket
import java.nio.ByteBuffer
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** A temporary public certificate bootstraps TLS. Identity is confirmed separately:
 * both screens must compare the TLS exporter for this exact live connection.
 * No trust override, reusable credential or authorization survives disconnection. */
internal object ModelTls {
    private const val MAGIC = 0x504d4c01 // PML, protocol v1
    private const val ALIAS = "io.pocketosc.model-sharing.v1"
    private val provider by lazy { Conscrypt.newProvider() }
    private fun context() = SSLContext.getInstance("TLS", provider)

    internal class Host(val ssl: SSLContext, val certificate: ByteArray)

    fun host(): Host {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val spec = KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            .setCertificateSubject(X500Principal("CN=PocketOSC Models"))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec)
        }.generateKeyPair()
        val entry = store.getEntry(ALIAS, null) as KeyStore.PrivateKeyEntry
        val certificate = entry.certificate as X509Certificate
        val ssl = context()
        ssl.init(arrayOf(ServerIdentity(entry, certificate)), null, null)
        return Host(ssl, certificate.encoded)
    }

    private class ServerIdentity(private val entry: KeyStore.PrivateKeyEntry, private val cert: X509Certificate) :
        X509ExtendedKeyManager() {
        override fun getPrivateKey(alias: String?) = entry.privateKey.takeIf { alias == ALIAS }
        override fun getCertificateChain(alias: String?) = if (alias == ALIAS) arrayOf(cert) else null
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?) =
            if (type == "EC") arrayOf(ALIAS) else null
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) =
            ALIAS.takeIf { type == "EC" }
        override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            chooseServerAlias(type, issuers, null)
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?): Array<String>? = null
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?): String? = null
    }

    private fun bootstrap(encoded: ByteArray): SSLContext {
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
        return context().apply { init(null, factory.trustManagers, null) }
    }

    /** The caller owns the underlying socket and its cancellation deadline. */
    suspend fun open(raw: Socket, host: Host?, confirm: suspend (String) -> Boolean): SSLSocket {
        raw.tcpNoDelay = true
        raw.soTimeout = 8_000
        val input = DataInputStream(raw.getInputStream())
        val output = DataOutputStream(raw.getOutputStream())
        val certificate = if (host != null) {
            require(input.readInt() == MAGIC)
            output.writeInt(MAGIC)
            output.writeInt(host.certificate.size)
            output.write(host.certificate)
            output.flush()
            host.certificate
        } else {
            output.writeInt(MAGIC)
            output.flush()
            require(input.readInt() == MAGIC)
            val size = input.readInt()
            require(size in 128..4096)
            ByteArray(size).also { input.readFully(it) }
        }
        val context = host?.ssl ?: bootstrap(certificate)
        val tls = context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
        try {
            tls.useClientMode = host == null
            tls.enabledProtocols = arrayOf("TLSv1.3")
            tls.startHandshake()
            if (host == null) require(tls.session.peerCertificates.single().encoded.contentEquals(certificate))
            val binding = checkNotNull(Conscrypt.exportKeyingMaterial(tls, "EXPORTER-PocketOSC-Models-v1", null, 4))
            val code = ((ByteBuffer.wrap(binding).int ushr 1) % 1_000_000).toString().padStart(6, '0')
            binding.fill(0)
            tls.soTimeout = 65_000
            // Watch the other screen while the prompt is visible. A peer that cancels
            // must dismiss this prompt too, even when we have not answered yet.
            val accepted = withTimeoutOrNull(60_000) {
                val remote = async {
                    if (tls.inputStream.read() != 1) throw SharedModelFailure()
                }
                try {
                    if (!confirm(code)) throw SharedModelFailure()
                    tls.outputStream.write(1)
                    tls.outputStream.flush()
                    remote.await()
                    true
                } finally {
                    // A blocking read must finish before the timeout scope can return.
                    if (!remote.isCompleted) runCatching { raw.close() }
                }
            }
            if (accepted != true) throw SharedModelFailure()
            tls.soTimeout = 8_000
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
