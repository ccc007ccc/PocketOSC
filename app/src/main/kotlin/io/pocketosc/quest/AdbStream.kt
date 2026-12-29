package io.pocketosc.quest

import android.content.Context
import android.util.Base64
import com.tananaev.adblib.AdbBase64
import com.tananaev.adblib.AdbCrypto
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// No user-supplied text reaches the shell. One stream for the lifetime of the session.
private const val SAMPLE_COMMAND = """
    echo model=$(getprop ro.product.model)
    echo soc=$(getprop ro.soc.model)
    echo renderer=$(cat /sys/class/kgsl/kgsl-3d0/gpu_model 2>/dev/null)
    echo android=$(getprop ro.build.version.release)
    echo cores=$(grep -c '^cpu[0-9]' /proc/stat)
    while true; do
        echo cpu=$(head -1 /proc/stat)
        awk '/^Mem(Total|Available):/ {print substr($1,1,length($1)-1) "=" $2}' /proc/meminfo
        echo gpu=$(cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>/dev/null)
        echo END
        sleep 1
    done
"""

private val adbKeyLock = Any()
internal fun legacyAdbKey(context: Context): AdbCrypto = synchronized(adbKeyLock) {
    val encode = AdbBase64 { Base64.encodeToString(it, Base64.NO_WRAP) }
    val privateKey = File(context.noBackupFilesDir, "adbkey")
    val publicKey = File(context.noBackupFilesDir, "adbkey.pub")
    if (privateKey.exists() && publicKey.exists()) AdbCrypto.loadAdbKeyPair(encode, privateKey, publicKey)
    else AdbCrypto.generateAdbKeyPair(encode).also { it.saveAdbKeyPair(privateKey, publicKey) }
}

internal class WirelessAuthorizationFailed : IOException()

/** Single, read-only shell stream. adblib supplies the existing key format and AUTH signatures,
 * but its reader cannot hand the live socket over to TLS when adbd replies with STLS. */
internal class AdbStream(private val tcp: Socket) {
    private var input = DataInputStream(tcp.getInputStream())
    private var output = tcp.getOutputStream()

    private class Packet(val command: Int, val arg0: Int, val arg1: Int, val data: ByteArray)

    private fun send(command: Int, arg0: Int, arg1: Int = 0, data: ByteArray = byteArrayOf()) {
        val packet = ByteBuffer.allocate(24 + data.size).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(command).putInt(arg0).putInt(arg1).putInt(data.size).putInt(checksum(data))
            .putInt(command.inv()).put(data)
        output.write(packet.array())
        output.flush()
    }

    // Never read ahead into the TLS handshake or allocate based on an unchecked length.
    private fun receive(): Packet {
        val header = ByteBuffer.wrap(ByteArray(24).also { input.readFully(it) }).order(ByteOrder.LITTLE_ENDIAN)
        val command = header.int
        val arg0 = header.int
        val arg1 = header.int
        val length = header.int
        val sum = header.int
        check(header.int == command.inv() && length in 0..MAX_DATA)
        val data = ByteArray(length).also { input.readFully(it) }
        check(sum == checksum(data))
        return Packet(command, arg0, arg1, data)
    }

    suspend fun monitor(requireTls: Boolean, legacyKey: () -> AdbCrypto,
                        connected: suspend (Boolean) -> Unit, sample: suspend (Reading) -> Unit) {
        tcp.tcpNoDelay = true
        tcp.soTimeout = 7_000
        // Use the original checksummed protocol. No multiplexing or shell-v2 framing is requested.
        send(CNXN, VERSION, MAX_DATA, "host::\u0000".toByteArray())
        val hello = receive()
        if (hello.command == STLS) {
            check(hello.arg0 == VERSION && hello.arg1 == 0 && hello.data.isEmpty())
            send(STLS, VERSION)
            val tls = try { AdbTls.connect(tcp) } catch (e: IOException) { throw WirelessAuthorizationFailed() }
            tls.use {
                input = DataInputStream(tls.inputStream)
                output = tls.outputStream
                val result = try { receive() } catch (e: IOException) { throw WirelessAuthorizationFailed() }
                if (result.command != CNXN) throw WirelessAuthorizationFailed()
                connected(true)
                tls.soTimeout = 5_000
                readSamples(sample)
            }
        } else {
            if (requireTls) throw WirelessAuthorizationFailed()
            var reply = hello
            if (reply.command == AUTH) {
                check(reply.arg0 == TOKEN && reply.data.size == 20)
                val key = legacyKey()
                send(AUTH, SIGNATURE, data = key.signAdbTokenPayload(reply.data))
                reply = receive()
                if (reply.command == AUTH) {
                    check(reply.arg0 == TOKEN && reply.data.size == 20)
                    tcp.soTimeout = 30_000 // Give the owner time to approve the first connection.
                    send(AUTH, PUBLIC_KEY, data = key.adbPublicKeyPayload)
                    reply = receive()
                }
            }
            check(reply.command == CNXN)
            connected(false)
            tcp.soTimeout = 5_000
            readSamples(sample)
        }
    }

    private suspend fun readSamples(sample: suspend (Reading) -> Unit) {
        currentCoroutineContext().ensureActive()
        send(OPEN, LOCAL, data = ("shell:" + SAMPLE_COMMAND.trimIndent() + "\u0000").toByteArray())
        val opened = receive()
        check(opened.command == OKAY && opened.arg1 == LOCAL && opened.arg0 != 0)
        val remote = opened.arg0
        val parser = SampleParser()
        val buffer = StringBuilder()
        while (true) {
            currentCoroutineContext().ensureActive()
            val packet = receive()
            check(packet.command == WRTE && packet.arg0 == remote && packet.arg1 == LOCAL && packet.data.isNotEmpty())
            send(OKAY, LOCAL, remote)
            buffer.append(packet.data.toString(Charsets.UTF_8).replace("\r", ""))
            check(buffer.length <= 8192)
            while (true) {
                val end = buffer.indexOf("\nEND\n")
                if (end < 0) break
                val block = buffer.substring(0, end)
                buffer.delete(0, end + 5)
                sample(parser.parse(block))
            }
        }
    }

    private companion object {
        const val CNXN = 0x4e584e43
        const val STLS = 0x534c5453
        const val AUTH = 0x48545541
        const val OPEN = 0x4e45504f
        const val OKAY = 0x59414b4f
        const val WRTE = 0x45545257
        const val TOKEN = 1
        const val SIGNATURE = 2
        const val PUBLIC_KEY = 3
        const val VERSION = 0x01000000
        const val MAX_DATA = 4096
        const val LOCAL = 1
        fun checksum(data: ByteArray) = data.sumOf { it.toInt() and 0xff }
    }
}
