package io.pocketosc.translation

import androidx.annotation.Keep
import io.pocketosc.components.ComponentRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.ByteArrayOutputStream
import java.io.File

@Keep
internal object CpuNative {
    val available = try { System.loadLibrary("pocketosc_mt"); true } catch (_: LinkageError) { false }
    external fun open(path: ByteArray, projector: ByteArray?, threads: Int, maxSteps: Int): Long
    external fun begin(handle: Long, prompt: ByteArray): Boolean
    external fun audio(handle: Long, pcm: ShortArray): Boolean
    external fun ready(handle: Long): Boolean
    external fun next(handle: Long): ByteArray?
    external fun close(handle: Long)
}

internal val mtLanguages = mapOf("zh" to "中文", "en" to "英语", "ja" to "日语", "ko" to "韩语")

/** CPU model adapter. JNI advances bounded prefill blocks or individual output tokens. */
private class CpuModel(
    repository: ComponentRepository, owner: CoroutineScope,
    component: String, model: String, projector: String? = null,
) {
    private val maxSteps = if (projector == null) 1024 else 256
    private val native = NativeModel(owner, acquire = {
        check(CpuNative.available)
        repository.acquire(component)
    }, open = { files ->
        fun path(name: String) = File(files.directory(component), name).absolutePath.toByteArray()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 6)
        CpuNative.open(path(model), projector?.let(::path), threads, maxSteps)
    }, close = { CpuNative.close(it) })

    val warmState = native.warmState
    fun unload() = native.unload()
    suspend fun unloadAndWait() = native.unloadAndWait()
    fun retain(value: Boolean) = native.retain(value)

    suspend fun warm(begin: (Long) -> Boolean) = native.warm { handle ->
        check(begin(handle))
        currentCoroutineContext().ensureActive()
        checkNotNull(CpuNative.next(handle))
    }

    suspend fun run(begin: (Long) -> Boolean): String {
        val bytes = native.run generate@ { handle ->
            check(begin(handle))
            val output = ByteArrayOutputStream()
            val context = currentCoroutineContext()
            repeat(maxSteps) {
                context.ensureActive()
                val piece = checkNotNull(CpuNative.next(handle))
                if (piece.isEmpty()) {
                    if (!CpuNative.ready(handle)) return@repeat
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

internal class HyTranslator(repository: ComponentRepository, owner: CoroutineScope) : Translator {
    private val model = CpuModel(repository, owner, MT_COMPONENT, MT_FILE)
    fun unload() = model.unload()
    suspend fun unloadAndWait() = model.unloadAndWait()
    fun retainWarm(value: Boolean) = model.retain(value)
    val warmState = model.warmState
    suspend fun warm() = model.warm { CpuNative.begin(it, prompt("Hello.", "zh")) }

    override suspend fun translate(source: TranslationLine, target: String): String {
        require(source.text.isNotBlank() && '\u0000' !in source.text)
        val request = prompt(source.text, target)
        val text = model.run { CpuNative.begin(it, request) }
        check("<｜hy_" !in text)
        return text
    }

    private fun prompt(source: String, target: String): ByteArray =
        "将以下文本翻译为${mtLanguages.getValue(target)}，注意只需要输出翻译后的结果，不要额外解释：\n\n$source".toByteArray()
}

internal class QwenRecognizer(repository: ComponentRepository, owner: CoroutineScope) : OfflineRecognizer {
    private val model = CpuModel(repository, owner, ASR_COMPONENT, ASR_FILE, ASR_PROJECTOR)
    fun unload() = model.unload()
    override suspend fun unloadAndWait() = model.unloadAndWait()
    override fun retainWarm(value: Boolean) = model.retain(value)
    override val warmState = model.warmState
    override suspend fun warm() = model.warm { CpuNative.audio(it, ShortArray(16_000)) }
    override suspend fun recognize(segment: AudioSegment): TranslationLine {
        require(segment.pcm.size in 1..16 * 16000)
        val result = model.run { CpuNative.audio(it, segment.pcm) }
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
