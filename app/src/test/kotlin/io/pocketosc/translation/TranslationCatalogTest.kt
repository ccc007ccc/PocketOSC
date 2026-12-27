package io.pocketosc.translation

import io.pocketosc.components.Artifact
import io.pocketosc.components.Catalog
import io.pocketosc.components.Kind
import io.pocketosc.components.RuntimeCatalog
import io.pocketosc.pose.poseComponents
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class TranslationCatalogTest {
    private val catalog = Catalog(RuntimeCatalog.read { File("src/main/assets", it).readBytes() } + translationComponents())

    @Test fun manualTranslationDoesNotNeedSpeechOrTrackingComponents() {
        val mt = catalog[MT_COMPONENT]
        assertEquals(Kind.MODEL, mt.kind)
        assertEquals(listOf(MT_COMPONENT), catalog.plan(MT_COMPONENT))
        assertTrue(poseComponents().none { it.id == mt.id })
        assertEquals("02969629feae5b30a9c084179517a5de188f8862", mt.version)
        assertEquals("https://huggingface.co/tencent/Hy-MT3-1.8B-GGUF/tree/${mt.version}", MT_SOURCE)
        val artifact = mt.files.single()
        assertEquals("Hy-MT3-1.8B-Q4_K_M.gguf", artifact.name)
        assertEquals(1_348_432_160L, artifact.bytes)
        assertEquals("bae6e591103654ff43ef0de7d1492f6e6df1f955505f6bb2cc52e86fc399a942", artifact.digest)
        assertEquals("$MT_SOURCE/$MT_FILE".replace("/tree/", "/resolve/"), artifact.url)
        assertNull(artifact.slice)
    }

    @Test fun speechRecognitionIsOneIndependentTwoFileDownload() {
        val asr = catalog[ASR_COMPONENT]
        assertEquals("qwen3-asr-1.7b", asr.id)
        assertEquals(Kind.MODEL, asr.kind)
        assertEquals(listOf(ASR_COMPONENT), catalog.plan(ASR_COMPONENT))
        assertTrue(poseComponents().none { it.id == asr.id })
        assertTrue(asr.files.first().bytes > Int.MAX_VALUE)
        assertEquals(2_520_744_608L, asr.transferBytes)
        assertEquals(2_520_744_608L, asr.installedBytes)
        assertEquals(3_869_176_768L, asr.installedBytes + catalog[MT_COMPONENT].installedBytes)
    }

    @Test fun speechModelAndAudioProjectorArePinnedToTheSameRevision() {
        val asr = catalog[ASR_COMPONENT]
        val repo = "https://huggingface.co/ggml-org/Qwen3-ASR-1.7B-GGUF"
        val revision = "3b2c29585c2180452ccb14d3b6b58127f352400d"
        assertEquals(revision, asr.version)
        assertEquals("$repo/tree/$revision", ASR_SOURCE)
        assertEquals("Qwen3-ASR-1.7B-Q8_0.gguf", ASR_FILE)
        assertEquals("mmproj-Qwen3-ASR-1.7B-Q8_0.gguf", ASR_PROJECTOR)
        assertEquals(listOf(
            Artifact(ASR_FILE, 2_165_035_232L,
                "cd5f5ce9d7c9c03ff47d54d7f2726e63a39e61e3001640c5d08b6e4d3aed1e6d",
                "$repo/resolve/$revision/$ASR_FILE"),
            Artifact(ASR_PROJECTOR, 355_709_376L,
                "24eaf9a96fa94fe36ed0c1de68d44cccdb3f2229ee614e5b1b5bab951bc37883",
                "$repo/resolve/$revision/$ASR_PROJECTOR")
        ), asr.files)
    }

    @Test fun compactCpuSpeechHasItsOwnPinnedAudioProjectorAndNoExternalDependencies() {
        val asr = catalog[SpeechBackend.CPU_LITE.component]
        val repo = "https://huggingface.co/ggml-org/Qwen3-ASR-0.6B-GGUF"
        val revision = "b98bf4381df3b400b929dcaff0dc83b6dafe221b"
        assertEquals("qwen3-asr-0.6b", asr.id)
        assertEquals(Kind.MODEL, asr.kind)
        assertEquals(listOf(ASR_LITE_COMPONENT), catalog.plan(asr.id))
        assertEquals(revision, asr.version)
        assertEquals("$repo/tree/$revision", ASR_LITE_SOURCE)
        assertEquals("Qwen3-ASR-0.6B-Q8_0.gguf", ASR_LITE_FILE)
        assertEquals("mmproj-Qwen3-ASR-0.6B-Q8_0.gguf", ASR_LITE_PROJECTOR)
        assertEquals(listOf(
            Artifact(ASR_LITE_FILE, 804_749_536L,
                "05c9e10cecb37f6fc0cac0e786195dba82f12c15021f0b8a09473dbf3b6f090d",
                "$repo/resolve/$revision/$ASR_LITE_FILE"),
            Artifact(ASR_LITE_PROJECTOR, 214_392_544L,
                "3b5e371a03e7d14bc1b5a66f38ff3c5eec3a99b3f96deb72b3814da9adafb16d",
                "$repo/resolve/$revision/$ASR_LITE_PROJECTOR")
        ), asr.files)
        assertEquals(1_019_142_080L, asr.transferBytes)
        assertEquals(1_019_142_080L, asr.installedBytes)
        assertEquals(2_367_574_240L, asr.installedBytes + catalog[MT_COMPONENT].installedBytes)
    }

    @Test fun existingBackendPreferencesStillPointToTheSameInstallations() {
        assertEquals(ASR_COMPONENT, SpeechBackend.valueOf("CPU").component)
        assertEquals(ASR_QNN_COMPONENT, SpeechBackend.valueOf("QNN").component)
        assertEquals(SpeechBackend.entries.size, SpeechBackend.entries.map { it.component }.distinct().size)
        assertEquals(SpeechBackend.entries.size, SpeechBackend.entries.map { it.title }.distinct().size)
    }

    @Test fun senseVoiceOnlyNeedsTheSharedOnnxRuntimeAndItsMatchedTokenTable() {
        val asr = catalog[SpeechBackend.SENSE_VOICE.component]
        val repo = "https://huggingface.co/csukuangfj/sherpa-onnx-sense-voice-zh-en-ja-ko-yue-2024-07-17"
        val revision = "2365baeacb507f821a0c8120fcee3d484dba7a07"
        assertEquals("sensevoice-small-int8", asr.id)
        assertEquals(Kind.MODEL, asr.kind)
        assertEquals(listOf("onnx", SENSE_COMPONENT), catalog.plan(asr.id))
        assertEquals(revision, asr.version)
        assertEquals("$repo/tree/$revision", SENSE_SOURCE)
        assertEquals(listOf(
            Artifact("model.int8.onnx", 239_233_841L,
                "c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51",
                "$repo/resolve/$revision/model.int8.onnx"),
            Artifact("tokens.txt", 315_894L,
                "f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc",
                "$repo/resolve/$revision/tokens.txt")
        ), asr.files)
        assertEquals(239_549_735L, asr.transferBytes)
        assertEquals(251_990_441L, asr.transferBytes + catalog["onnx"].transferBytes)
        assertEquals(272_651_863L, asr.installedBytes + catalog["onnx"].installedBytes)
    }
}
