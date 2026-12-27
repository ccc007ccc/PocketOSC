package io.pocketfbt.translation

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.system.Os
import androidx.annotation.Keep
import io.pocketfbt.components.ComponentFiles
import io.pocketfbt.components.ComponentRepository
import io.pocketfbt.components.NativeLibraries
import java.util.function.BooleanSupplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@Keep
internal object QnnAsrNative {
    val available = try {
        System.loadLibrary("pocket_qnn_asr")
        true
    } catch (_: LinkageError) {
        false
    }

    external fun open(runtime: ByteArray, model: ByteArray): Long
    external fun infer(handle: Long, pcm: ShortArray, warm: Boolean, performance: Boolean, cancelled: BooleanSupplier): ByteArray?
    external fun close(handle: Long)
}

// The current context binary targets only SM8750. open() also verifies the HTP architecture.
internal fun qnnAsrDeviceSupported() = Build.VERSION.SDK_INT >= 31 && Build.SOC_MODEL.equals("SM8750", ignoreCase = true)

internal class QnnRecognizer(
    context: Context,
    private val repository: ComponentRepository,
    private val owner: CoroutineScope,
) : OfflineRecognizer {
    private val power = context.getSystemService(PowerManager::class.java)
    private val mutex = Mutex()
    private var handle = 0L
    private var lease: ComponentFiles? = null
    private var idle: Job? = null
    @Volatile private var retained = false
    private val status = MutableStateFlow(WarmState.COLD)
    override val warmState = status.asStateFlow()

    init {
        owner.coroutineContext.job.invokeOnCompletion { release() }
    }

    private fun load() {
        if (handle != 0L) return
        status.value = WarmState.LOADING
        check(QnnAsrNative.available && qnnAsrDeviceSupported()) { "QNN ASR unavailable" }
        val files = repository.acquire(ASR_QNN_COMPONENT)
        try {
            val runtime = files.directory("qnn").absolutePath
            val model = files.directory(ASR_QNN_COMPONENT).absolutePath
            Os.setenv("ADSP_LIBRARY_PATH", "$runtime;/vendor/lib/rfsa/adsp;/vendor/dsp", true)
            NativeLibraries.prepare(files)
            handle = QnnAsrNative.open(runtime.toByteArray(), model.toByteArray())
            check(handle != 0L) { "Could not open QNN ASR" }
            lease = files
        } finally {
            if (handle == 0L) files.close()
        }
    }

    private fun release() {
        if (handle != 0L) QnnAsrNative.close(handle)
        handle = 0L
        lease?.close()
        lease = null
        status.value = WarmState.COLD
    }

    fun unload() { owner.launch { unloadAndWait() } }

    override suspend fun unloadAndWait() = withContext(Dispatchers.IO) {
        mutex.withLock { idle?.cancel(); release() }
    }

    override fun retainWarm(value: Boolean) {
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

    private suspend fun infer(pcm: ShortArray, warmup: Boolean): ByteArray = withContext(Dispatchers.IO) {
        mutex.withLock {
            val warm = status.value == WarmState.READY
            if (warmup && warm) return@withLock byteArrayOf()
            idle?.cancel()
            try {
                load()
                ensureActive()
                if (!warm) status.value = WarmState.WARMING
                val job = coroutineContext.job
                val turbo = power != null && !power.isPowerSaveMode &&
                    Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus <= PowerManager.THERMAL_STATUS_LIGHT
                val output = QnnAsrNative.infer(handle, pcm, warmup, turbo, BooleanSupplier { !job.isActive })
                ensureActive()
                checkNotNull(output) { "QNN ASR inference failed" }.also { status.value = WarmState.READY }
            } catch (cancel: CancellationException) {
                if (!warm) release()
                throw cancel
            } catch (failure: Exception) {
                release()
                status.value = WarmState.FAILED
                throw failure
            } finally {
                scheduleIdle()
            }
        }
    }

    override suspend fun warm() { infer(ShortArray(16_000), warmup = true) }

    override suspend fun recognize(segment: AudioSegment): TranslationLine {
        require(segment.pcm.size in 1..16 * 16_000)
        val raw = infer(segment.pcm, warmup = false).decodeToString(throwOnInvalidSequence = true)
        return parseQwenTranscript(raw)
    }
}
