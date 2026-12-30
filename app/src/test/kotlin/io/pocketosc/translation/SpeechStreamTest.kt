package io.pocketosc.translation

import io.pocketosc.extensions.*
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import org.junit.Assert.*
import org.junit.Test

/** One independent service per capture. Emit a provisional result as soon as the first frame arrives. */
internal class LiveSpeechFixture(private val early: Boolean = false) : ExtensionRecognizer {
    val opens = AtomicInteger()
    val frames = AtomicInteger()
    val finishes = AtomicInteger()
    val cancels = AtomicInteger()
    val adapter = ExtensionRecognizerAdapter(this, "zh", 4_000)
    override suspend fun open(request: RecognitionRequest): RecognitionSession {
        opens.incrementAndGet()
        return object : RecognitionSession {
            val replies = Channel<RecognitionEvent>(Channel.UNLIMITED)
            override val events = replies.receiveAsFlow()
            override suspend fun pushAudio(frame: AudioFrame) {
                if (frames.incrementAndGet() == 1) {
                    replies.send(if (early) RecognitionEvent.Final("提前结束。") else RecognitionEvent.Partial("临时预览。"))
                }
            }
            override suspend fun finish() {
                finishes.incrementAndGet()
                replies.send(RecognitionEvent.Final("确认结果。"))
            }
            override suspend fun cancel() {
                cancels.incrementAndGet()
                replies.close()
            }
        }
    }
}

class SpeechStreamTest {
    @Test fun offlineStreamKeepsWordsAcrossThreeSecondsAndSettlesAtTheNextPause() = runBlocking {
        val streams = mutableListOf<SpeechStream>()
        val live = Segmenter(1, 1, streaming = true, onStream = streams::add, preferPauses = true,
            vad = { if (it[0].toInt() == 0) Vad.SILENCE else Vad.SPEECH })
        repeat(177) { live.push(ShortArray(320) { 500 }, it * 20L) }
        val speech = streams.single()
        assertNull(speech.reason)
        assertEquals(6 * 16_000, speech.reservedSamples)
        repeat(12) { live.push(ShortArray(320), (177 + it) * 20L) }
        assertEquals(AudioSegment.End.SILENCE, speech.reason)
        val frames = mutableListOf<Int>()
        speech.consume { frames.add(it[0].toInt()) }
        assertEquals(List(177) { 500 } + List(6) { 0 }, frames)
        assertNull(live.finish())
        assertEquals(1, streams.size)
        speech.release()
    }

    @Test fun extendedStreamStillCutsAtSixSecondsWithoutLosingItsQuietWindow() = runBlocking {
        val streams = mutableListOf<SpeechStream>()
        val live = Segmenter(1, 1, streaming = true, onStream = streams::add, preferPauses = true,
            vad = { Vad.SPEECH })
        val input = List(349) { if (it == 275) 1 else it + 100 }
        for ((i, value) in input.withIndex()) live.push(ShortArray(320) { value.toShort() }, i * 20L)
        live.finish()
        assertEquals(2, streams.size)
        assertEquals(AudioSegment.End.HARD_LIMIT, streams.first().reason)
        assertEquals(276 * 20L, streams.first().endMs)
        assertEquals(200, streams.last().overlapMs)
        val output = mutableListOf<Int>()
        for (stream in streams) {
            var skip = stream.overlapMs / Segmenter.FRAME_MS
            stream.consume { if (skip-- <= 0) output += it.first().toInt() }
            stream.release()
        }
        assertEquals(input, output)
    }

