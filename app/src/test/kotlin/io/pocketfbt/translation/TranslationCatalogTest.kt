package io.pocketfbt.translation

import io.pocketfbt.components.Artifact
import io.pocketfbt.components.Catalog
import io.pocketfbt.components.Kind
import io.pocketfbt.pose.poseComponents
import org.junit.Assert.*
import org.junit.Test

class TranslationCatalogTest {
    private val catalog = Catalog(translationComponents())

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
}
