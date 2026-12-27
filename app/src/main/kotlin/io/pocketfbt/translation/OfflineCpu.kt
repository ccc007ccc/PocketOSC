package io.pocketfbt.translation

import androidx.annotation.Keep
import io.pocketfbt.components.ComponentFiles
import io.pocketfbt.components.ComponentRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File

@Keep
internal object CpuNative {
    val available = try { System.loadLibrary("pocket_mt"); true } catch (_: LinkageError) { false }
    external fun open(path: ByteArray, projector: ByteArray?, threads: Int): Long
    external fun begin(handle: Long, prompt: ByteArray): Boolean
    external fun audio(handle: Long, pcm: ShortArray): Boolean
    external fun ready(handle: Long): Boolean
    external fun next(handle: Long): ByteArray?
    external fun close(handle: Long)
}

internal val mtLanguages = mapOf("zh" to "中文", "en" to "英语", "ja" to "日语", "ko" to "韩语")

internal enum class WarmState { COLD, LOADING, WARMING, READY, FAILED }

/** One serialized CPU model; the lease covers hashing, mmap, each decode, and native teardown. */
private class CpuModel(
    private val repository: ComponentRepository, private val owner: CoroutineScope,
    private val component: String, private val model: String, private val projector: String? = null,
) {
    private val mutex = Mutex()
    private var handle = 0L
    private var lease: ComponentFiles? = null
    private var idle: Job? = null
    @Volatile private var retained = false
    private val status = MutableStateFlow(WarmState.COLD)
    val warmState = status.asStateFlow()

    init {
        owner.coroutineContext.job.invokeOnCompletion { release() }
    }

    private fun load() {
        if (handle != 0L) return
        status.value = WarmState.LOADING
        check(CpuNative.available)
        val files = repository.acquire(component)
        try {
            fun path(name: String) = File(files.directory(component), name).absolutePath.toByteArray()
            handle = CpuNative.open(path(model), projector?.let(::path), Runtime.getRuntime().availableProcessors().coerceIn(1, 6))
            check(handle != 0L)
            lease = files
        } finally {
            if (handle == 0L) files.close()
        }
    }

    private fun release() {
        if (handle != 0L) CpuNative.close(handle)
        handle = 0L
        lease?.close()
        lease = null
        status.value = WarmState.COLD
    }

    fun unload() { owner.launch { unloadAndWait() } }

    suspend fun unloadAndWait() = withContext(Dispatchers.IO) {
        mutex.withLock { idle?.cancel(); release() }
    }

    fun retain(value: Boolean) {
        if (retained == value) return
        retained = value
        owner.launch(Dispatchers.IO) { mutex.withLock { scheduleIdle() } }
    }

    private fun scheduleIdle() {
        idle?.cancel()
        idle = if (handle != 0L && (!retained || status.value != WarmState.READY)) owner.launch(Dispatchers.IO) {
            delay(60_000)
            mutex.withLock { if (!retained || status.value != WarmState.READY) release() }
        } else null
    }

    private suspend fun <T> use(block: suspend (Long) -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            idle?.cancel()
            val alreadyWarm = status.value == WarmState.READY
            try {
                load()
                ensureActive()
                if (!alreadyWarm) status.value = WarmState.WARMING
                block(handle).also { status.value = WarmState.READY }
            } catch (cancel: CancellationException) {
                if (!alreadyWarm) release()
                throw cancel
            } catch (error: Exception) {
                if (!alreadyWarm) { release(); status.value = WarmState.FAILED }
                throw error
            } finally {
                scheduleIdle()
            }
        }
    }

    suspend fun warm(begin: (Long) -> Boolean) = use { handle ->
        if (status.value != WarmState.READY) {
            check(begin(handle))
            currentCoroutineContext().ensureActive()
            checkNotNull(CpuNative.next(handle))
        }
    }

    suspend fun run(begin: (Long) -> Boolean): String = use { handle ->
        check(begin(handle))
        val output = ByteArrayOutputStream()
        repeat(1024) {
            currentCoroutineContext().ensureActive()
            val bytes = checkNotNull(CpuNative.next(handle))
            if (bytes.isEmpty()) {
                if (!CpuNative.ready(handle)) return@repeat
                val text = output.toByteArray().decodeToString(throwOnInvalidSequence = true).trim()
                check(text.isNotBlank() && '\u0000' !in text)
                return@use text
            }
            output.write(bytes)
            check(output.size() <= 16_384)
        }
        error("Model exceeded generation budget") // never send a truncated result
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
        val text = model.run { CpuNative.begin(it, prompt(source.text, target)) }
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
    val language = result.substringBefore("<asr_text>", "").removePrefix("language ").trim().lowercase()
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
    check(text.isNotBlank() && !text.startsWith("language ") && "<|" !in text)
    return TranslationLine(tag, text)
}
