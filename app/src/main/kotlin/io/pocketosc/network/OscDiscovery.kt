package io.pocketosc.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.RequiresApi
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.Inet4Address
import java.util.concurrent.Executor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Suppress("DEPRECATION") // NSD on API 28–32 doesn't identify the network.
internal fun ConnectivityManager?.ownsAddress(address: Inet4Address, network: Network?): Boolean {
    val manager = this ?: return false
    return try {
        val networks = if (network != null) arrayOf(network) else manager.allNetworks
        networks.any { link -> manager.getLinkProperties(link)?.linkAddresses?.any { it.address == address } == true }
    } catch (_: SecurityException) { false }
}

/** Discover local VRChat services and settle the candidate list before changing the default. */
internal class OscDiscovery(context: Context, private val scope: CoroutineScope, private val changed: () -> Unit) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executor { main.post(it) }
    private val browsers = mutableMapOf<OscService, NsdManager.DiscoveryListener>()
    private data class Key(val type: OscService, val name: String, val network: Network?)
    private class Record(val info: NsdServiceInfo) {
        var device: OscDevice? = null
        var stop: (() -> Unit)? = null
        var query: Job? = null
        var pending = true
        var revision = 0
    }
    private val records = mutableMapOf<Key, Record>()
    private var legacyResolving = false
    private val settle = Runnable { publish(false) }

    var devices by mutableStateOf(emptyList<OscDevice>())
        private set
    var searching by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var running = false
        private set

    fun start() {
        if (running || nsd == null) return
        running = true
        failed = false
        for (type in OscService.entries) {
            val listener = listener(type)
            browsers[type] = listener
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    val lan = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                        .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                        .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET).build()
                    nsd.discoverServices(type.type, NsdManager.PROTOCOL_DNS_SD, lan, executor, listener)
                } else nsd.discoverServices(type.type, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: RuntimeException) {
                browsers.remove(type)
            }
        }
        if (browsers.isEmpty()) browsingFailed() else publish(true)
    }

    fun stop() {
        if (!running) return
        running = false
        main.removeCallbacks(settle)
        val listeners = browsers.values.toList()
        browsers.clear()
        for (listener in listeners) closeSafely { nsd?.stopServiceDiscovery(listener) }
        val previous = records.values.toList()
        records.clear()
        for (record in previous) release(record)
        devices = emptyList()
        searching = false
        failed = false
        changed()
    }

    private fun browsingFailed() {
        stop()
        failed = true
    }

    private fun listener(type: OscService) = object : NsdManager.DiscoveryListener {
        private fun current(action: () -> Unit) = main.post { if (browsers[type] === this) action() }
        private fun key(info: NsdServiceInfo) = Key(type, info.serviceName,
            if (Build.VERSION.SDK_INT >= 33) info.network else null)

        override fun onDiscoveryStarted(serviceType: String) = Unit
        override fun onDiscoveryStopped(serviceType: String) = Unit
        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            current {
                browsers.remove(type)
                if (browsers.isEmpty()) browsingFailed()
            }
        }
        override fun onServiceFound(info: NsdServiceInfo) {
            current {
                val key = key(info)
                if (!isVrChatService(key.name) || key in records || records.size >= 32) return@current
                val record = Record(info)
                records[key] = record
                publish(true)
                if (Build.VERSION.SDK_INT >= 34) watch(key, record) else resolveNext()
            }
        }
        override fun onServiceLost(info: NsdServiceInfo) {
            current {
                records.remove(key(info))?.let { record ->
                    release(record)
                    publish(true)
                }
            }
        }
    }

    @RequiresApi(34)
    private fun watch(key: Key, record: Record) {
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                record.stop = null
                resolved(key, record, null)
            }
            override fun onServiceInfoCallbackUnregistered() = Unit
            override fun onServiceLost() { resolved(key, record, null) }
            override fun onServiceUpdated(info: NsdServiceInfo) { resolved(key, record, info) }
        }
        try {
            nsd!!.registerServiceInfoCallback(record.info, executor, callback)
            record.stop = { nsd.unregisterServiceInfoCallback(callback) }
        } catch (_: RuntimeException) { resolved(key, record, null) }
    }

    // Older Android versions can resolve only one service at a time.
    @Suppress("DEPRECATION")
    private fun resolveNext() {
        if (legacyResolving || !running) return
        val (key, record) = records.entries.firstOrNull { it.value.pending } ?: return
        legacyResolving = true
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) = complete(null)
            override fun onServiceResolved(info: NsdServiceInfo) = complete(info)
            private fun complete(info: NsdServiceInfo?) {
                main.post {
                    legacyResolving = false
                    resolved(key, record, info)
                    resolveNext()
                }
            }
        }
        try { nsd!!.resolveService(record.info, listener) }
        catch (_: RuntimeException) { listener.onResolveFailed(record.info, NsdManager.FAILURE_INTERNAL_ERROR) }
    }

    @Suppress("DEPRECATION")
    private fun resolved(key: Key, record: Record, info: NsdServiceInfo?) {
        if (records[key] !== record) return
        record.pending = false
        record.query?.cancel()
        val revision = ++record.revision
        val address = (if (info == null) emptyList() else if (Build.VERSION.SDK_INT >= 34) info.hostAddresses
            else listOfNotNull(info.host)).filterIsInstance<Inet4Address>().firstOrNull { it.isSiteLocalAddress }
        if (info == null || info.port !in 1..65535 || address == null) {
            record.device = null
            publish(true)
            return
        }
        if (key.type == OscService.UDP) {
            record.device = OscDevice(key.name, OscTarget(address.hostAddress!!, info.port), key.type, key.network)
            publish(true)
            return
        }
        publish(true)
        record.query = scope.launch {
            val port = withContext(Dispatchers.IO) { oscQueryPort(key.network, address, info.port) }
            if (records[key] !== record || record.revision != revision) return@launch
            record.device = port?.let { OscDevice(key.name, OscTarget(address.hostAddress!!, it), key.type, key.network, info.port) }
            publish(true)
        }
    }

    private fun release(record: Record) {
        record.query?.cancel()
        record.stop?.let { closeSafely(it) }
    }

    private fun publish(wait: Boolean) {
        main.removeCallbacks(settle)
        // Merge by the advertised endpoint first, before mapping the local game to loopback.
        devices = oscDevices(records.values.mapNotNull { it.device }).map { it.routeLocal(connectivity::ownsAddress) }
        searching = wait
        if (wait) main.postDelayed(settle, if (devices.isEmpty()) 2400 else 1600)
        changed()
    }

    private inline fun closeSafely(action: () -> Unit) {
        try { action() } catch (_: RuntimeException) { }
    }
}
