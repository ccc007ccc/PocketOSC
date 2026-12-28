package io.pocketosc.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OfflineBenchmarkTest {
    @Test fun everyInstalledModelCanBeChosenWithoutTheOtherTask() {
        for (backend in SpeechBackend.entries) {
            val devices = if (backend.gguf) GgufDevice.entries else listOf(GgufDevice.CPU)
            for (device in devices) {
                val run = BenchmarkSelection(speech = backend, speechDevice = device)
                assertEquals(BenchmarkRequest.ASR, run.request)
                assertTrue(run.available(devices, { it == backend }, { error("Unexpected MT lookup") }))
                assertFalse(run.available(devices, { false }, { true }))
            }
        }
        for (model in TextModel.entries) for (device in GgufDevice.entries) {
            val run = BenchmarkSelection(text = model, textDevice = device)
            assertEquals(BenchmarkRequest.MT, run.request)
            assertTrue(run.available(GgufDevice.entries, { error("Unexpected ASR lookup") }, { it == model }))
            assertFalse(run.available(GgufDevice.entries, { true }, { false }))
        }
    }

    @Test fun bothModelsAndTheirIndependentDevicesMustStillBeReadyAtStart() {
        val run = BenchmarkSelection(SpeechBackend.CPU_LITE, TextModel.LIGHT, GgufDevice.VULKAN, GgufDevice.HEXAGON)
        assertEquals(BenchmarkRequest.SPEECH_TRANSLATION, run.request)
        assertTrue(run.available(GgufDevice.entries, { it == SpeechBackend.CPU_LITE }, { it == TextModel.LIGHT }))
        assertFalse(run.available(GgufDevice.entries, { true }, { it == TextModel.STANDARD }))
        assertFalse(run.available(GgufDevice.entries, { it == SpeechBackend.CPU }, { true }))
        assertFalse(run.available(GgufDevice.entries - GgufDevice.VULKAN, { true }, { true }))
        assertFalse(run.available(GgufDevice.entries - GgufDevice.HEXAGON, { true }, { true }))
        val qnn = run.copy(speech = SpeechBackend.QNN, speechDevice = GgufDevice.CPU)
        assertTrue(qnn.available(GgufDevice.entries - GgufDevice.VULKAN, { it.qnn }, { true }))
    }

    @Test fun emptyRunsAndGgufOverridesForNativeBackendsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { BenchmarkSelection() }
        for (backend in SpeechBackend.entries.filterNot { it.gguf }) {
            for (device in GgufDevice.entries - GgufDevice.CPU) {
                assertThrows(IllegalArgumentException::class.java) {
                    BenchmarkSelection(speech = backend, speechDevice = device)
                }
            }
        }
    }

    @Test fun recognitionOnlyMeasuresAudioWithoutCallingTranslation() = runBlocking {
        var clock = 0L
        val times = listOf(160L, 120L, 90L, 130L)
        val pcm = ShortArray(47_280) { (it % 256).toShort() }
        val progress = mutableListOf<BenchmarkProgress>()
        var calls = 0
        val source = TranslationLine("en", "A blue portal.")
        val result = runOfflineBenchmark(Recognizer {
            assertSame(pcm, it.pcm)
            assertEquals(2_955L, it.endMs)
            clock += times[calls++] * 1_000_000L
            source
        }, null, BenchmarkRequest.ASR, pcm, { progress += it }) { clock }

        assertEquals(4, calls)
        assertEquals(listOf(1, 2, 3, 4), progress.map { it.round })
        assertTrue(progress.all { it.rounds == 4 && it.step == BenchmarkStep.ASR })
        assertEquals(2_955L, result.audioMs)
        assertEquals(source, result.transcript)
        assertNull(result.translation)
        assertNull(result.translated)
        assertEquals(times, result.recognition?.roundsMs)
        assertEquals(160L, result.total.firstMs)
        assertEquals(120L, result.total.repeatMedianMs)
        assertEquals(130L, result.total.repeatMaxMs)
    }

    @Test fun translationOnlyUsesFixedTextAndDoesNotCallRecognition() = runBlocking {
        var calls = 0
        val result = runOfflineBenchmark(null, Translator { line, target ->
            assertEquals(TranslationLine("en", OFFLINE_BENCHMARK_REFERENCE), line)
            assertEquals("zh", target)
            calls++
            "请在蓝色传送门旁边等我。"
        }, BenchmarkRequest.MT)
        assertEquals(4, calls)
        assertNull(result.audioMs)
        assertNull(result.transcript)
        assertNull(result.recognition)
        assertNotNull(result.translation)
        assertEquals("请在蓝色传送门旁边等我。", result.translated)
    }

    @Test fun fullBenchmarkFeedsEveryNewlyRecognizedLineIntoTranslation() = runBlocking {
        var clock = 0L
        var recognized = 0
        val translated = mutableListOf<TranslationLine>()
        val progress = mutableListOf<BenchmarkProgress>()
        val result = runOfflineBenchmark(Recognizer {
            clock += 500_000_000L
            TranslationLine("en", "Phrase " + ++recognized)
        }, Translator { line, target ->
            assertEquals("zh", target)
            translated += line
            clock += 100_000_000L
            "短语 $recognized"
        }, BenchmarkRequest.SPEECH_TRANSLATION, ShortArray(16_000), { progress += it }) { clock }

        assertEquals((1..4).map { TranslationLine("en", "Phrase $it") }, translated)
        assertEquals(List(4) { listOf(BenchmarkStep.ASR, BenchmarkStep.MT) }.flatten(), progress.map { it.step })
        assertEquals(500L, result.recognition?.repeatMedianMs)
        assertEquals(100L, result.translation?.repeatMedianMs)
        assertEquals(600L, result.total.repeatMedianMs)
        assertEquals(translated.last(), result.transcript)
        assertEquals("短语 4", result.translated)
    }

    @Test fun cancelAfterRecognitionDoesNotStartTranslationOrAnotherRound() = runBlocking {
        var calls = 0
        var canceled = false
        val test = launch {
            try {
                runOfflineBenchmark(Recognizer {
                    calls++
                    coroutineContext.cancel()
                    TranslationLine("en", "Canceled")
                }, Translator { _, _ -> error("unexpected translation after cancellation") },
                    BenchmarkRequest.SPEECH_TRANSLATION, ShortArray(16_000))
            } catch (_: CancellationException) {
                canceled = true
            }
        }
        test.join()
        assertEquals(1, calls)
        assertTrue(canceled)
        assertTrue(test.isCancelled)
    }

    @Test fun cancellationAtStageChangeSkipsTranslationAndFinalCancellationDropsResults() = runBlocking {
        var calls = 0
        var published = false
        val atProgress = launch {
            runOfflineBenchmark(Recognizer { TranslationLine("en", "Hello") },
                Translator { _, _ -> calls++; "你好" }, BenchmarkRequest.SPEECH_TRANSLATION, ShortArray(400),
                update = { if (it.step == BenchmarkStep.MT) coroutineContext.cancel() })
            published = true
        }
        atProgress.join()
        assertTrue(atProgress.isCancelled)
        assertEquals(0, calls)
        assertFalse(published)
        val atEnd = launch {
            runOfflineBenchmark(null, Translator { _, _ ->
                if (++calls == OFFLINE_BENCHMARK_ROUNDS) coroutineContext.cancel()
                "你好"
            }, BenchmarkRequest.MT)
            published = true
        }
        atEnd.join()
        assertTrue(atEnd.isCancelled)
        assertEquals(OFFLINE_BENCHMARK_ROUNDS, calls)
        assertFalse(published)
    }
}
