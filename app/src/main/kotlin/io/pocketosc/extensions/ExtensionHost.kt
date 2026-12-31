package io.pocketosc.extensions

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import kotlinx.coroutines.CoroutineScope

internal interface ExtensionEngine : ExtensionRecognizer, ExtensionTranslator, AutoCloseable

internal class ExtensionUnavailableException : IllegalStateException("Extension unavailable")

/** Owns the clients for this application session. Discovery is demand-driven.
 * A selected, disconnected device remains selected but can never receive new input. */
internal class ExtensionHost(
    context: Context,
    prefs: SharedPreferences,
    scope: CoroutineScope,
    clearSelection: (String) -> Boolean,
    onSharingChanged: () -> Unit,
    private val onClientLost: (String) -> Unit,
    private val allowed: () -> Boolean,
) : AutoCloseable {
    val registry = ExtensionRegistry()
    val sharing = ExtensionSharing(context, scope, allowed, onSharingChanged)
    val packages = ExtensionInstallations(context, registry, scope, clearSelection = clearSelection,
        shared = { it == sharing.hosting })
    val indexes = ExtensionIndexRepository(HttpsExtensionIndexTransport(),
        FileExtensionIndexCache(context.cacheDir), SharedPreferencesExtensionIndexSourceStore(prefs))
    val discovery = LanExtensionDiscovery(context, scope, ::syncDevices)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val clients = mutableMapOf<String, Pair<LanExtensionHost, LanExtensionClient>>()
    private var selected = emptySet<String>()
    private var browsing = false
    private var webBrowsing = false

    fun browse(enabled: Boolean) {
        browsing = enabled
        refreshDiscovery()
    }

    fun browseWeb(enabled: Boolean) {
        webBrowsing = enabled
        refreshDiscovery()
    }

    private fun refreshDiscovery() {
        if (allowed() && (browsing || webBrowsing || selected.isNotEmpty())) discovery.start() else discovery.stop()
    }

    fun refresh(routes: ExtensionRouting, active: Boolean) {
        selected = if (active) listOfNotNull(routes.speech.extensionId, routes.translation.extensionId)
            .filter { it.startsWith("lan:") }.toSet() else emptySet()
        if (!active || !allowed()) {
            browsing = false
            webBrowsing = false
        }
        if (!allowed()) sharing.stop(lost = true)
        refreshDiscovery()
        syncDevices()
    }

    private fun syncDevices() {
        val hosts = discovery.devices.filterNot { host ->
            val instance = packages.state(host.manifest.id)?.installed?.instance
            instance != null && host.routeId.endsWith("@$instance")
        }.associateBy { it.routeId }
        // An active recognizer retains its client even between utterances. A changed
        // endpoint must end the old session just like a withdrawn service.
        val lost = clients.filter { (id, client) -> client.first != hosts[id] }.keys
        for (id in lost) clients.remove(id)?.second?.close()
        for (record in registry.installed) {
            if (record.source != ExtensionSource.LAN || record.routeId in hosts) continue
            if (record.routeId in selected) registry.updateStatus(record.routeId, ExtensionStatus.UNAVAILABLE)
            else registry.remove(record.routeId)
        }
        for ((id, host) in hosts) {
            clients.getOrPut(id) { host to LanExtensionClient(host, connectivity) }
            registry.put(ExtensionRecord(host.manifest, ExtensionStatus.INSTALLED, id, ExtensionSource.LAN,
                "${host.endpoint.address.hostAddress}:${host.endpoint.port}"))
        }
        // The callback can stop discovery. Notify only after the registry is consistent.
        for (id in lost) if (id in selected) onClientLost(id)
    }

    fun ready(id: String, task: ExtensionTask): Boolean {
        if (!registry.supports(id, task)) return false
        val record = registry.find(id) ?: return false
        return when (record.source) {
            ExtensionSource.LAN -> allowed() && clients.containsKey(id)
            ExtensionSource.PACKAGE -> packages.available(record)
        }
    }

    fun engine(id: String, task: ExtensionTask): ExtensionEngine {
        if (!ready(id, task)) throw ExtensionUnavailableException()
        val record = registry.find(id) ?: throw ExtensionUnavailableException()
        return when (record.source) {
            ExtensionSource.PACKAGE -> packages.serviceClient(record)
            ExtensionSource.LAN -> clients[id]?.second
        } ?: throw ExtensionUnavailableException()
    }

    override fun close() {
        selected = emptySet()
        browsing = false
        webBrowsing = false
        discovery.stop()
        clients.values.forEach { it.second.close() }
        clients.clear()
        sharing.stop()
        packages.closeClients()
    }
}
