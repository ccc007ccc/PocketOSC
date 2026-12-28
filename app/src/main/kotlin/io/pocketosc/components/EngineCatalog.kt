package io.pocketosc.components

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal const val GGUF_RUNTIME = "gguf"
internal const val QNN_ASR_RUNTIME = "qnn-asr"

/**
 * The signed APK pins both the whole offline file and every compressed slice.
 * Only the generated asset can declare a URL, offset, filename or native digest.
 */
internal data class EngineArchive(val name: String, val bytes: Long, val digest: String, val url: String?) {
    init {
        require(bytes in 1..32L * 1024 * 1024 && digest.matches(Regex("[0-9a-f]{64}")))
        require(name == "PocketOSC-engine-${digest.take(12)}-arm64.zip")
        if (url != null) {
            val uri = URI(url)
            require(uri.scheme == "https" && !uri.host.isNullOrEmpty() && uri.rawUserInfo == null &&
                uri.rawQuery == null && uri.rawFragment == null && uri.rawPath.endsWith("/$name"))
        }
    }
}

/** A bounded, transient snapshot. Never unpack using member names from a user-selected ZIP. */
internal class EngineInput private constructor(val archive: EngineArchive, private val data: ByteArray) {
    companion object {
        suspend fun read(archive: EngineArchive, input: InputStream): EngineInput {
            val data = ByteArray(archive.bytes.toInt())
            val digest = MessageDigest.getInstance("SHA-256")
            var at = 0
            while (at < data.size) {
                currentCoroutineContext().ensureActive()
                val count = input.read(data, at, minOf(64 * 1024, data.size - at))
                if (count <= 0) throw IOException("Incomplete runtime archive")
                digest.update(data, at, count)
                at += count
            }
            if (input.read() != -1 || digest.digest().hex() != archive.digest)
                throw IOException("Mismatched runtime archive")
            return EngineInput(archive, data)
        }
    }

    suspend fun copy(file: Artifact, part: File, transfer: Transfer, progress: suspend (Long) -> Unit) {
        require(file.engine == archive)
        val slice = checkNotNull(file.slice)
        // Restart a local slice from the known-good bytes even after an interrupted network transfer.
        part.outputStream().use { output ->
            var done = 0
            while (done < slice.length) {
                transfer.checkActive()
                val size = minOf(64 * 1024, slice.length.toInt() - done)
                output.write(data, slice.offset.toInt() + done, size)
                done += size
            }
            output.fd.sync()
        }
        progress(slice.length)
    }
}

internal object EngineCatalog {
    private val supported = listOf(73, 75, 79, 81, 85)

    /** Only expose the selected SoC kernel. Other processors fetch no DSP binaries. */
    fun read(index: String, arch: Int?, qnn: Boolean, hexagon: Boolean): List<Component> {
        val lines = index.trimEnd('\n').lines()
        val head = lines.first().split('\t')
        require(head.size == 6 && head[0] == "PocketOSC-engines-v1" && head[1] == "arm64-v8a")
        val archive = EngineArchive(head[4], head[3].toLong(), head[2], head[5].takeUnless { it == "-" })
        val names = buildMap {
            put(GGUF_RUNTIME, "libpocketosc_mt.so")
            if (qnn) put(QNN_ASR_RUNTIME, "libpocketosc_qnn_asr.so")
            if (hexagon) for (target in supported) put("gguf-htp-v$target", "libggml-htp-v$target.so")
        }
        require(lines.size == names.size + 1)
        var end = 0L
        val rows = lines.drop(1).associate { line ->
            val cols = line.split('\t')
            require(cols.size == 8 && names[cols[0]] == cols[2])
            val slice = Slice(cols[5].toLong(), cols[6].toLong(), archive.bytes, cols[7])
            require(slice.offset > end)
            end = slice.offset + slice.length
            val size = cols[3].toLong()
            require(size in 1..64L * 1024 * 1024)
            val file = Artifact(cols[2], size, cols[4], archive.url.orEmpty(), slice, archive)
            cols[0] to (cols[1] to file)
        }
        require(rows.keys == names.keys && end < archive.bytes)
        val (version, engine) = rows.getValue(GGUF_RUNTIME)
        val dsp = if (arch == null || !hexagon) null else rows.getValue("gguf-htp-v$arch").also {
            require(it.first == version)
        }.second
        return buildList {
            add(Component(GGUF_RUNTIME, "PocketOSC · GGUF", version, Kind.RUNTIME, listOfNotNull(engine, dsp),
                deferredLibraries = setOfNotNull(dsp?.name)))
            if (qnn) {
                val (release, adapter) = rows.getValue(QNN_ASR_RUNTIME)
                add(Component(QNN_ASR_RUNTIME, "PocketOSC · QNN ASR", release, Kind.RUNTIME, listOf(adapter)))
            }
        }
    }
}
