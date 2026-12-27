package io.pocketosc.translation

import io.pocketosc.components.Artifact
import io.pocketosc.components.Component
import io.pocketosc.components.Kind

internal const val ASR_QNN_COMPONENT = "qwen3-asr-1.7b-qnn-sm8750"
internal val ASR_QNN_SOURCE get() = qnnSource(lite = false, soc = "SM8750")

/** A Hexagon generation can share runtime libraries, but context binaries target one exact SoC. */
internal enum class QnnTarget(val arch: Int) {
    SM8650(75), SM8750(79), SM8850(81), SM8950(85), SM8975(85);

    val bundle get() = "${name.lowercase()}-o3"
    val runtime get() = if (arch == 79) "qnn" else "qnn-v$arch"
}

private fun target(soc: String): QnnTarget? {
    val name = soc.trim().uppercase()
    return QnnTarget.entries.firstOrNull { it.name == name }
}

private fun requireTarget(soc: String) = requireNotNull(target(soc)) { "No QNN speech model for $soc" }
private fun release(lite: Boolean) = if (lite) qnnLiteRelease else qnnFullRelease

internal fun qnnArch(soc: String): Int? = target(soc)?.arch
internal fun qnnRuntimeId(soc: String) = requireTarget(soc).runtime
internal fun qnnComponentId(lite: Boolean, soc: String) = release(lite).id(requireTarget(soc))
internal fun qnnSource(lite: Boolean, soc: String) = release(lite).source(requireTarget(soc))
internal fun qnnAsrComponent(soc: String = "SM8750") = qnnFullRelease.component(requireTarget(soc))
internal fun qnnLiteComponent(soc: String = "SM8750") = qnnLiteRelease.component(requireTarget(soc))

internal class QnnFile(val bytes: Long, val sha256: String)
internal class QnnGraphs(val cnn: QnnFile, val window: QnnFile, val decoder: QnnFile)

/** Sizes and digests are pinned from each bundle's manifest.json and SHA256SUMS. */
internal class QnnRelease(
    private val model: String,
    private val revision: String,
    private val scales: QnnFile,
    private val embeddings: QnnFile,
    private val notice: QnnFile,
    private val graphs: (QnnTarget) -> QnnGraphs,
) {
    private val repository = "https://huggingface.co/Happenmasss/$model-QNN-HTP"

    fun id(target: QnnTarget) = "${model.lowercase()}-qnn-${target.name.lowercase()}"
    fun source(target: QnnTarget) = "$repository/tree/$revision/${target.bundle}"

    fun component(target: QnnTarget): Component {
        val graph = graphs(target)
        val base = "$repository/resolve/$revision/${target.bundle}"
        fun file(name: String, data: QnnFile) = Artifact(name, data.bytes, data.sha256, "$base/$name")

        // File order participates in the installed revision. Keep existing SM8750 installs intact.
        return Component(id(target), "$model · QNN HTP", revision, Kind.MODEL, listOf(
            file("audio_cnn.bin", graph.cnn),
            file("audio_window.bin", graph.window),
            file("decoder.bin", graph.decoder),
            file("embedding-scales.f32", scales),
            file("embedding.int8", embeddings),
            file("mel_filters.f32", QnnFile(102_912L,
                "a3bdc67fe03fb9464ae3dd00533bb422f7530fa6eaf5bdda4faf72c156aad17b")),
            file("prompt_auto_prefix.i32", QnnFile(36L,
                "a27eafe692190601b9b9cd4a7ad2abf2456a3bf66b403111034765875d45ddaf")),
            file("prompt_auto_suffix.i32", QnnFile(24L,
                "14c603bbf502e3ac9b69ce41b1621cac9329404514d982283431fbd438ce5919")),
            file("token_bytes.bin", QnnFile(976_138L,
                "762cbd971ecf612c255ed5ce616bfc530b1ca53a9ab1e86c9c07b80c85a9a393")),
            file("token_offsets.i32", QnnFile(607_748L,
                "052a40fc310f4bdb658fc5c9f715af5a03f80482098b8c454a277f5dab0ec9c7")),
            file("LICENSE", QnnFile(11_358L,
                "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30")),
            file("NOTICE", notice),
        ), requires = listOf(target.runtime))
    }
}

