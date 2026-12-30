package io.pocketosc.network

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.net.Socket
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.Principal
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import javax.net.ssl.SSLEngine
import javax.net.ssl.X509ExtendedKeyManager
import javax.security.auth.x500.X500Principal

/** Limit a TLS context to one named Android Keystore entry, even when several services run. */
internal object DeviceTls {
    class Identity(val keys: X509ExtendedKeyManager, val certificate: ByteArray)

    @Synchronized fun identity(alias: String, subject: String, rotate: Boolean): Identity {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (rotate || !store.containsAlias(alias)) createKey(alias, subject)
        val entry = store.getEntry(alias, null) as KeyStore.PrivateKeyEntry
        val certificate = entry.certificate as X509Certificate
        return Identity(DeviceKeys(alias, entry, certificate), certificate.encoded)
    }

    private fun createKey(alias: String, subject: String) {
        val spec = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_NONE)
            .setCertificateSubject(X500Principal(subject))
            .build()
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(spec)
        }.generateKeyPair()
    }

    private class DeviceKeys(
        private val name: String, private val entry: KeyStore.PrivateKeyEntry, private val cert: X509Certificate
    ) :
        X509ExtendedKeyManager() {
        override fun getPrivateKey(alias: String?) = entry.privateKey.takeIf { alias == name }
        override fun getCertificateChain(alias: String?) = if (alias == name) arrayOf(cert) else null
        override fun getServerAliases(type: String?, issuers: Array<out Principal>?) =
            if (type == "EC") arrayOf(name) else null
        override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) =
            name.takeIf { type == "EC" }
        override fun chooseEngineServerAlias(type: String?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            chooseServerAlias(type, issuers, null)
        override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = getServerAliases(type, issuers)
        override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
            name.takeIf { types?.contains("EC") == true }
        override fun chooseEngineClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, engine: SSLEngine?) =
            name.takeIf { types?.contains("EC") == true }
    }
}
