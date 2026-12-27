package io.pocketfbt.translation

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class OfflineBenchmarkTest {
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
        }, Translator { _, _ -> error("unexpected translation") }, BenchmarkRequest.ASR, pcm, { progress += it }) { clock }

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
        val result = runOfflineBenchmark(Recognizer { error("unexpected recognition") }, Translator { line, target ->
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
}
