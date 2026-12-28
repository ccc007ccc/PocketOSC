package io.pocketosc.translation

import androidx.annotation.Keep
import io.pocketosc.components.ComponentRepository
import io.pocketosc.components.NativeLibraries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File

@Keep
internal object CpuNative {
    external fun open(path: ByteArray, projector: ByteArray?, threads: Int, maxSteps: Int, gpu: Boolean, dspDirectory: ByteArray?): Long
    external fun device(handle: Long): String
    external fun begin(handle: Long, start: ByteArray, prompt: ByteArray, end: ByteArray): Boolean
    external fun audio(handle: Long, pcm: ShortArray): Boolean
    external fun ready(handle: Long): Boolean
    external fun next(handle: Long): ByteArray?
    external fun close(handle: Long)
}

internal val mtLanguages = mapOf("zh" to "中文", "en" to "英语", "ja" to "日语", "ko" to "韩语")

/** One GGUF file set per adapter. JNI advances bounded prefill blocks or individual output tokens. */
private class GgufModel(
    repository: ComponentRepository, owner: CoroutineScope,
    component: String, model: String, projector: String? = null, accelerator: Accelerator? = null,
) {
    private val maxSteps = if (projector == null) 1024 else 256
    @Volatile var loadedDevice = ""
        private set
    private val native = NativeModel<GgufSession>(owner, acquire = {
        repository.acquire(component, HexagonKernels.extension(accelerator?.mode == GgufDevice.HEXAGON))
    }, open = { files ->
        if (accelerator == null) NativeLibraries.prepare(files)
        fun path(name: String) = File(files.directory(component), name).absolutePath
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 6)
        val session = if (accelerator == null) LocalGguf(path(model), projector?.let(::path), threads, maxSteps)
            else RemoteGguf(accelerator, path(model), projector?.let(::path), threads, maxSteps)
        try {
            loadedDevice = session.device
            session
        } catch (failure: Throwable) {
            closeNative(failure) { session.close() }
            throw failure
        }
    }, close = { loadedDevice = ""; it.close() })

    val warmState = native.warmState
    fun unload() = native.unload()
    suspend fun unloadAndWait() = native.unloadAndWait()
    fun retain(value: Boolean) = native.retain(value)

    suspend fun warm(begin: (GgufSession) -> Boolean) = native.warm { handle ->
        check(begin(handle))
        currentCoroutineContext().ensureActive()
        checkNotNull(handle.next())
    }

    suspend fun run(begin: (GgufSession) -> Boolean): String {
        val bytes = native.run generate@ { handle ->
            check(begin(handle))
            val output = ByteArrayOutputStream()
            val context = currentCoroutineContext()
            repeat(maxSteps) {
                context.ensureActive()
                val piece = checkNotNull(handle.next())
                if (piece.isEmpty()) {
                    if (!handle.ready()) return@repeat
                    return@generate output.toByteArray()
                }
                output.write(piece)
                if (output.size() > 16_384) return@generate byteArrayOf()
            }
            byteArrayOf() // No EOG within the budget. Never deliver a truncated result.
        }
        // Reject unusable output outside the model lock. Silence, bad text or a
        // length limit do not justify re-opening a healthy multi-GiB model.
        val text = bytes.decodeToString(throwOnInvalidSequence = true).trim()
        check(text.isNotBlank() && '\u0000' !in text)
        return text
    }
}

internal class GgufTranslator(repository: ComponentRepository, owner: CoroutineScope,
                            choice: TextModel = TextModel.STANDARD, accelerator: Accelerator? = null) : Translator {
    private val model = GgufModel(repository, owner, choice.component, choice.file, accelerator = accelerator)
    val loadedDevice get() = model.loadedDevice
    fun unload() = model.unload()
    suspend fun unloadAndWait() = model.unloadAndWait()
    fun retainWarm(value: Boolean) = model.retain(value)
    val warmState = model.warmState
    suspend fun warm() = model.warm { it.begin(translationPrompt(TranslationLine("en", "Hello."), "zh")) }

    override suspend fun translate(source: TranslationLine, target: String): String {
        val request = translationPrompt(source, target)
        val text = model.run { it.begin(request) }
        check("<｜hy_" !in text && "<|im_" !in text && "<think>" !in text)
        return text
    }
}

internal class QwenRecognizer(repository: ComponentRepository, owner: CoroutineScope,
                              backend: SpeechBackend = SpeechBackend.CPU, accelerator: Accelerator? = null) : OfflineRecognizer {
    private val model = when (backend) {
        SpeechBackend.CPU -> GgufModel(repository, owner, backend.component, ASR_FILE, ASR_PROJECTOR, accelerator)
        SpeechBackend.CPU_LITE -> GgufModel(repository, owner, backend.component, ASR_LITE_FILE, ASR_LITE_PROJECTOR, accelerator)
        else -> error("Qwen GGUF model required")
    }
    val loadedDevice get() = model.loadedDevice
    fun unload() = model.unload()
    override suspend fun unloadAndWait() = model.unloadAndWait()
    override fun retainWarm(value: Boolean) = model.retain(value)
    override val warmState = model.warmState
    override suspend fun warm() = model.warm { it.audio(ShortArray(16_000)) }
    override suspend fun recognize(segment: AudioSegment): TranslationLine {
        require(segment.pcm.size in 1..16 * 16000)
        val result = model.run { it.audio(segment.pcm) }
        return parseQwenTranscript(result)
    }
}

internal fun parseQwenTranscript(result: String): TranslationLine {
    val header = result.substringBefore("<asr_text>", "").trim()
    val language = header.removePrefix("language ").trim().lowercase()
    val tag = when (language) {
        "chinese", "mandarin" -> "zh"
        "cantonese" -> "yue"
        "english" -> "en"
        "japanese" -> "ja"
        "korean" -> "ko"
        "french" -> "fr"
        "spanish" -> "es"
        "german" -> "de"
        "russian" -> "ru"
        else -> "und"
    }
    val text = result.substringAfter("<asr_text>").trim()
    check(text.isNotBlank() && '\u0000' !in text && "<|" !in text && "<asr_text>" !in text)
    check("<asr_text>" in result || !text.startsWith("language ", ignoreCase = true))
    return TranslationLine(tag, text)
}
