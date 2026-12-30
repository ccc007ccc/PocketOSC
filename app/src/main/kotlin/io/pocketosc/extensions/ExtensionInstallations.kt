package io.pocketosc.extensions

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.*
import io.pocketosc.BuildConfig
import io.pocketosc.extension.cloud.Account
import io.pocketosc.extension.cloud.Accounts
import io.pocketosc.extension.offline.ModelPack
import io.pocketosc.extension.runtime.https
import io.pocketosc.service.DownloadProgress
import io.pocketosc.service.DownloadService
import java.io.File
import java.io.InputStream
import kotlinx.coroutines.*

internal enum class InstallationNotice(val error: Boolean = false) {
    INSTALLED, REMOVED, CANCELLED, SAVED, MODEL_READY,
    FAILED(true), NO_HANDLER(true), RUNTIME_ERROR(true), MODEL_ERROR(true), ACCOUNT_ERROR(true), SHARED(true),
}

internal data class ExtensionState(
    val installed: InstalledExtension,
    val models: Set<ModelPack> = emptySet(),
    val selected: ModelPack? = null,
    val runtime: Boolean = false,
    val account: Boolean = false,
    val pro: Boolean = false,
) {
    val ready get() = when (installed.info.config) {
        is ProviderConfig.Offline -> selected != null && runtime
        is ProviderConfig.Dictionary -> true
        else -> account
    }
}

