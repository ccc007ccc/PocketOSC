package io.pocketosc.quest

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import com.tananaev.adblib.AdbBase64
import com.tananaev.adblib.AdbConnection
import com.tananaev.adblib.AdbCrypto
import io.pocketosc.network.localEndpoint
import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

// No user-supplied text reaches the shell. One stream for the lifetime of the session.
internal const val SAMPLE_COMMAND = """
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
private fun adbKey(context: Context): AdbCrypto = synchronized(adbKeyLock) {
    val encode = AdbBase64 { Base64.encodeToString(it, Base64.NO_WRAP) }
    val privateKey = File(context.noBackupFilesDir, "adbkey")
    val publicKey = File(context.noBackupFilesDir, "adbkey.pub")
    if (privateKey.exists() && publicKey.exists()) AdbCrypto.loadAdbKeyPair(encode, privateKey, publicKey)
    else AdbCrypto.generateAdbKeyPair(encode).also { it.saveAdbKeyPair(privateKey, publicKey) }
}

internal class QuestMonitor(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val onConnectionChanged: () -> Unit
) {
    var host by mutableStateOf(prefs.getString("quest", "").orEmpty())
    var port by mutableStateOf(prefs.getString("adbPort", "5555").orEmpty())
    var running by mutableStateOf(false)
        private set
    var reading by mutableStateOf<Reading?>(null)
        private set
    var error by mutableStateOf("")
    var retry by mutableIntStateOf(0)
        private set
    private var streamJob: Job? = null
    @get:androidx.annotation.VisibleForTesting
    var socket: Socket? = null
        private set
    private var sampledAt = 0L
    private var samples by mutableIntStateOf(0)
    val ready get() = samples >= 2 && reading != null

    @get:androidx.annotation.VisibleForTesting
    val sampleCount get() = samples

    val fresh get() = ready && SystemClock.elapsedRealtime() - sampledAt <= 2500

    fun save() {
        prefs.edit {
            putString("quest", host)
            putString("adbPort", port)
        }
    }

    fun start() {
        if (running) return
        val endpoint = try { localEndpoint(host, port) } catch (_: IllegalArgumentException) {
            error = "请填写 Quest 的局域网 IPv4 和有效的 ADB 端口。"
            return
        }
        save()
        error = ""
        running = true
        onConnectionChanged()
        if (!running) return
        streamJob = scope.launch {
            val delays = longArrayOf(1500, 4000, 10000)
            while (isActive) {
                val tcp = Socket()
                socket = tcp
                try {
                    withContext(Dispatchers.IO) { collect(tcp, endpoint) }
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    if (socket !== tcp) break
                    // Only retry a previously live stream. Do not loop on an invalid host or first authorization.
                    val connected = ready || retry > 0
                    if (!connected || retry >= delays.size) {
                        stop()
                        error = if (connected) "重连失败，请检查头显、Wi-Fi 和手机后台耗电设置。"
                            else "连接失败。请检查 IP、网络 ADB 端口，并在头显内允许调试。"
                        break
                    }
                    socket = null
                    samples = 0
                    reading = null
                    retry++
                    onConnectionChanged()
                    delay(delays[retry - 1])
                }
            }
        }
    }

    private suspend fun collect(tcp: Socket, endpoint: InetSocketAddress) {
        tcp.use {
            val key = adbKey(context)
            currentCoroutineContext().ensureActive()
            tcp.connect(endpoint, 5000)
            tcp.soTimeout = 35000
            AdbConnection.create(tcp, key).use { connection ->
                check(runInterruptible { connection.connect(30, TimeUnit.SECONDS, false) })
                tcp.soTimeout = 5000
                val parser = SampleParser()
                val buffer = StringBuilder()
                (withTimeoutOrNull(6000) { runInterruptible { connection.open("shell:" + SAMPLE_COMMAND.trimIndent()) } }
                    ?: error("ADB shell timed out")).use { stream ->
                    while (currentCoroutineContext().isActive) {
                        val block = withTimeoutOrNull(6000) {
                            while (buffer.indexOf("\nEND\n") < 0) {
                                buffer.append(runInterruptible { stream.read() }.toString(Charsets.UTF_8).replace("\r", ""))
                                check(buffer.length <= 8192)
                            }
                            val end = buffer.indexOf("\nEND\n")
                            buffer.substring(0, end).also { buffer.delete(0, end + 5) }
                        } ?: error("Sample timed out")
                        val sample = parser.parse(block)
                        withContext(Dispatchers.Main.immediate) {
                            if (socket === tcp) {
                                samples++
                                reading = sample
                                sampledAt = SystemClock.elapsedRealtime()
                                if (ready && retry > 0) {
                                    retry = 0
                                    onConnectionChanged()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun stop() {
        streamJob?.cancel()
        streamJob = null
        runCatching { socket?.close() }
        socket = null
        running = false
        retry = 0
        samples = 0
        reading = null
        error = ""
        onConnectionChanged()
    }
}
