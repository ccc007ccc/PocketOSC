package io.pocketosc.extensions

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal enum class InstallationNotice { INSTALLED, REMOVED, CANCELLED, NOT_INSTALLED, PERMISSION, FAILED, NO_HANDLER }

/** All UI state and client changes are confined to the application session's main dispatcher.
 * The serialized IO work can outlive the page and is reconciled against Android on return. */
internal class ExtensionInstallations(
    context: Context,
    private val preferences: SharedPreferences,
    private val registry: ExtensionRegistry,
    private val scope: CoroutineScope,
) {
    private val android = ExtensionPackageManager(context)
    private val store = SharedPreferencesExtensionRecordStore(preferences)
    private val lock = Mutex()
    private val clients = mutableMapOf<String, ExtensionServiceClient>()
    private var checked by mutableStateOf(emptyMap<String, CheckedExtension>())
    private var restored = false
    private var preparing: Job? = null
    var busy by mutableStateOf(false)
        private set
    var pending by mutableStateOf<PreparedExtension?>(null)
        private set
    var notice by mutableStateOf<InstallationNotice?>(null)
        private set
    val cancellable get() = preparing?.isActive == true

    init {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val name = intent.data?.schemeSpecificPart ?: return
                if (registry.installed.none { it.manifest.packageName == name } && pending?.manifest?.packageName != name) return
                if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false) && intent.action == Intent.ACTION_PACKAGE_REMOVED) return
                refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.coroutineContext.job.invokeOnCompletion { context.unregisterReceiver(receiver) }
    }

    fun available(record: ExtensionRecord): Boolean = registry.find(record.routeId) == record &&
        checked[record.routeId]?.let {
            it.record.manifest == record.manifest && it.record.identity == record.identity
        } == true

    fun serviceClient(record: ExtensionRecord): ExtensionServiceClient? {
        if (record.status != ExtensionStatus.INSTALLED || !available(record)) return null
        val verified = checked.getValue(record.routeId)
        return clients.getOrPut(record.routeId) { android.serviceClient(verified) }
    }

    fun closeClients() {
        clients.values.forEach(ExtensionServiceClient::close)
        clients.clear()
    }

    fun refresh(installerReturned: Boolean = false, uninstallerReturned: Boolean = false): Job = scope.launch {
        lock.withLock {
            try {
                restoreIfNeeded()
                val candidate = pending
                if (candidate?.requested == true) {
                    val verified = withContext(Dispatchers.IO) { android.checkInstalled(candidate.record) }
                    if (verified != null) accept(candidate, verified)
                    else if (installerReturned) notice = InstallationNotice.NOT_INSTALLED
                }
                val removal = preferences.getString(REMOVAL_KEY, null)
                if (removal != null) {
                    val record = registry.find(removal)
                    if (record == null || withContext(Dispatchers.IO) { android.installed(record.manifest) == null }) {
                        forget(removal)
                        saveRemoval(null)
                    } else if (uninstallerReturned) {
                        saveRemoval(null)
                        notice = InstallationNotice.CANCELLED
                    }
                }
                reconcile()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                notice = InstallationNotice.FAILED
            }
        }
    }

    /** Load before any queued action, even after an interrupted or failed first scan. */
    private suspend fun restoreIfNeeded() {
        if (restored) return
        val records = withContext(Dispatchers.IO) { store.read() }
        val recovered = withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            try {
                android.stage.recover { job.ensureActive() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                android.stage.clear()
                null
            }
        }
        records.forEach(registry::register)
        pending = recovered
        restored = true
    }

    private suspend fun saveRemoval(id: String?) = withContext(Dispatchers.IO) {
        preferences.commitExtensionValue(REMOVAL_KEY, id)
    }

    /** Commit only explicit user changes. A process death must never resurrect a disabled package. */
    private suspend fun persist(id: String, replacement: ExtensionRecord?) {
        val packages = registry.packages
        val saved = packages.filterNot { it.routeId == id } + listOfNotNull(replacement)
        withContext(Dispatchers.IO) { store.write(saved) }
        clients.remove(id)?.close()
        if (replacement == null) registry.remove(id) else check(registry.put(replacement))
    }

    private suspend fun reconcile() {
        val records = registry.packages
        val previous = checked
        val results = withContext(Dispatchers.IO) {
            records.mapNotNull { record ->
                android.checkInstalled(record, previous[record.routeId])?.let { record.routeId to it }
            }.toMap()
        }
        for (id in clients.keys.toList()) {
            if (previous[id] != results[id]) clients.remove(id)?.close()
        }
        checked = results
        for (record in records) {
            val current = registry.find(record.routeId) ?: continue
            if (current.manifest == record.manifest && current.identity == record.identity) {
                registry.updateStatus(current.routeId, current.checkedStatus(available(current)))
            }
        }
    }

    private fun submit(operation: suspend () -> Unit): Job? {
        if (busy) return null
        busy = true
        notice = null
        return scope.launch {
            try {
                lock.withLock {
                    restoreIfNeeded()
                    operation()
                }
            } catch (cancel: CancellationException) {
                notice = InstallationNotice.CANCELLED
                throw cancel
            } catch (_: Exception) {
                notice = InstallationNotice.FAILED
            } finally {
                busy = false
            }
        }
    }

    fun prepare(uri: Uri? = null, entry: ExtensionIndexEntry? = null) {
        if (pending != null || busy) return
        preparing = submit {
            if (pending != null) return@submit
            val records = registry.installed
            try {
                pending = withContext(Dispatchers.IO) { android.prepare(uri, entry, records) }
            } catch (error: Exception) {
                // A stream may fail on close after staging already published its metadata.
                withContext(NonCancellable + Dispatchers.IO) { android.stage.clear() }
                throw error
            }
        }
    }

    fun discard() {
        if (cancellable) {
            preparing?.cancel()
        } else if (pending != null) submit {
            withContext(Dispatchers.IO) { android.stage.clear() }
            pending = null
            notice = InstallationNotice.CANCELLED
        }
    }

    fun confirm(openPermission: (Intent) -> Unit, install: (Intent) -> Unit, permissionReturned: Boolean = false) {
        val candidate = pending ?: return
        submit {
            if (candidate != pending) return@submit
            val records = registry.installed
            val existing = withContext(Dispatchers.IO) {
                android.checkCandidate(candidate.record, records)
            }
            if (existing != null) {
                accept(candidate, existing)
                return@submit
            }
            val permission = withContext(Dispatchers.IO) { android.permissionIntent() }
            if (permission != null) {
                if (permissionReturned) notice = InstallationNotice.PERMISSION else launchSystem { openPermission(permission) }
                return@submit
            }
            val intent = withContext(Dispatchers.IO) {
                android.installIntent(candidate).also { android.stage.requestInstall() }
            }
            pending = candidate.copy(requested = true)
            if (!launchSystem { install(intent) }) {
                withContext(Dispatchers.IO) { android.stage.cancelRequest() }
                pending = candidate.copy(requested = false)
            }
        }
    }

    private suspend fun accept(candidate: PreparedExtension, verified: CheckedExtension) {
        val id = candidate.manifest.id
        val previous = registry.find(id)
        val records = registry.installed
        withContext(Dispatchers.IO) { check(android.checkCandidate(candidate.record, records, verified) == verified) }
        val status = previous?.checkedStatus(true) ?: ExtensionStatus.INSTALLED
        persist(id, candidate.record.copy(status = status))
        checked = checked + (id to verified)
        withContext(Dispatchers.IO) { android.stage.clear() }
        pending = null
        notice = InstallationNotice.INSTALLED
    }

    fun toggle(record: ExtensionRecord) {
        if (busy || !available(record)) return
        submit {
            if (!available(record)) return@submit
            val enable = record.status == ExtensionStatus.DISABLED
            persist(record.routeId, record.copy(status = if (enable) ExtensionStatus.INSTALLED else ExtensionStatus.DISABLED))
        }
    }

    fun remove(record: ExtensionRecord, launch: (Intent) -> Unit) {
        if (record.source != ExtensionSource.PACKAGE || pending != null) return
        submit {
            if (registry.find(record.routeId) != record) return@submit
            val previous = checked[record.routeId]
            val actual = withContext(Dispatchers.IO) { android.checkInstalled(record, previous) }
            if (actual == null) {
                if (previous == null) forget(record.routeId) else reconcile()
                return@submit
            }
            if (previous == null) {
                reconcile()
                return@submit
            }
            saveRemoval(record.routeId)
            if (!launchSystem { launch(android.uninstallIntent(record.manifest)) })
                saveRemoval(null)
        }
    }

    private suspend fun forget(id: String) {
        persist(id, null)
        checked = checked - id
        // Selected routes intentionally remain unavailable until the user chooses a replacement.
        notice = InstallationNotice.REMOVED
    }

    fun open(record: ExtensionRecord, launch: (Intent) -> Unit) {
        if (!available(record)) return
        submit {
            if (!available(record)) return@submit
            val previous = checked.getValue(record.routeId)
            val intent = withContext(Dispatchers.IO) {
                if (android.checkInstalled(record, previous) == previous) android.launchIntent(record.manifest) else null
            }
            if (intent == null) {
                reconcile()
                notice = InstallationNotice.FAILED
            } else launchSystem { launch(intent) }
        }
    }

    fun launchSystem(start: () -> Unit): Boolean = try {
        start()
        true
    } catch (_: RuntimeException) {
        notice = InstallationNotice.NO_HANDLER
        false
    }

    private companion object {
        const val REMOVAL_KEY = "extensionRemovalRequested"
    }
}
