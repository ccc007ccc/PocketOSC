package io.pocketfbt.translation

import androidx.annotation.Keep
import io.pocketfbt.components.ComponentFiles
import io.pocketfbt.components.ComponentRepository
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.ByteArrayOutputStream
import java.io.File

@Keep
internal object HyNative {
    val available = try { System.loadLibrary("pocket_mt"); true } catch (_: LinkageError) { false }
    external fun open(path: ByteArray, threads: Int): Long
    external fun begin(handle: Long, prompt: ByteArray): Boolean
    external fun ready(handle: Long): Boolean
    external fun next(handle: Long): ByteArray?
    external fun close(handle: Long)
}

internal val mtLanguages = mapOf("zh" to "中文", "en" to "英语", "ja" to "日语", "ko" to "韩语")

/** One serialized CPU model; the lease covers hashing, mmap, each decode, and native teardown. */
internal class HyTranslator(private val repository: ComponentRepository, private val owner: CoroutineScope) : Translator {
    private val mutex = Mutex()
    private var handle = 0L
    private var lease: ComponentFiles? = null
    private var idle: Job? = null

    init {
        owner.coroutineContext.job.invokeOnCompletion { release() }
    }

    private fun load() {
        if (handle != 0L) return
        check(HyNative.available)
        val files = repository.acquire(MT_COMPONENT)
        try {
            val file = File(files.directory(MT_COMPONENT), MT_FILE)
            handle = HyNative.open(file.absolutePath.toByteArray(), Runtime.getRuntime().availableProcessors().coerceIn(1, 6))
            check(handle != 0L)
            lease = files
        } finally {
            if (handle == 0L) files.close()
        }
    }

    private fun release() {
        if (handle != 0L) HyNative.close(handle)
        handle = 0L
        lease?.close()
        lease = null
    }

    fun unload() {
        owner.launch(Dispatchers.IO) { mutex.withLock { idle?.cancel(); release() } }
    }

    override suspend fun translate(source: TranslationLine, target: String): String = withContext(Dispatchers.IO) {
        mutex.withLock {
            idle?.cancel()
            try {
                val language = mtLanguages.getValue(target)
                val prompt = "将以下文本翻译为${language}，注意只需要输出翻译后的结果，不要额外解释：\n\n${source.text}"
                load()
                ensureActive()
                check(HyNative.begin(handle, prompt.toByteArray()))
                val output = ByteArrayOutputStream()
                repeat(1024) {
                    ensureActive()
                    val bytes = checkNotNull(HyNative.next(handle))
                    if (bytes.isEmpty()) {
                        if (!HyNative.ready(handle)) return@repeat
                        val text = output.toByteArray().decodeToString(throwOnInvalidSequence = true).trim()
                        check(text.isNotBlank() && '\u0000' !in text && "<｜hy_" !in text)
                        return@withLock text
                    }
                    output.write(bytes)
                    check(output.size() <= 16_384)
                }
                error("Translation exceeded generation budget") // never send a truncated result
            } finally {
                idle = owner.launch(Dispatchers.IO) { delay(60_000); mutex.withLock { release() } }
            }
        }
    }
}
