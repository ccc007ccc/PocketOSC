package io.pocketosc.translation

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.system.Os
import androidx.annotation.Keep
import io.pocketosc.components.ComponentRepository
import io.pocketosc.components.NativeLibraries
import java.util.function.BooleanSupplier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job

@Keep
internal object QnnAsrNative {
    val available = try {
        System.loadLibrary("pocketosc_qnn_asr")
        true
    } catch (_: LinkageError) {
        false
    }

    external fun open(runtime: ByteArray, model: ByteArray, arch: Int): Long
    external fun infer(handle: Long, pcm: ShortArray, warm: Boolean, performance: Boolean, cancelled: BooleanSupplier): ByteArray?
    external fun close(handle: Long)
}

// Select a pinned, SoC-specific context and confirm the DSP generation again at open.
internal val qnnDeviceSoc: String? by lazy {
    if (Build.VERSION.SDK_INT < 31) null else Build.SOC_MODEL.trim().uppercase().takeIf { qnnArch(it) != null }
}

internal fun qnnAsrDeviceSupported() = qnnDeviceSoc != null

/** A graph error must retire the context even when cancellation raced with JNI.
 * Cooperative cancellation returns an empty array and is propagated by the job. */
internal inline fun runQnnRequest(job: Job, infer: (BooleanSupplier) -> ByteArray?): ByteArray {
    val output = checkNotNull(infer(BooleanSupplier { !job.isActive })) { "QNN ASR inference failed" }
    job.ensureActive()
    return output
}

internal class QnnRecognizer(
    context: Context,
    repository: ComponentRepository,
    owner: CoroutineScope,
    private val backend: SpeechBackend = SpeechBackend.QNN,
) : OfflineRecognizer {
    private val power = context.getSystemService(PowerManager::class.java)
    private val native = NativeModel(owner, acquire = {
        check(QnnAsrNative.available && qnnAsrDeviceSupported()) { "QNN ASR unavailable" }
        require(backend.qnn)
        repository.acquire(backend.component)
    }, open = { files ->
        val soc = checkNotNull(qnnDeviceSoc)
        val runtime = files.directory(qnnRuntimeId(soc)).absolutePath
        val model = files.directory(backend.component).absolutePath
        Os.setenv("ADSP_LIBRARY_PATH", "$runtime;/vendor/lib/rfsa/adsp;/vendor/dsp", true)
        NativeLibraries.prepare(files)
        QnnAsrNative.open(runtime.toByteArray(), model.toByteArray(), checkNotNull(qnnArch(soc)))
    }, close = { QnnAsrNative.close(it) })

    override val warmState = native.warmState
    fun unload() = native.unload()
    override suspend fun unloadAndWait() = native.unloadAndWait()
    override fun retainWarm(value: Boolean) = native.retain(value)

    private suspend fun infer(handle: Long, pcm: ShortArray, warmup: Boolean): ByteArray {
        val job = currentCoroutineContext().job
        val turbo = power != null && !power.isPowerSaveMode &&
            Build.VERSION.SDK_INT >= 29 && power.currentThermalStatus <= PowerManager.THERMAL_STATUS_LIGHT
        return runQnnRequest(job) { cancelled ->
            QnnAsrNative.infer(handle, pcm, warmup, turbo, cancelled)
        }
    }

    override suspend fun warm() = native.warm { infer(it, ShortArray(16_000), warmup = true) }

    override suspend fun recognize(segment: AudioSegment): TranslationLine {
        require(segment.pcm.size in 1..16 * 16_000)
        val raw = native.run { infer(it, segment.pcm, warmup = false) }
        return parseQwenTranscript(raw.decodeToString(throwOnInvalidSequence = true))
    }
}
