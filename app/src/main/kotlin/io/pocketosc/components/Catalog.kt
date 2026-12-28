package io.pocketosc.components

import java.net.URI
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

private val safeName = Regex("[a-zA-Z0-9][a-zA-Z0-9_.-]{0,127}")
private val sha256 = Regex("[0-9a-f]{64}")

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

/** Raw DEFLATE. A nonzero prefix selects a validated window in a gzip stream. */
internal data class Slice(val offset: Long, val length: Long, val archiveSize: Long, val digest: String,
                          val prefixBytes: Int = 0) {
    init {
        require(length > 0 && archiveSize >= length && offset in 0..(archiveSize - length))
        require(digest.matches(sha256))
        require(prefixBytes in 0..4 * 1024 * 1024)
    }
}

/** Only a catalog entry can name a file or URL. UI and web requests select component IDs. */
internal data class Artifact(val name: String, val bytes: Long, val digest: String, val url: String,
                             val slice: Slice? = null, val engine: EngineArchive? = null) {
    init {
        if (engine == null) {
            val uri = URI(url)
            require(uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.userInfo == null && uri.fragment == null)
        } else require(url == engine.url.orEmpty() && slice?.archiveSize == engine.bytes && slice.prefixBytes == 0)
        require(name.matches(safeName) && !name.endsWith(".part") && !name.endsWith(".tmp"))
        require(bytes > 0 && digest.matches(sha256))
    }
    val transferBytes get() = slice?.length ?: bytes
}

internal enum class Kind { MODEL, RUNTIME }

internal data class Component(val id: String, val title: String, val version: String, val kind: Kind,
                              val files: List<Artifact>, val requires: List<String> = emptyList(),
                              val incompatibility: String = "", val deferredLibraries: Set<String> = emptySet()) {
    init {
        require(id.matches(safeName) && version.matches(safeName) && files.isNotEmpty())
        require(files.map { it.name }.distinct().size == files.size)
        require(files.all { (kind == Kind.RUNTIME) == it.name.endsWith(".so") })
        require(deferredLibraries.all { name -> kind == Kind.RUNTIME && files.any { it.name == name } })
    }
    val transferBytes = files.sumOf { it.transferBytes }
    val installedBytes = files.sumOf { it.bytes }
    // A rebuild with different content never overwrites the last working version.
    val revision = version + "-" + MessageDigest.getInstance("SHA-256").digest(
        files.joinToString("\n") { it.name + " " + it.digest }.toByteArray()).hex().take(16)
}

/** Dependencies precede the consumer. Shared transitive dependencies occur exactly once. */
internal class Catalog(val components: List<Component>) {
    private val entries = components.associateBy { it.id }
    init { require(entries.size == components.size) { "Duplicate component ID" } }
    operator fun get(id: String) = requireNotNull(entries[id]) { "Unknown component: $id" }
    private val plans = entries.keys.associateWith { root ->
        val result = linkedSetOf<String>()
        val path = mutableSetOf<String>()
        fun visit(id: String) {
            if (id in result) return
            require(path.add(id)) { "Dependency cycle at $id" }
            this[id].requires.forEach(::visit)
            path.remove(id)
            result.add(id)
        }
        visit(root)
        result.toList()
    }
    fun plan(id: String) = plans.getValue(id)
    fun consumers(id: String) = entries.keys.filter { it != id && id in plan(it) }
}

/** The trust anchor comes from the signed APK. No network input can extend this list. */
internal object RuntimeCatalog {
    fun read(asset: (String) -> ByteArray): List<Component> {
        val data = asset("runtimes.txt")
        val pem = asset("runtimes.pub").decodeToString().lineSequence().filterNot { it.startsWith("---") }.joinToString("")
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(pem)))
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(key)
        verifier.update(data)
        require(verifier.verify(Base64.getDecoder().decode(asset("runtimes.sig").decodeToString().trim()))) {
            "Runtime catalog signature mismatch"
        }
        val lines = data.decodeToString().trimEnd().lines()
        require(lines.first() == "PocketOSC-v1\tarm64-v8a")
        val groups = lines.drop(1).map { it.split('\t').also { row -> require(row.size == 10) } }.groupBy { it[0] }
        return groups.map { (id, rows) ->
            val files = rows.map { r ->
                Artifact(r[2], r[3].toLong(), r[4], r[5], Slice(r[6].toLong(), r[7].toLong(), r[8].toLong(), r[9]))
            }
            val versions = rows.map { it[1] }.distinct().joinToString("-")
            val (title, requires) = when (id) {
                "litert" -> "LiteRT" to emptyList()
                "mediapipe" -> "MediaPipe" to listOf("litert")
                "onnx" -> "ONNX Runtime" to emptyList()
                "qnn" -> "QNN HTP V79 + EP" to listOf("onnx")
                "qnn-v75", "qnn-v81", "qnn-v85" -> "QNN HTP V${id.takeLast(2)}" to emptyList()
                else -> error("Unregistered runtime: $id")
            }
            // FastRPC and ONNX Runtime open these themselves, outside the Java JNI loader.
            val deferred = when {
                id == "qnn" -> setOf("libQnnHtpV79Skel.so", "libonnxruntime_providers_qnn.so")
                id.startsWith("qnn-v") -> setOf("libQnnHtpV${id.takeLast(2)}Skel.so")
                else -> emptySet()
            }
            Component(id, title, versions, Kind.RUNTIME, files, requires, deferredLibraries = deferred)
        }
    }
}
