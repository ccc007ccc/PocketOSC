package io.pocketosc.pose

import com.google.ai.edge.litert.Accelerator
import com.google.ai.edge.litert.CompiledModel
import com.google.ai.edge.litert.TensorBuffer
import io.pocketosc.components.ComponentFiles
import io.pocketosc.components.NativeLibraries
import io.pocketosc.solve.FaceDetail
import java.io.File
import kotlin.math.sqrt

internal interface GlrBackend : AutoCloseable {
    /** Blocking, including both transfers. Coordinates and standard deviations are in crop pixels. */
    @Throws(Exception::class)
    fun infer(rgb: ByteArray, xy: FloatArray, sigma: FloatArray)
}

/** The GPU and CPU options each contain a single LiteRT accelerator. QNN uses its own session. */
private class GlrLite(files: ComponentFiles, device: FaceDevice) : GlrBackend {
    private val model = CompiledModel.create(
        File(files.directory(GLR_MODEL), PoseCatalog.GLR.name).absolutePath,
        CompiledModel.Options(if (device == FaceDevice.GPU) Accelerator.GPU else Accelerator.CPU)
            .apply {
                // Four workers beat both LiteRT's default and eight workers on SM8750.
                if (device == FaceDevice.CPU) cpuOptions = CompiledModel.CpuOptions(
                    numThreads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4))
            }
    )
    private var inputs = emptyList<TensorBuffer>()
    private var outputs = emptyList<TensorBuffer>()

    init {
        try {
            inputs = model.createInputBuffers()
            outputs = model.createOutputBuffers()
            check(inputs.size == 1 && outputs.size == 2)
        } catch (failure: Throwable) {
            close()
            throw failure
        }
    }

    override fun infer(rgb: ByteArray, xy: FloatArray, sigma: FloatArray) {
        inputs.single().writeInt8(rgb)
        model.run(inputs, outputs)
        val points = outputs[0].readFloat()
        val variances = outputs[1].readFloat()
        check(points.size == xy.size && variances.size == sigma.size)
        points.copyInto(xy)
        for (i in sigma.indices) sigma[i] = sqrt(variances[i])
    }

    override fun close() {
        try {
            inputs.forEach { it.close() }
            outputs.forEach { it.close() }
        } finally { model.close() }
    }
}

/** Exactly one backend per user's selection. Never run a benchmark or switch devices on failure. */
internal class GlrRuntime(files: ComponentFiles, val device: FaceDevice) : AutoCloseable {
    private val xy = FloatArray(729 * 2)
    private val sigma = FloatArray(729)
    private val backend: GlrBackend = try {
        if (device == FaceDevice.NPU) {
            check(files.runtimes.any { it.id == "qnn" })
            NativeLibraries.prepare(files)
            GlrHtp(files)
        } else GlrLite(files, device)
    } catch (failure: Exception) {
        throw IllegalStateException("Cannot open GLR on $device", failure)
    }

    fun estimate(rgb: ByteArray): FaceDetail {
        try { backend.infer(rgb, xy, sigma) }
        catch (failure: Exception) { throw IllegalStateException("GLR inference failed on $device", failure) }
        return FaceDetail.measure(xy, sigma)
    }

    override fun close() = backend.close()
}
