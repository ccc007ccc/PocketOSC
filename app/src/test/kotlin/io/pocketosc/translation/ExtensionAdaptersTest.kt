package io.pocketosc.translation

import io.pocketosc.extensions.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionAdaptersTest {
    @Test fun recognizerAdapterUsesTwentyMillisecondPcmFramesAndFinalText() = runBlocking {
        val events = Channel<RecognitionEvent>(Channel.UNLIMITED)
        val sizes = mutableListOf<Int>()
        val session = object : RecognitionSession {
            override val events = events.receiveAsFlow()
            override suspend fun pushAudio(frame: AudioFrame) {
                sizes += frame.pcm16le.size
                events.send(RecognitionEvent.Final("hello"))
            }
            override suspend fun finish() = Unit
            override suspend fun cancel() { events.close() }
        }
        val engine = object : ExtensionRecognizer {
            override suspend fun open(request: RecognitionRequest) = session
        }
        val segment = AudioSegment(1, 1, 0, 20, ShortArray(320), 0, AudioSegment.End.SILENCE)
        val line = ExtensionRecognizerAdapter(engine).recognize(segment)
        assertEquals("hello", line.text)
        assertEquals(listOf(AudioFrame.FRAME_BYTES), sizes)
    }

    @Test fun recognizerAdapterPadsTheLastPartialFrame() = runBlocking {
        val events = Channel<RecognitionEvent>(Channel.UNLIMITED)
        var frames = 0
        val session = object : RecognitionSession {
            override val events = events.receiveAsFlow()
            override suspend fun pushAudio(frame: AudioFrame) {
                frames++
                assertEquals(AudioFrame.FRAME_BYTES, frame.pcm16le.size)
                events.send(RecognitionEvent.Final("ok"))
            }
            override suspend fun finish() = Unit
            override suspend fun cancel() { events.close() }
        }
        val engine = object : ExtensionRecognizer {
            override suspend fun open(request: RecognitionRequest) = session
        }
        val segment = AudioSegment(1, 1, 0, 10, ShortArray(160), 0, AudioSegment.End.HARD_LIMIT)
        assertEquals("ok", ExtensionRecognizerAdapter(engine).recognize(segment).text)
        assertTrue(frames == 1)
    }

    @Test fun recognizerAdapterForwardsPartialResultsAndReturnsOnlyTheFinalResult() = runBlocking {
        val events = Channel<RecognitionEvent>(Channel.UNLIMITED)
        val session = object : RecognitionSession {
            override val events = events.receiveAsFlow()
            override suspend fun pushAudio(frame: AudioFrame) {
                events.send(RecognitionEvent.Partial("hel"))
                events.send(RecognitionEvent.Partial("hello"))
                events.send(RecognitionEvent.Final("Hello."))
            }
            override suspend fun finish() = Unit
            override suspend fun cancel() { events.close() }
        }
        val engine = object : ExtensionRecognizer {
            override suspend fun open(request: RecognitionRequest) = session
        }
        val partials = mutableListOf<TranslationLine>()
        val segment = AudioSegment(1, 1, 0, 20, ShortArray(320), 0, AudioSegment.End.SILENCE)

        val final = ExtensionRecognizerAdapter(engine, language = "en-US").recognize(segment, partials::add)

        assertEquals(listOf("hel", "hello"), partials.map { it.text })
        assertTrue(partials.all { it.language == "en-US" })
        assertEquals("Hello.", final.text)
    }

    @Test fun translatorAdapterMapsLanguageAndTarget() = runBlocking {
        var captured: TranslationRequest? = null
        val engine = object : ExtensionTranslator {
            override suspend fun translate(request: TranslationRequest): TranslationResult {
                captured = request
                return TranslationResult("你好", request.sourceLanguage, request.targetLanguage)
            }
        }
        val result = ExtensionTranslatorAdapter(engine).translate(TranslationLine("en", "hello"), "zh")
        assertEquals("你好", result)
        assertEquals("en", captured?.sourceLanguage)
        assertEquals("zh", captured?.targetLanguage)
    }
}
