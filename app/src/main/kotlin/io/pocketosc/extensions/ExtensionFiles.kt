package io.pocketosc.extensions

import io.pocketosc.extension.offline.ModelFiles
import io.pocketosc.extension.offline.ModelPack
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.UUID
import org.json.JSONObject

/** A tiny atomic pointer selects an immutable package. The model and account survive an upgrade. */
internal class InstalledExtension(
    val info: ExtensionPackageInfo,
    val identity: ExtensionIdentity,
    val enabled: Boolean,
    val instance: UUID,
    val revision: UUID,
) {
    val id get() = info.manifest.id
    val record get() = ExtensionRecord(info.manifest, if (enabled) ExtensionStatus.INSTALLED
        else ExtensionStatus.DISABLED, identity = identity)
}

internal class ExtensionFiles(private val root: File) {
    fun directory(id: String): File {
        require(id.matches(Regex("[a-z0-9]+(?:[._-][a-z0-9]+)*")) && id.length <= 96)
        return root.resolve(id)
    }

    fun models(info: ExtensionPackageInfo) =
        ModelFiles(directory(info.manifest.id).resolve("models"), info.packs)

    private fun readPackage(file: File) = file.inputStream().use { readExtension(it) }

    fun read(id: String): InstalledExtension = read(id, directory(id))

    private fun read(id: String, dir: File): InstalledExtension {
        val active = dir.resolve(ACTIVE)
        require(active.isFile && active.length() in 1L..8192L)
        val json = extensionJson(active.readBytes())
        val identity = ExtensionIdentity(json.stringField("sha256"), json.stringField("origin", true).ifEmpty { null })
        val info = readPackage(dir.resolve(identity.sha256 + SUFFIX))
        require(info.digest == identity.sha256 && info.manifest.id == id)
        return InstalledExtension(info, identity, json.opt("enabled") as Boolean,
            UUID.fromString(json.stringField("instance")), UUID.fromString(json.stringField("revision")))
    }

    fun scan(): List<InstalledExtension> = root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }
        .sortedBy { it.name }.mapNotNull { dir ->
            val item = runCatching { read(dir.name) }.getOrNull()
            // Never delete a user's account because a newer or damaged descriptor failed to parse.
            if (item != null) {
                purge(dir, item.identity.sha256)
                cleanModels(item.info)
            } else if (!dir.resolve(ACTIVE).exists()) dir.deleteRecursively()
            item
        }

    fun install(info: ExtensionPackageInfo, origin: String?, hostVersion: String): InstalledExtension {
        val dir = directory(info.manifest.id)
        val previous = if (dir.resolve(ACTIVE).exists()) read(info.manifest.id) else null
        val offer = info.manifest.offer(listOfNotNull(previous?.record), hostVersion, origin, info.digest)
        require(offer == ExtensionOffer.INSTALL || offer == ExtensionOffer.UPDATE || offer == ExtensionOffer.CURRENT)
        check(dir.isDirectory || dir.mkdirs())
        val identity = ExtensionIdentity(info.digest, origin)
        val target = dir.resolve(info.digest + SUFFIX)
        if (previous?.identity != identity) write(target, info.bytes)
        return publish(info, identity, previous?.enabled ?: true, previous?.instance ?: UUID.randomUUID())
    }

    fun refresh(item: InstalledExtension, enabled: Boolean = item.enabled): InstalledExtension {
        require(read(item.id).revision == item.revision)
        return publish(item.info, item.identity, enabled, item.instance)
    }

    private fun publish(info: ExtensionPackageInfo, identity: ExtensionIdentity, enabled: Boolean,
                        instance: UUID): InstalledExtension {
        val dir = directory(info.manifest.id)
        val next = InstalledExtension(info, identity, enabled, instance, UUID.randomUUID())
        val data = JSONObject().put("sha256", identity.sha256).put("enabled", enabled)
            .put("instance", instance.toString()).put("revision", next.revision.toString())
        identity.origin?.let { data.put("origin", it) }
        write(dir.resolve(ACTIVE), data.toString().encodeToByteArray())
        purge(dir, identity.sha256)
        cleanModels(info)
        return next
    }

    private fun cleanModels(info: ExtensionPackageInfo) {
        if (info.packs.isEmpty()) return
        val names = info.packs.map { it.folder }.toSet()
        directory(info.manifest.id).resolve("models").listFiles()?.forEach {
            if (it.name !in names && it.name != ".selected") it.deleteRecursively()
        }
    }

    fun ensureGraph(info: ExtensionPackageInfo, pack: ModelPack) {
        val graph = (info.config as? ProviderConfig.Offline)?.graph ?: return
        val file = models(info).directory(pack).resolve("graph.onnx")
        if (!file.isFile || file.length() != graph.size.toLong() || !file.readBytes().contentEquals(graph)) {
            write(file, graph)
        }
    }

    /** Unpublish before clearing potentially large private files. Resume interrupted removals on launch. */
    fun unpublish(item: InstalledExtension): File {
        require(read(item.id).revision == item.revision)
        val trash = root.resolve(".remove-" + item.id)
        check(!trash.exists())
        Files.move(directory(item.id).toPath(), trash.toPath(), ATOMIC_MOVE)
        return trash
    }

    fun mayHaveAccount(id: String, dir: File): Boolean = runCatching {
        ExtensionRuntime.CLOUD in read(id, dir).info.manifest.runtimes
    }.getOrDefault(true)

    fun removals(): List<Pair<String, File>> = root.listFiles().orEmpty().filter { it.name.startsWith(".remove-") }
        .map { it.name.removePrefix(".remove-") to it }

    private fun purge(dir: File, digest: String) {
        dir.listFiles()?.filter { it.isFile && (it.name.endsWith(".tmp") ||
            it.name.endsWith(SUFFIX) && it.name != digest + SUFFIX) }?.forEach(File::delete)
    }

    private fun write(file: File, bytes: ByteArray) {
        val staging = File.createTempFile("pending-", ".tmp", file.parentFile)
        try {
            staging.outputStream().use { it.write(bytes); it.fd.sync() }
            Files.move(staging.toPath(), file.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        } finally { staging.delete() }
    }

    private companion object {
        const val ACTIVE = "active.json"
        const val SUFFIX = ".pocketoscx"
    }
}
