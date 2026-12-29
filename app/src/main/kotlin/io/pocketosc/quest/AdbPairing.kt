package io.pocketosc.quest

import io.github.rhythmache.spake2.Spake2Ctx
import io.github.rhythmache.spake2.Spake2Role
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal fun validPairingCode(value: String) = value.length == 6 && value.all { it in '0'..'9' }

internal fun validAdbGuid(value: String) = value.length in 1..63 && value.all { it in '!'..'~' }

internal class PairingRejected : IOException()

/** AOSP packages/modules/adb/pairing_connection v1. The code never goes on the wire.
 * The TLS exporter binds this one SPAKE2 exchange to its own connection. */
internal object AdbPairing {
    private const val PEER_SIZE = 8192
    private const val SPAKE = 0
    private const val PEER = 1
    private const val GUID = 1
    private val client = "adb pair client\u0000".toByteArray()
    private val server = "adb pair server\u0000".toByteArray()

    fun exchange(input: InputStream, output: OutputStream, code: ByteArray, exporter: ByteArray,
                 publicKey: ByteArray): String {
        require(code.size == 6 && code.all { it.toInt() in 48..57 } && exporter.size == 64)
        require(publicKey.size in 1 until PEER_SIZE && publicKey.last() == 0.toByte())
        val channel = DataInputStream(input)
        val sink = DataOutputStream(output)
        fun swap(type: Int, payload: ByteArray): ByteArray {
            sink.writeByte(1)
            sink.writeByte(type)
            sink.writeInt(payload.size)
            sink.write(payload)
            sink.flush()
            if (channel.readUnsignedByte() != 1 || channel.readUnsignedByte() != type ||
                channel.readInt() != payload.size) throw IOException("Unexpected ADB pairing frame")
            return ByteArray(payload.size).also { channel.readFully(it) }
        }

        val spake = Spake2Ctx(Spake2Role.ALICE, client, server)
        val password = code + exporter
        val message = try { spake.generateMessage(password) } finally { password.fill(0) }
        val shared = spake.processMessage(swap(SPAKE, message))
        val key = try { pairingKey(shared) } finally { shared.fill(0) }
        // ADB exchanges exactly one fixed-size peer record per direction, at sequence 0.
        fun record(mode: Int, data: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
            init(mode, key, GCMParameterSpec(128, ByteArray(12)))
            doFinal(data)
        }
        val local = ByteArray(PEER_SIZE) // type 0 = ADB_RSA_PUB_KEY
        publicKey.copyInto(local, 1)
        val incoming = swap(PEER, record(Cipher.ENCRYPT_MODE, local))
        val peer = try { record(Cipher.DECRYPT_MODE, incoming) }
            catch (_: java.security.GeneralSecurityException) { throw PairingRejected() }
        if (peer.size != PEER_SIZE || peer[0].toInt() != GUID) throw PairingRejected()
        val end = peer.indexOf(0)
        if (end !in 2..64) throw PairingRejected()
        return String(peer, 1, end - 1, Charsets.US_ASCII).takeIf(::validAdbGuid) ?: throw PairingRejected()
    }

    // RFC 5869 HKDF-SHA256, empty salt and one expansion block as in AOSP pairing_auth.
    private fun pairingKey(shared: ByteArray): SecretKeySpec {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(ByteArray(mac.macLength), mac.algorithm))
        val prk = mac.doFinal(shared)
        try { mac.init(SecretKeySpec(prk, mac.algorithm)) } finally { prk.fill(0) }
        val block = mac.doFinal("adb pairing_auth aes-128-gcm key\u0001".toByteArray())
        return try { SecretKeySpec(block, 0, 16, "AES") } finally { block.fill(0) }
    }
}
