package io.pocketosc.network

import android.content.Context
import android.net.Network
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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

// A vendor ROM may omit DNS-SD or fail to initialize its system service.
// Manual addresses remain usable without multicast discovery.
internal fun Context.nsdOrNull(): NsdManager? = try {
    getSystemService(NsdManager::class.java)
} catch (_: RuntimeException) { null }

/** Main-thread DNS-SD lifecycle shared by the OSC, ADB and model pickers. Each browser owns
 * its own subscriptions. Only resolved, private IPv4 endpoints leave this class. */
internal abstract class LanDiscovery<S : Any, D : Any>(
    context: Context, private val scope: CoroutineScope, private val types: Map<S, String>,
    private val changed: () -> Unit = {},
) {
    protected abstract fun accept(type: S, name: String): Boolean
    protected abstract suspend fun resolve(type: S, name: String, network: Network?, address: Inet4Address,
                                           port: Int, attributes: Map<String, ByteArray?>): D?
    protected open fun merge(devices: List<D>) = devices

    private val nsd by lazy(LazyThreadSafetyMode.NONE) { context.nsdOrNull() }
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executor { main.post(it) }
    private val browsers = mutableMapOf<S, NsdManager.DiscoveryListener>()
    private data class Key<S>(val type: S, val name: String, val network: Network?)
    private inner class Record(val info: NsdServiceInfo) {
        var device: D? = null
        var stop: (() -> Unit)? = null
        var query: Job? = null
        var pending = true
        var revision = 0
    }
    private val records = mutableMapOf<Key<S>, Record>()
    private var legacyResolving = false
    private val settle = Runnable { publish(false) }

    var devices by mutableStateOf(emptyList<D>())
        private set
    var searching by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var running = false
        private set

    open fun start() {
        if (running) return
        val manager = nsd ?: run { failed = true; return }
        running = true
        failed = false
        for ((type, name) in types) {
            val listener = listener(type)
            browsers[type] = listener
            try {
                if (Build.VERSION.SDK_INT >= 33) {
                    manager.discoverServices(name, NsdManager.PROTOCOL_DNS_SD, lanRequest(), executor, listener)
                } else manager.discoverServices(name, NsdManager.PROTOCOL_DNS_SD, listener)
            } catch (_: RuntimeException) {
                browsers.remove(type)
            }
        }
        if (browsers.isEmpty()) browsingFailed() else publish(true)
    }

    open fun stop() {
        failed = false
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
        changed()
    }

    private fun browsingFailed() {
        stop()
        failed = true
    }

    private fun listener(type: S) = object : NsdManager.DiscoveryListener {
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
                if (!accept(type, key.name) || key in records || records.size >= 32) return@current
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
    private fun watch(key: Key<S>, record: Record) {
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
            val manager = checkNotNull(nsd)
            manager.registerServiceInfoCallback(record.info, executor, callback)
            record.stop = { manager.unregisterServiceInfoCallback(callback) }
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
    private fun resolved(key: Key<S>, record: Record, info: NsdServiceInfo?) {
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
        record.query = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val device = resolve(key.type, key.name, key.network, address, info.port, info.attributes)
            if (records[key] !== record || record.revision != revision) return@launch
            record.device = device
            publish(true)
        }
        if (record.query?.isActive == true) publish(true)
    }

    private fun release(record: Record) {
        record.query?.cancel()
        record.stop?.let { closeSafely(it) }
    }

    private fun publish(wait: Boolean) {
        main.removeCallbacks(settle)
        devices = merge(records.values.mapNotNull { it.device })
        searching = wait
        if (wait) main.postDelayed(settle, if (devices.isEmpty()) 2400 else 1600)
        changed()
    }

    private inline fun closeSafely(action: () -> Unit) {
        try { action() } catch (_: RuntimeException) { }
    }
}
