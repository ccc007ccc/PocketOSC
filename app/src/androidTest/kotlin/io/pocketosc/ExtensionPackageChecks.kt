package io.pocketosc

import android.app.ActivityOptions
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import androidx.core.content.FileProvider
import io.pocketosc.extensions.*
import java.io.File
import java.net.HttpURLConnection
import java.util.concurrent.FutureTask
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Test driver for an independently signed .pocketoscx on an isolated host.
 * No automatic confirmation of system dialogs. The test runner installs the fixture between phases. */
internal object ExtensionPackageChecks {
    @JvmStatic fun run(test: Instrumentation, activity: MainActivity, phase: String, results: Bundle) {
        check(activity.packageName == "io.pocketosc.check")
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        val session = activity.tools
        val packages = session.extensionPackages
        val manager = ExtensionPackageManager(activity)
        fun refresh() = runBlocking { withTimeout(15_000) { ui { packages.refresh() }.join() } }
        fun settle() {
            val deadline = SystemClock.elapsedRealtime() + 20_000
            while (ui { packages.busy }) {
                check(SystemClock.elapsedRealtime() < deadline)
                SystemClock.sleep(30)
            }
        }
        fun record() = ui { session.extensions.installed.single { it.source == ExtensionSource.PACKAGE } }
        fun prepare(): PreparedExtension {
            val file = File(activity.filesDir, "extension-installs/input.pocketoscx")
            val uri = FileProvider.getUriForFile(activity, activity.packageName + ".extension-files", file)
            ui { packages.prepare(uri = uri) }
            settle()
            return checkNotNull(ui { packages.pending }) { "Preparation failed: ${ui { packages.notice }}" }
        }
        refresh()
        when (phase) {
            "catalog" -> {
                val cacheRoot = File(activity.cacheDir, "catalog-check")
                val transport = HttpsExtensionIndexTransport()
                val requests = mutableListOf<IndexRevision>()
                val repository = ExtensionIndexRepository({ url, limit, previous ->
                    requests += previous
                    transport.get(url, limit, previous)
                }, FileExtensionIndexCache(cacheRoot), object : ExtensionIndexSourceStore {
                    override fun readAll() = listOf(POCKETOSC_CATALOG)
                    override fun writeAll(sourceUrls: List<String>) = error("No preference changes")
                })
                try {
                    runBlocking {
                        withTimeout(90_000) {
                            val first = repository.refresh(POCKETOSC_CATALOG)
                            check(first == repository.cached(POCKETOSC_CATALOG))
                            val second = repository.refresh(POCKETOSC_CATALOG)
                            check(second == repository.cached(POCKETOSC_CATALOG))
                            check(requests.size == 8 && requests.take(4).none { it.known })
                            check(requests.drop(4).count { it.known } == first.revisions.size)
                            results.putInt("conditionalRequests", first.revisions.size)
                            results.putInt("catalogEntries", second.entries.size)
                        }
                    }
                } finally {
                    check(cacheRoot.deleteRecursively())
                }
            }
            "indexed" -> {
                val local = prepare()
                ui { packages.discard() }
                settle()
                check(ui { packages.pending == null } && manager.stage.recover {} == null)
                val file = File(activity.filesDir, "extension-installs/input.pocketoscx")
                val entry = ExtensionIndexEntry(
                    manifest = local.manifest, downloadUrl = "https://example.invalid/asset.pocketoscx",
                    sizeBytes = file.length(), sha256 = file.apkDigest(), channel = ExtensionIndexChannel.STABLE,
                    signerSha256 = checkNotNull(local.record.identity).signerSha256,
                    verifiedAt = "2026-12-25", verifiedDevices = listOf("android"),
                )
                var closed = 0
                val fromCatalog = ExtensionPackageManager(activity, ExtensionDownload { uri ->
                    object : HttpURLConnection(uri.toURL()) {
                        override fun connect() = Unit
                        override fun usingProxy() = false
                        override fun disconnect() { closed++ }
                        override fun getResponseCode() = HTTP_OK
                        override fun getContentLengthLong() = file.length()
                        override fun getContentEncoding(): String? = null
                        override fun getInputStream() = file.inputStream()
                    }
                })
                val records = ui { session.extensions.installed }
                try {
                    runBlocking {
                        val wrongSigner = entry.copy(signerSha256 = "0".repeat(64))
                        val mismatch = runCatching { fromCatalog.prepare(null, wrongSigner, records) }.exceptionOrNull()
                        check(mismatch is IllegalArgumentException)
                        check(fromCatalog.stage.recover {} == null)
                        val downloaded = fromCatalog.prepare(null, entry, records)
                        check(downloaded == local && downloaded == fromCatalog.stage.recover {})
                        check(closed == 2)
                        results.putString("extension", downloaded.manifest.id)
                        results.putString("indexedSigner", "rejected mismatch, accepted match")
                    }
                } finally {
                    fromCatalog.stage.clear()
                }
            }
            "stage", "cancel", "no-handler" -> {
                val prepared = prepare()
                val intent = manager.installIntent(prepared)
                check(intent.action == Intent.ACTION_VIEW && intent.data?.scheme == "content")
                check(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
                check(manager.stage.recover {} == prepared)
                if (phase == "no-handler") {
                    check(manager.permissionIntent() == null) { "Installer permission required for this isolated check" }
                    ui { packages.confirm({ error("Unexpected permission page") }, {
                        throw android.content.ActivityNotFoundException()
                    }) }
                    settle()
                    check(ui { packages.notice == InstallationNotice.NO_HANDLER && packages.pending == prepared })
                    check(manager.stage.recover {} == prepared)
                }
                if (phase != "stage") {
                    ui { packages.discard() }
                    settle()
                    check(manager.stage.recover {} == null && ui { packages.pending } == null)
                } else {
                    // Simulate process loss immediately after the user requested installation.
                    manager.stage.requestInstall()
                    check(manager.stage.recover {}?.requested == true)
                }
                results.putString("extension", prepared.manifest.id)
                results.putString("version", prepared.manifest.version)
            }
            "link" -> {
                val candidate = prepare()
                ui { packages.confirm({ error("Unexpected permission page") }, { error("Unexpected installer") }) }
                settle()
                check(ui { packages.pending == null && packages.notice == InstallationNotice.INSTALLED })
                check(record().identity == candidate.record.identity)
            }
            "installed", "disabled", "toggle" -> {
                val current = record()
                check(ui { packages.pending == null && packages.available(current) })
                if (phase == "toggle") {
                    ui { packages.toggle(current) }
                    refresh()
                    check(record().status != current.status)
                    check(!ui { packages.available(current) })
                    ui { packages.open(current) { error("Must not open a stale record") } }
                    settle()
                } else {
                    check(current.status == if (phase == "installed") ExtensionStatus.INSTALLED else ExtensionStatus.DISABLED)
                }
                results.putString("version", current.manifest.version)
                results.putString("status", record().status.name)
            }
            "missing" -> {
                val current = record()
                check(!ui { packages.available(current) })
                check(current.status == ExtensionStatus.UNAVAILABLE || current.status == ExtensionStatus.DISABLED)
                check(ui { packages.serviceClient(current) == null })
            }
            "remove" -> {
                val current = record()
                var requested = false
                ui { packages.remove(current) { intent ->
                    requested = intent.action == Intent.ACTION_DELETE && intent.data?.schemeSpecificPart == current.manifest.packageName
                } }
                settle()
                check(requested)
            }
            "removed" -> check(ui { session.extensions.installed.isEmpty() && packages.pending == null })
            "vosk", "baidu", "deepl" -> {
                val current = record()
                val client = checkNotNull(ui { packages.serviceClient(current) })
                ProviderChecks.run(test, activity, current.manifest, client, phase, results)
            }
            "translate", "launch", "launcher" -> {
                val current = record()
                if (phase == "launcher") {
                    check(current.manifest.packageName == "org.pocketosc.extension.demo")
                    val id = checkNotNull(activity.window.decorView.display).displayId
                    check(id != 0)
                    val launch = "am start -W --display $id -a android.intent.action.MAIN " +
                        "-c android.intent.category.LAUNCHER -n org.pocketosc.extension.demo/.DictionaryActivity"
                    val response = android.os.ParcelFileDescriptor.AutoCloseInputStream(
                        test.uiAutomation.executeShellCommand(launch)
                    ).bufferedReader().use { it.readText() }
                    check("Status: ok" in response) { response.take(240) }
                }
                if (phase == "launch") {
                    check(current.manifest.packageName == "org.pocketosc.extension.demo")
                    val displayId = checkNotNull(activity.window.decorView.display).displayId
                    check(displayId != 0)
                    val options = ActivityOptions.makeBasic().setLaunchDisplayId(displayId)
                    ui {
                        packages.open(current) { intent ->
                            check(intent.component?.packageName == current.manifest.packageName)
                            activity.startActivity(intent, options.toBundle())
                        }
                    }
                    settle()
                    check(ui { packages.notice != InstallationNotice.NO_HANDLER })
                    SystemClock.sleep(1_000)
                }
                val client = checkNotNull(ui { packages.serviceClient(current) })
                val output = runBlocking {
                    withTimeout(12_000) { client.translate(TranslationRequest("hello", "en", "zh")) }
                }
                check(output.text == "你好" && output.targetLanguage == "zh")
            }
            else -> {
                require(phase.startsWith("vosk-port-"))
                val port = phase.removePrefix("vosk-port-").toInt()
                ProviderChecks.loopback(test, activity, port, results)
            }
        }
    }
}
