package io.pocketosc.components

internal const val GGUF_HTP_RUNTIME = "gguf-htp"

/** Public llama.cpp Android release, matching the exact revision used by the JNI bridge.
 * This optional component has no dependency edge from CPU or GPU models. */
internal object UpstreamHexagon {
    private const val tag = "b13726"
    const val source = "https://github.com/ggml-org/llama.cpp/releases/tag/$tag"
    private const val url = "https://github.com/ggml-org/llama.cpp/releases/download/$tag/" +
        "llama-$tag-bin-android-arm64-snapdragon.tar.gz"
    private val chips = listOf(73, 75, 79, 81, 85)

    fun read(index: String, arch: Int): Component {
        require(arch in chips)
        val lines = index.trimEnd('\n').lines()
        val head = lines.first().split('\t')
        require(head.size == 5 && head[0] == "PocketOSC-hexagon-v1" && head[1] == tag && head[4] == url)
        val size = head[2].toLong()
        require(size in 1..128L * 1024 * 1024 && head[3].matches(Regex("[0-9a-f]{64}")))
        val names = listOf("libggml-base.so", "libggml-hexagon.so") + chips.map { "libggml-htp-v$it.so" }
        require(lines.size == names.size + 1)
        val all = names.mapIndexed { i, name ->
            val row = lines[i + 1].split('\t')
            require(row.size == 7 && row.first() == name)
            val slice = Slice(row[3].toLong(), row[4].toLong(), size, row[5], row[6].toInt())
            val bytes = row[1].toLong()
            require(slice.prefixBytes > 0 && slice.length <= 8 * 1024 * 1024 && bytes in 1..16L * 1024 * 1024)
            Artifact(name, bytes, row[2], url, slice)
        }
        val files = all.take(2) + all.single { it.name == "libggml-htp-v$arch.so" }
        // The service loads the backend and its support library by absolute path.
        // Only the DSP driver may open the HTP program.
        return Component(GGUF_HTP_RUNTIME, "llama.cpp · Hexagon V$arch", tag, Kind.RUNTIME, files,
            deferredLibraries = files.map { it.name }.toSet())
    }
}
