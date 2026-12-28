package io.pocketosc

import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.pocketosc.components.*
import io.pocketosc.translation.*
import io.pocketosc.ui.models.ModelAction
import io.pocketosc.ui.models.ModelRequest
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout

/** Opt-in HTTPS exercise. Install PocketOSC adapters first, then optionally the device-specific
 * upstream HTP extension. Keep verified files so a second run can distinguish reuse from transfer. */
internal object HostedEngineChecks {
    @JvmStatic fun run(test: Instrumentation, settings: String, results: Bundle, htp: Boolean) {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        val prefs = app.getSharedPreferences(settings, Context.MODE_PRIVATE)
        check(prefs.edit().putString("address", "").commit())
        try {
            val activity = test.startActivitySync(Intent(app, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            try {
                runBlocking(Dispatchers.Main) { verify(activity.tools, AppComponents.get(app), results, htp) }
            } finally {
                test.runOnMainSync { activity.finish() }
                test.waitForIdleSync()
            }
        } finally {
            app.deleteSharedPreferences(settings)
        }
    }

    // acquire() rechecks every native digest. Only the :htp process may load the NPU extension.
    private suspend fun verifyFiles(repository: ComponentRepository, spec: Component, load: Boolean = false) =
        withContext(Dispatchers.IO) {
            repository.acquire(spec.id).use { lease ->
                check(lease.runtimes.single() == spec)
                val identities = spec.files.associate { file ->
                    val path = File(lease.directory(spec.id), file.name)
                    val state = AndroidFileIdentity.read(path, null)
                    check(state.singleFile && state.owned && state.readOnly && state.bytes == file.bytes)
                    file.name to state
                }
                if (load) {
                    check(spec.id == GGUF_RUNTIME || spec.id == QNN_ASR_RUNTIME)
                    NativeLibraries.prepare(lease)
                }
                identities
            }
        }

    private suspend fun verify(session: PocketSession, repository: ComponentRepository, results: Bundle, htp: Boolean) {
        val library = session.components
        val catalog = library.catalog
        val archive = checkNotNull(library.engineArchive) { "No inference catalog" }
        check(archive.url != null && !BuildConfig.HEXAGON) { "Requires a build with a hosted inference archive" }
        results.putString("archive", archive.name)
        val soc = qnnDeviceSoc?.takeIf { BuildConfig.QNN_ASR }
        val adapters = buildMap {
            put(GGUF_RUNTIME, listOf("libpocketosc_mt.so"))
            if (soc != null) put(QNN_ASR_RUNTIME, listOf("libpocketosc_qnn_asr.so"))
        }
        check(library.runtimes.filter { it.files.first().engine != null }.map { it.id }.toSet() == adapters.keys)
        withTimeout(90_000L) { while (library.checking) delay(50) }
        check(library.requested.isEmpty() && catalog.components.none { library[it.id].busy }) { "Use an idle test package" }
        val expected = if (htp) {
            check(BuildConfig.UPSTREAM_HEXAGON) { "Enable the upstream Hexagon extension" }
            val arch = checkNotNull(HexagonKernels.architecture) { "No compatible HTP architecture" }
            check(library[GGUF_RUNTIME].ready) { "Run -e engineSetup hosted first" }
            mapOf(GGUF_HTP_RUNTIME to listOf("libggml-base.so", "libggml-hexagon.so", "libggml-htp-v$arch.so"))
        } else adapters
        val base = if (htp) verifyFiles(repository, catalog[GGUF_RUNTIME]) else null
        var transferred = 0L
        var reused = 0
        for ((id, names) in expected) {
            val spec = catalog[id]
            check(spec.kind == Kind.RUNTIME && spec.requires.isEmpty() && spec.files.map { it.name }.toSet() == names.toSet())
            if (htp) {
                val source = spec.files.map { it.url }.distinct().single()
                check(source.startsWith("https://") && source != archive.url)
                check(spec.files.all { it.engine == null && (it.slice?.prefixBytes ?: 0) > 0 })
                check(library.missingEngines(listOf(id)).isEmpty())
            } else check(spec.files.all { it.engine == archive && it.url == archive.url && it.slice?.prefixBytes == 0 })
            val consumers = if (id == QNN_ASR_RUNTIME) listOf(false, true).map { qnnComponentId(it, checkNotNull(soc)) }
                else listOf(MT_COMPONENT, ASR_COMPONENT, ASR_LITE_COMPONENT)
            check(consumers.all { (id in catalog.plan(it)) == !htp })
            // Quotes exercise the shared dependencies without ever enqueueing a model.
            val before = library.estimate(consumers).cost
            val initial = library[id]
            val quote = library.estimate(listOf(id))
            check(quote.sufficient && quote.cost.download == spec.transferBytes - initial.ownBytes)
            fun otherFiles() = catalog.components.filterNot { it.id == id }.associate {
                val state = library[it.id]
                it.id to Triple(state.installed, state.disk, state.ownBytes)
            }
            val untouched = otherFiles()
            val request = ModelRequest(id, ModelAction.DOWNLOAD)
            val mode = if (initial.ready) {
                check(quote.cost == InstallCost.NONE)
                reused++
                "reused"
            } else {
                check(request.valid(session) && request.missingFiles(session) == listOf(id))
                check(library.missingEngines(consumers) == if (htp) emptyList() else listOf(id))
                check(quote.cost.download > 0 && library.downloadAll(request.ids))
                try {
                    withTimeout(300_000L) {
                        while (!library[id].ready) {
                            val state = library[id]
                            check(state.error.isEmpty() && state.requested) { "$id ${state.phase} ${state.error}" }
                            delay(50)
                        }
                    }
                } finally {
                    if (id in library.requested) {
                        library.pause(id)
                        withTimeout(30_000L) { while (library[id].busy) delay(50) }
                    }
                }
                transferred += quote.cost.download
                if (initial.ownBytes == 0L) "downloaded" else "resumed"
            }
            check(library[id].installed && library[id].disk == initial.disk + quote.cost.growth)
            check(library.estimate(listOf(id)).cost == InstallCost.NONE && !request.valid(session))
            check(library.missingEngines(consumers).isEmpty())
            val after = library.estimate(consumers).cost
            if (htp) check(before == after) else check(before.download - after.download == quote.cost.download)
            check(untouched == otherFiles() && library.downloadProgress() == null)
            verifyFiles(repository, spec, load = !htp)
            val verified = if (htp) "verified ${names.joinToString()}" else "loaded ${names.single()}"
            results.putString("engine_$id", "$mode ${quote.cost.download} compressed bytes, $verified")
        }
        if (htp) {
            check(library[GGUF_RUNTIME].ready && verifyFiles(repository, catalog[GGUF_RUNTIME]) == base)
            results.putString("gguf", "unchanged")
        }
        check(!session.ui.cameraOpen && session.voice == null && session.dictation == null && !session.ongoing)
        results.putLong("newSliceBytes", transferred)
        results.putInt("reusedEngines", reused)
    }
}
