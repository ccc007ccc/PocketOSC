package io.pocketosc.translation

import io.pocketosc.components.Kind
import org.junit.Assert.*
import org.junit.Test

class QnnAsrCatalogTest {
    private data class Bundle(
        val soc: String, val arch: Int, val runtime: String, val fullBytes: Long, val liteBytes: Long,
    )

    private val bundles = listOf(
        Bundle("SM8650", 75, "qnn-v75", 2_392_737_591L, 964_581_715L),
        Bundle("SM8750", 79, "qnn", 2_392_799_031L, 964_598_099L),
        Bundle("SM8850", 81, "qnn-v81", 2_397_321_015L, 966_895_955L),
        Bundle("SM8950", 85, "qnn-v85", 2_398_236_855L, 967_000_659L),
        Bundle("SM8975", 85, "qnn-v85", 2_398_421_175L, 967_193_171L),
    )

    @Test fun bothReleasesPinTheRightFilesAndRuntimeForEveryTarget() {
        val expectedFiles = listOf(
            "audio_cnn.bin", "audio_window.bin", "decoder.bin", "embedding-scales.f32", "embedding.int8",
            "mel_filters.f32", "prompt_auto_prefix.i32", "prompt_auto_suffix.i32", "token_bytes.bin",
            "token_offsets.i32", "LICENSE", "NOTICE",
        )
        assertEquals(bundles.map { it.soc }.toSet(), QnnTarget.entries.map { it.name }.toSet())
        for (bundle in bundles) {
            val soc = bundle.soc
            assertEquals(bundle.arch, qnnArch(soc))
            assertEquals(bundle.runtime, qnnRuntimeId(soc))
            for (lite in listOf(false, true)) {
                val model = if (lite) qnnLiteComponent(soc) else qnnAsrComponent(soc)
                val size = if (lite) "0.6B" else "1.7B"
                val revision = if (lite) "6968a5bdc14af87311f00682f1800619e0b64304"
                    else "538f1c083fc6e00293e0864f74c4d5f842553dbe"
                val repo = "https://huggingface.co/Happenmasss/Qwen3-ASR-$size-QNN-HTP"
                val path = "$revision/${soc.lowercase()}-o3"
                assertEquals("$repo/tree/$path", qnnSource(lite, soc))
                assertEquals("qwen3-asr-${size.lowercase()}-qnn-${soc.lowercase()}", model.id)
                assertEquals(model.id, qnnComponentId(lite, soc))
                assertEquals(revision, model.version)
                assertEquals(Kind.MODEL, model.kind)
                assertEquals(listOf(bundle.runtime), model.requires)
                assertEquals(if (lite) bundle.liteBytes else bundle.fullBytes, model.transferBytes)
                assertEquals(model.transferBytes, model.installedBytes)
                assertEquals(expectedFiles, model.files.map { it.name })
                for (file in model.files) {
                    assertEquals("$repo/resolve/$path/${file.name}", file.url)
                    assertNull(file.slice)
                }
            }
        }
    }

    @Test fun evenTargetsSharingV85RetainSeparateGraphsAndInstallations() {
        val models = bundles.flatMap { listOf(qnnAsrComponent(it.soc), qnnLiteComponent(it.soc)) }
        assertEquals(models.size, models.map { it.id }.distinct().size)
        assertEquals(models.size, models.map { it.revision }.distinct().size)
        for (name in listOf("audio_cnn.bin", "audio_window.bin", "decoder.bin")) {
            val digests = models.map { model -> model.files.single { it.name == name }.digest }
            assertEquals(name, models.size, digests.distinct().size)
        }
    }

    @Test fun sm8750DefaultsAndNormalizedNamesKeepOriginalInstallationIds() {
        assertEquals("qwen3-asr-1.7b-qnn-sm8750", ASR_QNN_COMPONENT)
        assertEquals("qwen3-asr-0.6b-qnn-sm8750", ASR_QNN_LITE_COMPONENT)
        assertEquals(ASR_QNN_COMPONENT, qnnAsrComponent().id)
        assertEquals(ASR_QNN_LITE_COMPONENT, qnnLiteComponent().id)
        assertEquals(ASR_QNN_SOURCE, qnnSource(false, "SM8750"))
        assertEquals(ASR_QNN_LITE_SOURCE, qnnSource(true, "SM8750"))
        assertEquals(qnnAsrComponent(), qnnAsrComponent(" sm8750 "))
        assertEquals(qnnLiteComponent(), qnnLiteComponent("sm8750"))
        assertEquals("4963da84c6cc39a1dca4cee337458267c20144a94eb45813495f62465b668d1e",
            qnnAsrComponent().files.single { it.name == "decoder.bin" }.digest)
        assertEquals("3d82a6dd9d609904b69c6fbb380710ac9f30ad82dc2f9945dec608f41ad3067f",
            qnnLiteComponent().files.single { it.name == "decoder.bin" }.digest)
    }

    @Test fun unknownOrLookalikeChipsNeverSelectAnUnrelatedBundle() {
        for (soc in listOf("", "SM8550", "SM8845", "SM8750-AB", "V85", "MT6991", "SM8750/other")) {
            assertNull(qnnArch(soc))
            assertThrows(IllegalArgumentException::class.java) { qnnRuntimeId(soc) }
            assertThrows(IllegalArgumentException::class.java) { qnnAsrComponent(soc) }
            assertThrows(IllegalArgumentException::class.java) { qnnLiteComponent(soc) }
            assertThrows(IllegalArgumentException::class.java) { qnnSource(lite = true, soc = soc) }
            assertThrows(IllegalArgumentException::class.java) { qnnComponentId(lite = false, soc = soc) }
        }
    }
}
