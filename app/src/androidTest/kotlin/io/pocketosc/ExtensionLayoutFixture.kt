package io.pocketosc

import io.pocketosc.extensions.*
import io.pocketosc.ui.settings.EXTENSION_UPDATE_NOTICE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** A public-looking catalog in the isolated cache, with no network or PackageInstaller action. */
internal class ExtensionLayoutFixture(private val activity: MainActivity) : AutoCloseable {
    private val source = "https://example.org/pocketosc/catalog/index.json"
    private val tools = activity.tools
    private val cache = FileExtensionIndexCache(activity.cacheDir)
    private val manifest = ExtensionManifest(
        id = "org.example.voice", name = "Example · 中文语音识别与翻译 · Speech recognition and translation",
        description = "A long description used to check wrapping and access to the install controls.",
        packageName = "org.example.voice", serviceClass = "org.example.voice.ProviderService",
        version = "1.1.0", author = "Example", license = "Apache-2.0", minAppVersion = "0.6.7",
        sourceUrl = "https://example.org/voice", languages = listOf("en", "ja", "zh", "ko"),
        capabilities = ExtensionCapability.entries.toSet(), runtimes = ExtensionRuntime.entries.toSet(),
    )

    fun install() {
        check(activity.packageName == "io.pocketosc.check")
        val signer = "a".repeat(64)
        val entry = ExtensionIndexEntry(manifest, "https://example.org/voice.pocketoscx", "b".repeat(64),
            1_000_000L, ExtensionIndexChannel.STABLE, signer, "2026-12-25", listOf("android"))
        cache.write(ExtensionIndexSnapshot(source, listOf(entry), System.currentTimeMillis()))
        tools.extensionIndexes.addSource(source)
        runBlocking {
            withContext(Dispatchers.Main) {
                tools.extensions.put(ExtensionRecord(manifest.copy(version = "1.0.0"), ExtensionStatus.UNAVAILABLE,
                    identity = ExtensionIdentity(signer, 1, "c".repeat(64))))
            }
        }
    }

    fun updateVisible() = tools.settingsNotices.contains(EXTENSION_UPDATE_NOTICE)
    private var removed = false

    fun remove() {
        if (removed) return
        tools.extensionIndexes.removeSource(source)
        removed = true
    }

    override fun close() {
        remove()
        runBlocking { withContext(Dispatchers.Main) { tools.extensions.remove(manifest.id) } }
    }
}