    @Test fun streamedCutsMatchBatchIncludingPrerollSilenceOverlapAndHardLimits() = runBlocking {
        val streams = mutableListOf<SpeechStream>()
        val segments = mutableListOf<AudioSegment>()
        fun detect(pcm: ShortArray) = if (pcm[0] == 0.toShort()) Vad.SILENCE else Vad.SPEECH
        val batch = Segmenter(1, 1, streaming = true, vad = ::detect)
        val live = Segmenter(1, 1, streaming = true, onStream = streams::add, vad = ::detect)
        val input = buildList {
            repeat(17) { add(0) }
            repeat(15) { add(401) }
            repeat(10) { add(0) }
            repeat(13) { add(402) }
            repeat(20) { add(0) }
            repeat(460) { add(if (it % 143 == 122) 11 else 600 + it) }
            repeat(8) { add(0) }
        }
        for ((index, sample) in input.withIndex()) {
            val frame = ShortArray(320) { sample.toShort() }
            val time = index * 20L
            batch.push(frame, time)?.let(segments::add)
            assertNull(live.push(frame, time))
            frame.fill(0)
        }
        batch.finish()?.let(segments::add)
        assertNull(live.finish())
        assertTrue(streams.size > 3)
        assertEquals(segments.size, streams.size)
        for ((stream, segment) in streams.zip(segments)) {
            val samples = mutableListOf<Short>()
            stream.consume { samples.addAll(it.toList()) }
            assertArrayEquals(segment.pcm, samples.toShortArray())
            assertEquals(segment.startMs, stream.startMs)
            assertEquals(segment.endMs, stream.endMs)
            assertEquals(segment.overlapMs, stream.overlapMs)
            assertEquals(segment.reason, stream.reason)
            stream.release()
        }
    }

    @Test fun noFramesBeforeOnsetOrWhileGameInputIsUnconfirmed() = runBlocking {
        var now = 0L
        val streams = mutableListOf<SpeechStream>()
        var marker = 0
        val gate = MicGate(AudioSource { ShortArray(320) { marker.toShort() } }, { now }, { Vad.SPEECH },
            { error("Unexpected batch") }, {}, {}, streams::add)
        fun feed(count: Int, value: Int) {
            marker = value
            repeat(count) { check(gate.read()); now += 20 }
        }
        gate.start(true)
        feed(4, 111)
        gate.observe(false, now)
        feed(2, 222)
        gate.observe(false, now)
        assertTrue(streams.isEmpty())
        feed(5, 333)
        assertTrue(streams.isEmpty())
        gate.observe(false, now)
        feed(4, 444)
        gate.observe(true, now)
        val heard = mutableListOf<Int>()
        streams.single().consume { heard += it[0].toInt() }
        assertEquals(listOf(222, 222, 333, 333, 333, 333, 333), heard)
        assertEquals(AudioSegment.End.MUTED, streams.single().reason)
        gate.stop()
    }

    @Test fun clearingTheGateCancelsTheRequestAndDiscardsPartialAudio() = runBlocking {
        val fixture = LiveSpeechFixture()
        val read = CompletableDeferred<SpeechStream>()
        val live = Segmenter(1, 1, streaming = true, onStream = { read.complete(it) }, vad = { Vad.SPEECH })
        repeat(4) { live.push(ShortArray(320) { 500 }, it * 20L) }
        val preview = CompletableDeferred<Unit>()
        val result = async { runCatching { fixture.adapter.recognize(read.await()) { preview.complete(Unit) } } }
        withTimeout(2_000) { preview.await() }
        live.clear()
        assertTrue(withTimeout(1_000) { result.await() }.isFailure)
        assertEquals(1, fixture.opens.get())
        assertEquals(0, fixture.finishes.get())
        assertEquals(1, fixture.cancels.get())
    }

    @Test fun aPrematureFinalCannotSettleUnfinishedSpeech() = runBlocking {
        val fixture = LiveSpeechFixture(early = true)
        val stream = SpeechStream(0, 0, 0)
        stream.append(ShortArray(320) { 30 }, 0)
        val result = withTimeout(1_500) { runCatching { fixture.adapter.recognize(stream) {} } }
        assertTrue(result.exceptionOrNull() is ExtensionUnavailableException)
        stream.release()
        assertEquals(1, fixture.opens.get())
        assertEquals(1, fixture.cancels.get())
    }
}