/** All changes go through one owner. The UI never publishes partially downloaded data. */
internal class ExtensionInstallations(
    private val context: Context,
    private val registry: ExtensionRegistry,
    private val scope: CoroutineScope,
    private val download: ExtensionDownload = ExtensionDownload(),
    private val clearSelection: (String) -> Boolean,
    private val shared: (String) -> Boolean,
) {
    internal val files = ExtensionFiles(context.noBackupFilesDir.resolve("extensions"))
    private val runtimes = ExtensionRuntimes(context)
    private val clients = mutableMapOf<String, ExtensionServiceClient>()
    private var items by mutableStateOf(emptyMap<String, ExtensionState>())
    private var operation: Job? = null
    private var preparation: Job? = null
    var preparing by mutableStateOf<String?>(null)
        private set
    var preparationFailed by mutableStateOf<String?>(null)
        private set
    private var restored = false
    private var failureNotice = InstallationNotice.FAILED
    var busy by mutableStateOf(false)
        private set
    var cancellable by mutableStateOf(false)
        private set
    var notice by mutableStateOf<InstallationNotice?>(null)
        private set
    var progress by mutableStateOf<DownloadProgress?>(null)
        private set
    var changing by mutableStateOf<String?>(null)
        private set

    fun state(id: String) = items[id]
    fun available(record: ExtensionRecord) = items[record.routeId]?.let {
        it.installed.record == record && it.ready && it.installed.enabled && changing != record.routeId
    } == true

    fun serviceClient(record: ExtensionRecord): ExtensionServiceClient? {
        if (!available(record)) return null
        val item = items.getValue(record.routeId).installed
        return clients.getOrPut(item.id) { ExtensionServiceClient(context, item.id, item.revision.toString()) }
    }

    /** Best effort. Capturing can start immediately, and the worker shares the same model lock. */
    fun prepareSpeech(id: String): Job? {
        val item = items[id]?.installed ?: return null
        if (item.info.config !is ProviderConfig.Offline) return null
        val client = serviceClient(item.record) ?: return null
        if (preparing == id) return preparation
        cancelPreparation()
        preparing = id
        return scope.launch(start = CoroutineStart.LAZY) {
            try {
                client.prepareSpeech()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (preparation === coroutineContext.job) preparationFailed = id
            } finally {
                if (preparation === coroutineContext.job) {
                    preparing = null
                    preparation = null
                }
            }
        }.also { preparation = it; it.start() }
    }

    fun cancelPreparation(unless: String? = null) {
        if (unless != null && (preparing == unless || preparationFailed == unless)) return
        preparation?.cancel()
        preparation = null
        preparing = null
        preparationFailed = null
    }

    private fun invalidate(id: String) {
        if (preparing == id || preparationFailed == id) cancelPreparation()
        clients.remove(id)?.close()
    }

    fun closeClients() {
        cancelPreparation()
        clients.values.forEach(ExtensionServiceClient::close)
        clients.clear()
    }

    private suspend fun inspect(item: InstalledExtension): ExtensionState = withContext(Dispatchers.IO) {
        val info = item.info
        val dir = files.directory(item.id)
        when (info.config) {
            is ProviderConfig.Offline -> {
                val models = files.models(info)
                val present = info.packs.filter(models::installed).toSet()
                for (pack in present) files.ensureGraph(info, pack)
                ExtensionState(item, present, models.selected(), present.isNotEmpty() && runtimes.installed(info, dir))
            }
            is ProviderConfig.Dictionary -> ExtensionState(item)
            else -> {
                val saved = Accounts(dir, item.id).current()
                ExtensionState(item, account = saved != null, pro = saved?.pro == true)
            }
        }
    }

    private suspend fun publish(item: InstalledExtension) {
        invalidate(item.id)
        val state = try { inspect(item) } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            notice = InstallationNotice.FAILED
            ExtensionState(item)
        }
        items = items + (item.id to state)
        check(registry.put(item.record))
    }

    private suspend fun cleanup(id: String, dir: File) {
        // Only credential-bearing extensions need the keystore. A broken descriptor may still own an alias.
        if (files.mayHaveAccount(id, dir)) Accounts(dir, id).clear()
        check(dir.deleteRecursively())
    }

    private suspend fun restore() {
        if (restored) return
        for ((id, dir) in withContext(Dispatchers.IO) { files.removals() }) {
            check(clearSelection(id))
            withContext(Dispatchers.IO) { cleanup(id, dir) }
        }
        val list = withContext(Dispatchers.IO) { files.scan() }
        list.forEach { publish(it) }
        restored = true
    }

    private fun submit(id: String? = null, canCancel: Boolean = false, action: suspend () -> Unit): Job {
        if (busy) return checkNotNull(operation)
        busy = true
        notice = null
        failureNotice = InstallationNotice.FAILED
        changing = id
        cancellable = canCancel
        return scope.launch(start = CoroutineStart.LAZY) {
            try {
                restore()
                if (id != null) requireMutable(id)
                action()
            } catch (cancel: CancellationException) {
                notice = InstallationNotice.CANCELLED
                throw cancel
            } catch (_: Exception) {
                notice = failureNotice
            } finally {
                progress = null
                changing = null
                cancellable = false
                busy = false
                operation = null
            }
        }.also { operation = it; it.start() }
    }

    private fun requireMutable(id: String) {
        if (shared(id)) {
            failureNotice = InstallationNotice.SHARED
            error("Extension is shared")
        }
    }

    fun refresh(): Job = if (restored && !busy) Job().apply { complete() } else submit {}
    fun discard() { if (cancellable) operation?.cancel() }

    private suspend fun <T> commit(action: suspend () -> T): T {
        currentCoroutineContext().ensureActive()
        cancellable = false
        return withContext(NonCancellable) { action() }
    }

    fun install(entry: ExtensionIndexEntry, source: String, language: String? = null) =
        submit(entry.manifest.id, true) {
            require(validHttpsUrl(source) && entry.channel != ExtensionIndexChannel.ARCHIVED)
            val info = withContext(Dispatchers.IO) {
                val job = currentCoroutineContext()
                retryExtensionGet { download.read(entry) { input -> readExtension(input, entry, job::ensureActive) } }
            }
            val previous = items[info.manifest.id]
            val offer = info.manifest.offer(registry.packages, BuildConfig.VERSION_NAME, source, info.digest)
            require(offer == ExtensionOffer.INSTALL || offer == ExtensionOffer.UPDATE)
            val model = if (previous == null && info.packs.isNotEmpty())
                info.packs.single { it.language == (language ?: info.packs.first().language) } else null
            try {
                if (model != null) prepareModel(info, model, null)
                activate(info, source)
            } finally {
                if (previous == null) withContext(NonCancellable + Dispatchers.IO) {
                    val dir = files.directory(info.manifest.id)
                    if (!dir.resolve("active.json").exists()) dir.deleteRecursively()
                }
            }
        }

    fun importPackage(uri: Uri) = importPackage { document(uri) }
    internal fun importPackage(open: () -> InputStream) = submit(canCancel = true) {
        val info = withContext(Dispatchers.IO) {
            val job = currentCoroutineContext()
            useDocument(open) { readExtension(it, checkActive = job::ensureActive) }
        }
        requireMutable(info.manifest.id)
        changing = info.manifest.id
        activate(info, null)
    }

    private suspend fun activate(info: ExtensionPackageInfo, source: String?) = commit {
        val item = withContext(Dispatchers.IO) { files.install(info, source, BuildConfig.VERSION_NAME) }
        notice = InstallationNotice.INSTALLED
        publish(item)
    }

    private fun document(uri: Uri): InputStream {
        require(uri.scheme == "content")
        return checkNotNull(context.contentResolver.openInputStream(uri))
    }

    private suspend fun <T> useDocument(open: () -> InputStream, read: (InputStream) -> T): T =
        open().use { input ->
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { scope.launch(Dispatchers.IO) { runCatching { input.close() } } }
                continuation.resumeWith(runCatching { read(input) })
            }
        }

    private fun beginProgress(label: String) {
        progress = DownloadProgress(label, 0, extension = true)
        try { context.startForegroundService(Intent(context, DownloadService::class.java)) }
        catch (_: RuntimeException) { /* The operation can still finish while the activity stays visible. */ }
    }

    private suspend fun prepareModel(info: ExtensionPackageInfo, pack: ModelPack, open: (() -> InputStream)?) {
        require(pack in info.packs)
        val label = info.manifest.name + " · " + pack.language
        val existing = items[info.manifest.id]
        if (existing != null && existing.runtime && pack in existing.models) return
        beginProgress(label)
        withContext(Dispatchers.IO) {
            val dir = files.directory(info.manifest.id)
            val store = files.models(info)
            failureNotice = InstallationNotice.RUNTIME_ERROR
            retryExtensionGet {
                runtimes.install(info, dir) { progress = DownloadProgress(label, it / 5, extension = true) }
            }
            failureNotice = InstallationNotice.MODEL_ERROR
            if (!store.installed(pack)) {
                fun copy(input: InputStream, size: Long, active: () -> Unit) =
                    store.install(pack, input, size, active) { progress = DownloadProgress(label, 20 + it * 79 / 100, extension = true) }
                if (open == null) {
                    // Do not re-download a large speech archive after receiving a partial response.
                    var receiving = false
                    retryExtensionGet(mayRetry = { !receiving }) {
                        https(pack.url) { input, size, active ->
                            receiving = true
                            copy(input, size, active)
                        }
                    }
                } else {
                    val job = currentCoroutineContext()
                    useDocument(open) { copy(it, -1, job::ensureActive) }
                }
            }
            files.ensureGraph(info, pack)
            failureNotice = InstallationNotice.FAILED
        }
    }

    fun installModel(record: ExtensionRecord, pack: ModelPack, uri: Uri? = null) =
        installModel(record, pack, open = uri?.let { { document(it) } })

    internal fun installModel(record: ExtensionRecord, pack: ModelPack, open: (() -> InputStream)?) =
        submit(record.routeId, true) {
            val item = item(record)
            try {
                prepareModel(item.info, pack, open)
                commit {
                    withContext(Dispatchers.IO) { files.models(item.info).select(pack) }
                    update(item, InstallationNotice.MODEL_READY)
                }
            } finally {
                if (cancellable) withContext(NonCancellable) { publish(item) }
            }
        }

    private fun item(record: ExtensionRecord) = items.getValue(record.routeId).installed.also { require(it.record == record) }

    private suspend fun update(item: InstalledExtension, result: InstallationNotice? = null, enabled: Boolean = item.enabled) {
        notice = result
        publish(withContext(Dispatchers.IO) { files.refresh(item, enabled) })
    }

    fun deleteModel(record: ExtensionRecord, pack: ModelPack) = submit(record.routeId) {
        val current = item(record)
        withContext(Dispatchers.IO) { files.models(current.info).remove(pack) }
        update(current, InstallationNotice.REMOVED)
    }

    fun account(record: ExtensionRecord, value: Account?) = submit(record.routeId) {
        val current = item(record)
        require(ExtensionRuntime.CLOUD in current.info.manifest.runtimes)
        failureNotice = InstallationNotice.ACCOUNT_ERROR
        val accounts = Accounts(files.directory(current.id), current.id)
        if (value == null) accounts.clear() else {
            require((current.info.config is ProviderConfig.Baidu) == value.secret.isNotEmpty())
            accounts.save(value)
        }
        update(current, InstallationNotice.SAVED)
    }

    fun toggle(record: ExtensionRecord) = submit(record.routeId) {
        val current = item(record)
        update(current, enabled = !current.enabled)
    }

    fun remove(record: ExtensionRecord) = submit(record.routeId) {
        val current = item(record)
        val trash = withContext(Dispatchers.IO) { files.unpublish(current) }
        invalidate(current.id)
        items = items - current.id
        registry.remove(current.id)
        restored = false
        check(clearSelection(current.id))
        withContext(Dispatchers.IO) { cleanup(current.id, trash) }
        restored = true
        notice = InstallationNotice.REMOVED
    }

    fun launchSystem(start: () -> Unit) {
        try { start() } catch (_: RuntimeException) { notice = InstallationNotice.NO_HANDLER }
    }
}
