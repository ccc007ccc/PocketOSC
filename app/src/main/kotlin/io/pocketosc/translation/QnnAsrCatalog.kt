package io.pocketosc.translation

import io.pocketosc.components.Artifact
import io.pocketosc.components.Component
import io.pocketosc.components.Kind

internal const val ASR_QNN_COMPONENT = "qwen3-asr-1.7b-qnn-sm8750"
private const val REPOSITORY = "https://huggingface.co/Happenmasss/Qwen3-ASR-1.7B-QNN-HTP"
private const val REVISION = "538f1c083fc6e00293e0864f74c4d5f842553dbe"
private const val BUNDLE = "sm8750-o3"
internal const val ASR_QNN_SOURCE = "$REPOSITORY/tree/$REVISION/$BUNDLE"

internal fun qnnAsrComponent() = Component(
    ASR_QNN_COMPONENT, "Qwen3-ASR-1.7B · QNN HTP", REVISION, Kind.MODEL, listOf(
        qnnArtifact("audio_cnn.bin", 16581720L,
            "b8b24447d3d519e64a1a48b32a53e45972e7e2a88fc69c72e8c0bc3cadbd6fa3"),
        qnnArtifact("audio_window.bin", 314110504L,
            "f3cbe444389a37817fb03de3ecb5be3266b1eec2be127a81e507ea3f6557c96c"),
        qnnArtifact("decoder.bin", 1748635648L,
            "4963da84c6cc39a1dca4cee337458267c20144a94eb45813495f62465b668d1e"),
        qnnArtifact("embedding-scales.f32", 607744L,
            "043e444f62ed1494b0be68b00d06b237a535ac2f6c42ff2d18aea238dddefe3f"),
        qnnArtifact("embedding.int8", 311164928L,
            "b70e2fedcb3d96b78f17d570d8f4f75c54a4c32a46a6423bba107642405abf54"),
        qnnArtifact("mel_filters.f32", 102912L,
            "a3bdc67fe03fb9464ae3dd00533bb422f7530fa6eaf5bdda4faf72c156aad17b"),
        qnnArtifact("prompt_auto_prefix.i32", 36L,
            "a27eafe692190601b9b9cd4a7ad2abf2456a3bf66b403111034765875d45ddaf"),
        qnnArtifact("prompt_auto_suffix.i32", 24L,
            "14c603bbf502e3ac9b69ce41b1621cac9329404514d982283431fbd438ce5919"),
        qnnArtifact("token_bytes.bin", 976138L,
            "762cbd971ecf612c255ed5ce616bfc530b1ca53a9ab1e86c9c07b80c85a9a393"),
        qnnArtifact("token_offsets.i32", 607748L,
            "052a40fc310f4bdb658fc5c9f715af5a03f80482098b8c454a277f5dab0ec9c7"),
        qnnArtifact("LICENSE", 11358L,
            "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"),
        qnnArtifact("NOTICE", 271L,
            "93c63985bf97829732f17afd62d4cf7ccc5060c85484812ccde726cd25b15d4e"),
    ), requires = listOf("qnn"),
)

private fun qnnArtifact(name: String, size: Long, sha256: String) =
    Artifact(name, size, sha256, "$REPOSITORY/resolve/$REVISION/$BUNDLE/$name")
