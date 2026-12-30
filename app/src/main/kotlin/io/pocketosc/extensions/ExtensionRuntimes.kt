package io.pocketosc.extensions

import android.content.Context
import io.pocketosc.components.*
import java.io.File
import kotlinx.coroutines.*

/** Runtime URLs and digests are part of the signed app. A catalog cannot change these. */
internal class ExtensionRuntimes(private val context: Context) {
    private val onnx by lazy {
        RuntimeCatalog.read { context.assets.open(it).use { stream -> stream.readBytes() } }.single { it.id == "onnx" }
    }

    private val vosk by lazy {
        val maven = "https://repo.maven.apache.org/maven2"
        val jna = Artifact("libjnidispatch.so", 176_520, "abc26e994517bcaa3309acdb0a27373864086c7569c89d3087b8626fada9ef06",
            "$maven/net/java/dev/jna/jna/5.19.1/jna-5.19.1.aar",
            Slice(205_999, 43_204, 525_093, "ae68de2ffe1b11af9ab7b5e044ccf81a20585623609dd22383cc8138d03186f8"))
        val lib = Artifact("libvosk.so", 10_042_800, "06965ebb4e5eb3a9e4a815755e178d9553392e3fe8d3d368ac46952ad3694173",
            "$maven/com/alphacephei/vosk-android/0.3.75/vosk-android-0.3.75.aar",
            Slice(16_740, 3_264_792, 13_472_638, "0c1a942a26a95043efb583696ff5e71b781d1b3422de6946415294fd1018e540"))
        Component("vosk", "Vosk", "0.3.75", Kind.RUNTIME, listOf(jna, lib))
    }

    private fun runtime(info: ExtensionPackageInfo) = when (info.manifest.engine) {
        "wetype-ctc" -> onnx
        "vosk" -> vosk
        else -> error("No offline runtime")
    }

    private fun store(info: ExtensionPackageInfo, dir: File) = ComponentStore(dir, runtime(info), identity = null)
    fun installed(info: ExtensionPackageInfo, dir: File) = store(info, dir).verified()

    suspend fun install(info: ExtensionPackageInfo, dir: File, progress: (Int) -> Unit) = coroutineScope {
        val transfer = Transfer()
        val stop = launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { transfer.stop()?.disconnect() }
        }
        try {
            val files = store(info, dir)
            check(files.install(transfer) { bytes, _ ->
                ensureActive()
                progress((bytes * 100 / files.spec.transferBytes).toInt())
            }.ready)
        } finally { stop.cancel() }
    }

    fun prepare(info: ExtensionPackageInfo, dir: File): File {
        val spec = runtime(info)
        val repository = ComponentRepository(Catalog(listOf(spec)), dir, identity = null)
        return repository.acquire(spec.id).use { files ->
            if (spec.id == "onnx") NativeLibraries.prepare(files)
            files.directory(spec.id)
        }
    }
}
