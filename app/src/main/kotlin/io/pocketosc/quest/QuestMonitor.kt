package io.pocketosc.quest

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import io.pocketosc.network.bindLan
import io.pocketosc.network.localEndpoint
import io.pocketosc.network.localEndpointOrNull
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.*

internal class QuestMonitor(
    private val context: Context,
    private val prefs: SharedPreferences,
    private val scope: CoroutineScope,
    private val onConnectionChanged: () -> Unit
) {
    var host by mutableStateOf(prefs.getString("quest", "").orEmpty())
        private set
    var port by mutableStateOf(prefs.getString("adbPort", "5555").orEmpty())
        private set
    var running by mutableStateOf(false)
        private set
    var reading by mutableStateOf<Reading?>(null)
        private set
    var error by mutableStateOf("")
        private set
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

    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val wireless = WirelessDevices(prefs.getString("wirelessDevices", null))
    val setup = AdbSetup(context, scope, ::paired, ::connect)
    var encrypted by mutableStateOf(false)
        private set
    var connectionId = 0L
        private set

    fun known(device: AdbDevice) = wireless.known(device)

    fun save() {
        prefs.edit {
            putString("quest", host)
            putString("adbPort", port)
            putString("wirelessDevices", wireless.encode())
        }
    }

    fun editAddress(host: String = this.host, port: String = this.port) {
        if (running || setup.active) return
        connectionId++
        this.host = host
        this.port = port
        error = ""
    }

    private fun paired(device: WirelessDevice) {
        connectionId++
        host = device.host
        port = ""
        error = ""
        wireless.remember(device)
        save()
    }

    fun start() = connect(host, port)

    fun connect(device: AdbDevice) {
        require(device.service != AdbService.PAIR)
        connect(device.host, device.port.toString(), device)
    }

    fun connect(host: String, port: String) = connect(host, port, null)

    private fun connect(host: String, port: String, device: AdbDevice?) {
        if (running || setup.busy) return
        val endpoint = localEndpointOrNull(host, port)
        if (endpoint == null) {
            error = "请填写 Quest 的局域网 IPv4 和有效的 ADB 端口。"
            return
        }
        val address = endpoint.address.hostAddress!!
        val number = endpoint.port.toString()
        val remembered = wireless.target(address, endpoint.port, device)
        val guid = remembered?.guid
        setup.close()
        connectionId++
        this.host = address
        this.port = number
        save()
        error = ""
        running = true
        encrypted = remembered != null
        onConnectionChanged()
        if (!running) return
        streamJob = scope.launch {
            val delays = longArrayOf(1500, 4000, 10000)
            var target: InetSocketAddress = endpoint
            var network = device?.network
            while (isActive) {
                if (guid != null && (retry > 0 || device == null && remembered.port != null)) {
                    // adbd can change its TLS listener after wireless debugging restarts.
                    val updated = AdbDiscovery(context, this, listOf(AdbService.TLS)).lookup(guid, address, network)
                    if (updated != null) {
                        target = localEndpoint(updated.host, updated.port.toString())
                        network = updated.network
                    }
                }
                val tcp = Socket()
                socket = tcp
                try {
                    collect(tcp, target, network, encrypted, guid)
                    break
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    if (socket !== tcp) break
                    // Only retry a previously live stream. Do not loop on an invalid host or first authorization.
                    val connected = ready || retry > 0
                    if (!connected || retry >= delays.size) {
                        val wireless = encrypted || failure is WirelessAuthorizationFailed
                        stop()
                        error = when {
                            connected -> "重连失败，请检查头显、Wi-Fi 和手机后台耗电设置。"
                            wireless -> "无线调试连接失败。请重新查找设备或核对连接端口。若设备已取消授权，请重新配对。"
                            else -> "连接失败。请检查 IP、网络 ADB 端口，并在头显内允许调试。"
                        }
                        break
                    }
                    socket = null
                    samples = 0
                    reading = null
                    val backoff = delays[retry++]
                    onConnectionChanged()
                    delay(backoff)
                }
            }
        }
    }

    private suspend fun collect(tcp: Socket, endpoint: InetSocketAddress, network: Network?,
                                secure: Boolean, guid: String?) = coroutineScope {
        // SO_TIMEOUT covers idle reads. Also close a stalled handshake or incomplete sample
        // when a peer trickles bytes without completing a record.
        var deadline = SystemClock.elapsedRealtime() + 42_000
        val timer = launch {
            while (isActive) {
                val left = deadline - SystemClock.elapsedRealtime()
                if (left <= 0) { runCatching { tcp.close() }; break }
                delay(minOf(left, 1_000))
            }
        }
        try {
            withContext(Dispatchers.IO) {
                tcp.use {
                    connectivity.bindLan(network, endpoint.address as Inet4Address) { it.bindSocket(tcp) }
                    tcp.connect(endpoint, 5000)
                    AdbStream(tcp).monitor(secure, { legacyAdbKey(context) }, connected = { tls ->
                        withContext(Dispatchers.Main.immediate) {
                            if (socket === tcp) {
                                encrypted = tls
                                port = endpoint.port.toString()
                                if (tls) wireless.remember(WirelessDevice(host, endpoint.port, guid))
                                save()
                                deadline = SystemClock.elapsedRealtime() + 6000
                            }
                        }
                    }) { sample ->
                        withContext(Dispatchers.Main.immediate) {
                            if (socket === tcp) {
                                samples++
                                reading = sample
                                sampledAt = SystemClock.elapsedRealtime()
                                deadline = sampledAt + 6000
                                if (ready && retry > 0) {
                                    retry = 0
                                    onConnectionChanged()
                                }
                            }
                        }
                    }
                }
            }
        } finally { timer.cancel() }
    }

    fun stop() {
        setup.close()
        streamJob?.cancel()
        streamJob = null
        runCatching { socket?.close() }
        socket = null
        running = false
        encrypted = false
        retry = 0
        samples = 0
        reading = null
        error = ""
        onConnectionChanged()
    }
}
