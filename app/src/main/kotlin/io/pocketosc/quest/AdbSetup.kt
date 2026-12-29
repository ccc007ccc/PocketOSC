package io.pocketosc.quest

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.network.bindLan
import io.pocketosc.network.validPort
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import kotlinx.coroutines.*

internal enum class PairStage { IDLE, PAIRING, RESOLVING, NEED_PORT, REJECTED, FAILED }

/** The secure picker owns the temporary listener, code and discovery subscription.
 * Only the confirmed device ID and its normal connection endpoint leave this flow. */
internal class AdbSetup(
    context: Context, private val scope: CoroutineScope,
    private val paired: (WirelessDevice) -> Unit, private val onConnect: (AdbDevice) -> Unit,
) {
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val discovery = AdbDiscovery(context, scope)
    var active by mutableStateOf(false)
        private set
    var stage by mutableStateOf(PairStage.IDLE)
        private set
    val busy get() = stage == PairStage.PAIRING || stage == PairStage.RESOLVING
    private var job: Job? = null
    private var socket: Socket? = null
    private var waiting: AdbDevice? = null

    fun open() {
        active = true
        discovery.start()
    }

    fun canConnect(port: String) = stage == PairStage.NEED_PORT && validPort(port) &&
        waiting?.let { it.port != port.toInt() } == true

    fun connect(port: String) {
        val pairing = waiting ?: return
        if (!canConnect(port)) return
        onConnect(pairing.copy(service = AdbService.TLS, port = port.toInt()))
    }

    fun pair(target: InetSocketAddress, code: String, network: Network?) {
        if (!active || busy || stage == PairStage.NEED_PORT || !validPairingCode(code)) return
        val address = target.address as? Inet4Address ?: return
        require(address.isSiteLocalAddress || address.isLoopbackAddress)
        stage = PairStage.PAIRING
        val secret = code.toByteArray(Charsets.US_ASCII)
        val tcp = Socket()
        socket = tcp
        job = scope.launch {
            val timer = launch { delay(20_000); runCatching { tcp.close() } }
            val guid = try {
                withContext(Dispatchers.IO) {
                    tcp.use {
                        connectivity.bindLan(network, address) { it.bindSocket(tcp) }
                        tcp.connect(target, 5000)
                        tcp.soTimeout = 10_000
                        AdbTls.pair(tcp, secret)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (socket === tcp) stage = if (failure is PairingRejected) PairStage.REJECTED else PairStage.FAILED
                return@launch
            } finally {
                secret.fill(0)
                timer.cancel()
                if (socket === tcp) socket = null
            }
            ensureActive()
            val host = address.hostAddress!!
            paired(WirelessDevice(host, null, guid))
            stage = PairStage.RESOLVING
            val service = discovery.lookup(guid, host, network, target.port)
            if (service == null) {
                waiting = AdbDevice(AdbService.PAIR, guid, host, target.port, network)
                stage = PairStage.NEED_PORT
            } else {
                stage = PairStage.IDLE
                onConnect(service)
            }
        }
    }

    fun close() {
        job?.cancel()
        job = null
        runCatching { socket?.close() }
        socket = null
        waiting = null
        stage = PairStage.IDLE
        discovery.stop()
        active = false
    }
}