private val qnnFullRelease = QnnRelease(
    model = "Qwen3-ASR-1.7B",
    revision = "538f1c083fc6e00293e0864f74c4d5f842553dbe",
    scales = QnnFile(607_744L,
        "043e444f62ed1494b0be68b00d06b237a535ac2f6c42ff2d18aea238dddefe3f"),
    embeddings = QnnFile(311_164_928L,
        "b70e2fedcb3d96b78f17d570d8f4f75c54a4c32a46a6423bba107642405abf54"),
    notice = QnnFile(271L,
        "93c63985bf97829732f17afd62d4cf7ccc5060c85484812ccde726cd25b15d4e"),
) { target ->
    when (target) {
        QnnTarget.SM8650 -> QnnGraphs(
            cnn = QnnFile(16_585_816L,
                "631e4b791d60549d5a69b4f1ecbd893c98de7ce1c7b5354fa7f3d23648821a0d"),
            window = QnnFile(314_114_600L,
                "7ecf06f0ec1a376ca1ec1fa7856cfc1bf50c0ecfab87578dd9ca66ada5e3b63f"),
            decoder = QnnFile(1_748_566_016L,
                "5a7e3ccea74d13dd72fe12726196a2ebc300f0f5bcfef29e2451e9dd2b05b96e"),
        )
        QnnTarget.SM8750 -> QnnGraphs(
            cnn = QnnFile(16_581_720L,
                "b8b24447d3d519e64a1a48b32a53e45972e7e2a88fc69c72e8c0bc3cadbd6fa3"),
            window = QnnFile(314_110_504L,
                "f3cbe444389a37817fb03de3ecb5be3266b1eec2be127a81e507ea3f6557c96c"),
            decoder = QnnFile(1_748_635_648L,
                "4963da84c6cc39a1dca4cee337458267c20144a94eb45813495f62465b668d1e"),
        )
        QnnTarget.SM8850 -> QnnGraphs(
            cnn = QnnFile(16_589_912L,
                "a8b42f74778b797b79486da8ec0d7ef03a39dd70c5b78674bd3554d4e426d7bf"),
            window = QnnFile(314_393_128L,
                "d41e1ded0baf271d42de57060ef03645c7b8419c32211dfc2a3eaf941a625127"),
            decoder = QnnFile(1_752_866_816L,
                "ef8099712e902069641fab62b4692746942d803c3493193db71948aad9f0547b"),
        )
        QnnTarget.SM8950 -> QnnGraphs(
            cnn = QnnFile(16_601_088L,
                "f33fc27b3f831f4c95ec86680e36e7607f0e2cc468f045a68dbe4e683ebc0e63"),
            window = QnnFile(315_408_384L,
                "e0af43c4f18b6ca4478ce130d4c79ccbfd444e8c4e07ab3a6da3575f7af37c3c"),
            decoder = QnnFile(1_752_756_224L,
                "f0f5ca8ff74759496770876aa617777360e33a3ff7eae8efb424c36d6050c449"),
        )
        QnnTarget.SM8975 -> QnnGraphs(
            cnn = QnnFile(16_588_800L,
                "c6a8b02bc8439ef1a0ceab01208af564537de06877791127722a957b9320fb83"),
            window = QnnFile(314_789_888L,
                "ffea1b9946a01ea83de866dd16734eb2ac71b3efbf54ae2cd932a81b7c29633f"),
            decoder = QnnFile(1_753_571_328L,
                "acab42aa2865d0485b7d6e494736c9679337df3022f996198c18c8cfd40eaefe"),
        )
    }
}
