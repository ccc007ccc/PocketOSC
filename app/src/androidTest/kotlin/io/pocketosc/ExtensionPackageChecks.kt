package io.pocketosc

import android.app.Instrumentation
import android.os.Bundle
import io.pocketosc.extension.cloud.Account
import io.pocketosc.extension.cloud.Accounts
import io.pocketosc.extensions.*
import java.io.File
import java.security.KeyStore
import java.util.concurrent.FutureTask
import kotlinx.coroutines.*

/** Exercises the same private storage, IPC and model transactions used by the extension center. */
internal object ExtensionPackageChecks {
    fun dictionary(version: String = "1.0.0") = """
        {"format":1,"manifest":{
        "id":"org.example.fixture","name":"Dictionary","version":"$version","engine":"dictionary",
        "apiVersion":1,"author":"Example","license":"MIT","minAppVersion":"0.6.8",
        "sourceUrl":"https://example.org/dictionary","capabilities":["translation"],
        "runtime":["offline"],"languages":["zh"]},"config":{"translations":{"zh":{"hello":"你好",
        "please wait for me next to the blue portal":"请在蓝色传送门旁等我。"}}}}
    """.trimIndent().toByteArray()

    @JvmStatic fun run(test: Instrumentation, activity: MainActivity, phase: String, results: Bundle) {
        check(activity.packageName == "io.pocketosc.check")
        fun <T> ui(block: () -> T): T = FutureTask(block).also { test.runOnMainSync(it) }.get()
        val session = activity.tools
        val packages = session.extensionPackages
        fun await(action: () -> Job) = runBlocking {
            withTimeout(300_000) { ui(action).join() }
            check(ui { !packages.busy }) { "Still busy after $phase" }
        }
        fun record(id: String) = checkNotNull(ui { session.extensions.find(id) }) { "$phase: ${ui { packages.notice }}" }
        fun state(id: String) = checkNotNull(ui { packages.state(id) })
        fun expect(notice: InstallationNotice) = check(ui { packages.notice } == notice) {
            "$phase expected $notice, got ${ui { packages.notice }}"
        }
        fun add(bytes: ByteArray) {
            await { packages.importPackage { bytes.inputStream() } }
            expect(InstallationNotice.INSTALLED)
        }
        fun remove(id: String) {
            val item = record(id)
            await { packages.remove(item) }
            expect(InstallationNotice.REMOVED)
            check(!packages.files.directory(id).exists() && packages.files.removals().isEmpty())
            check(ui { packages.state(id) == null && session.extensions.find(id) == null })
        }
        await { packages.refresh() }
        val fixture = "org.example.fixture"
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
            "lifecycle" -> {
                check(ui { session.extensions.packages.isEmpty() })
                await { packages.importPackage { "PK".byteInputStream() } }
                expect(InstallationNotice.FAILED)
                val pending = ui { packages.importPackage { dictionary().inputStream() }.also { packages.discard() } }
                runBlocking { pending.join() }
                expect(InstallationNotice.CANCELLED)
                check(ui { session.extensions.packages.isEmpty() })
                add(dictionary())
                val first = record(fixture)
                val revision = state(fixture).installed.revision.toString()
                check(ui { session.extensionRoutes.select(ExtensionTask.TRANSLATION, fixture) })
                await { packages.toggle(first) }
                add(dictionary("1.1.0"))
                val next = record(fixture)
                check(next.status == ExtensionStatus.DISABLED && next.manifest.version == "1.1.0")
                await { packages.importPackage { dictionary().inputStream() } }
                expect(InstallationNotice.FAILED)
                check(next == record(fixture))
                await { packages.toggle(next) }
                val active = record(fixture)
                val client = ui { checkNotNull(packages.serviceClient(active)) }
                runBlocking {
                    val request = TranslationRequest("hello", "en", "zh")
                    ExtensionServiceClient(activity, fixture, revision).use { stale ->
                        check(runCatching { stale.translate(request) }.exceptionOrNull() is ExtensionUnavailableException)
                    }
                    withTimeout(10_000) {
                        val calls = List(3) { async { client.translate(request) } }
                        check(calls.awaitAll().all { it.text == "你好" })
                    }
                }
                check(ui { packages.prepareSpeech(fixture) == null })
                check(ui { session.extensionRoutes.translation.extensionId == fixture })
            }
            "restart" -> {
                val item = record(fixture)
                check(item.manifest.version == "1.1.0" && ui { packages.available(item) })
                check(ui { session.extensionRoutes.translation.extensionId == fixture })
                remove(fixture)
                check(ui { session.extensionRoutes.translation.extensionId == null })
            }
            "switch-vosk" -> {
                val id = "io.pocketosc.extension.vosk"
                val item = record(id)
                val packs = state(id).installed.info.packs
                val chinese = packs.single { it.language == "zh-CN" }
                val english = packs.single { it.language == "en-US" }
                check(state(id).selected == english)
                val before = state(id).installed.revision
                await { packages.installModel(item, chinese) { byteArrayOf(1, 2).inputStream() } }
                expect(InstallationNotice.MODEL_ERROR)
                check(state(id).selected == english && state(id).installed.revision == before)
                await { packages.installModel(item, chinese) { activity.cacheDir.resolve("vosk-cn.zip").inputStream() } }
                expect(InstallationNotice.MODEL_READY)
                check(state(id).selected == chinese && state(id).models.contains(english))
                try {
                    val client = ui { checkNotNull(packages.serviceClient(item)) }
                    ProviderChecks.checkChinese(activity, client, results)
                } finally {
                    await { packages.installModel(item, english) }
                    check(state(id).selected == english)
                    await { packages.deleteModel(item, chinese) }
                    check(state(id).models == setOf(english) && state(id).ready)
                    check(!packages.files.models(state(id).installed.info).directory(chinese).exists())
                }
            }
            "removed" -> check(ui { session.extensions.packages.isEmpty() && !session.extensionRoutes.hasSelection })
            else -> {
                val provider = phase.substringAfter('-').substringBefore(':')
                if (phase.startsWith("host-") || phase.startsWith("guest-")) {
                    ExtensionLanChecks.run(activity, provider, phase.substringAfter(':', ""), phase.startsWith("host-"), results)
                    return
                }
                require(provider in setOf("wetype", "vosk", "baidu", "deepl"))
                val id = "io.pocketosc.extension.$provider"
                if (phase.startsWith("share-")) {
                    ProviderChecks.share(activity, record(id), provider, results)
                    return
                }
                if (phase.startsWith("remove-")) {
                    remove(id)
                    return
                }
                if (phase.startsWith("online-") || phase.startsWith("indexed-")) {
                    val entry = if (phase.startsWith("indexed-")) {
                        ExtensionIndexJson.parse(activity.cacheDir.resolve("$provider-entry.json").readText())
                    } else {
                        val catalog = runBlocking { withTimeout(90_000) { session.extensionIndexes.refresh(POCKETOSC_CATALOG) } }
                        catalog.entries.single { it.manifest.id == id }
                    }
                    require(entry.manifest.id == id)
                    await { packages.install(entry, POCKETOSC_CATALOG, if (provider == "vosk") "en-US" else null) }
                    expect(InstallationNotice.INSTALLED)
                    check(record(id).identity?.origin == POCKETOSC_CATALOG)
                } else if (!phase.startsWith("resume-") && !phase.startsWith("cold-")) {
                    val bytes = activity.cacheDir.resolve("$provider.pocketoscx").readBytes()
                    check(readExtension(bytes.inputStream()).manifest.id == id)
                    add(bytes)
                }
                val item = record(id)
                val installed = state(id).installed
                if (installed.info.packs.isNotEmpty()) {
                    if (!state(id).ready) {
                        // Only the standalone import fixture supplies a model archive in a second step.
                        check(phase == provider) { "$phase did not retain a ready model" }
                        val pack = installed.info.packs.single { it.language == if (provider == "vosk") "en-US" else "zh-CN" }
                        await { packages.installModel(item, pack) { activity.cacheDir.resolve("$provider.zip").inputStream() } }
                        expect(InstallationNotice.MODEL_READY)
                    }
                    check(ui { packages.available(item) })
                    check(ui { packages.preparing == null })
                    if (!phase.startsWith("cold-")) {
                        val start = android.os.SystemClock.elapsedRealtime()
                        val prepare = ui {
                            check(session.selectExtension(ExtensionTask.SPEECH, id))
                            check(packages.preparing == id)
                            val job = checkNotNull(packages.prepareSpeech(id))
                            check(packages.prepareSpeech(id) === job)
                            job
                        }
                        runBlocking { withTimeout(30_000) { prepare.join() } }
                        check(ui { !prepare.isCancelled && packages.preparing == null && packages.preparationFailed == null })
                        results.putLong("prepareMs", android.os.SystemClock.elapsedRealtime() - start)
                    }
                    val client = ui { checkNotNull(packages.serviceClient(item)) }
                    ProviderChecks.run(activity, item.manifest, client, provider, results)
                } else {
                    check(!state(id).ready)
                    ExtensionServiceClient(activity, id, installed.revision.toString()).use {
                        ProviderChecks.run(activity, item.manifest, it, provider, results)
                    }
                    val credentials = Accounts(packages.files.directory(id), id)
                    repeat(2) { i ->
                        val fake = Account("test-only-$i", if (provider == "baidu") "fixture" else "", pro = provider == "deepl")
                        await { packages.account(item, fake) }
                        expect(InstallationNotice.SAVED)
                        check(state(id).ready && runBlocking { credentials.current()?.key } == fake.key)
                        check(ui { packages.prepareSpeech(id) == null })
                    }
                    await { packages.account(item, null) }
                    check(!state(id).ready && runBlocking { credentials.current() } == null)
                    await { packages.account(item, Account("test", if (provider == "baidu") "fixture" else "")) }
                    remove(id)
                    val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
                    check(!store.containsAlias("pocketosc.extension.account.v1.$id"))
                }
            }
        }
        results.putString("extensionPackage", phase)
    }
}
