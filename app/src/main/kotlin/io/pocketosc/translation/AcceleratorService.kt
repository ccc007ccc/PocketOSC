package io.pocketosc.translation

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Handler
import android.os.Looper
import android.os.IBinder
import android.os.Process
import io.pocketosc.BuildConfig
import io.pocketosc.AppComponents
import io.pocketosc.components.GGUF_RUNTIME
import io.pocketosc.components.NativeLibraries
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal enum class GgufDevice(val label: String) { CPU("CPU"), VULKAN("GPU"), HEXAGON("NPU") }

internal class Accelerator(val app: Context, val mode: GgufDevice) {
    init { require(mode != GgufDevice.CPU) }
}

// The pinned Vulkan backend requires Vulkan 1.2 and SPIR-V 1.5. Even on a
// matching driver, run a real sample before changing the user's selection.
internal fun Context.hasVulkan() = BuildConfig.VULKAN &&
    packageManager.hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x00402000)

internal interface GgufSession : AutoCloseable {
    val device: String
    fun begin(prompt: TranslationPrompt): Boolean
    fun audio(pcm: ShortArray): Boolean
    fun next(): ByteArray?
    fun ready(): Boolean
}

internal class LocalGguf(model: String, projector: String?, threads: Int, steps: Int,
                         gpu: Boolean = false, dspDirectory: File? = null) : GgufSession {
    private var handle = CpuNative.open(model.toByteArray(), projector?.toByteArray(), threads, steps, gpu,
        dspDirectory?.absolutePath?.toByteArray())
    init { check(handle != 0L) { "Unable to initialize GGUF model" } }
    override val device get() = CpuNative.device(handle)
    override fun begin(prompt: TranslationPrompt) = CpuNative.begin(handle,
        prompt.start.toByteArray(), prompt.text.toByteArray(), prompt.end.toByteArray())
    override fun audio(pcm: ShortArray) = CpuNative.audio(handle, pcm)
    override fun next() = CpuNative.next(handle)
    override fun ready() = CpuNative.ready(handle)
    override fun close() {
        if (handle != 0L) CpuNative.close(handle)
        handle = 0L
    }
}

internal class VulkanService : AcceleratorService("gpu")
internal class HexagonService : AcceleratorService("htp")

/** Private processes keep vendor driver state, allocation failures and timeouts away from the UI. */
internal abstract class AcceleratorService(private val suffix: String) : Service() {
    private val driver = Any()
    private val main = Handler(Looper.getMainLooper())

    override fun onCreate() {
        super.onCreate()
        check(Application.getProcessName() == "$packageName:$suffix")
    }

    // Binder calls run on the worker pool. If a vendor driver never returns,
    // end just this worker process, unblocking every waiting client.
    private inline fun <T> inference(block: () -> T): T = synchronized(driver) {
        val waiting = AtomicBoolean(true)
        val timeout = Runnable {
            if (waiting.getAndSet(false)) Process.killProcess(Process.myPid())
        }
        main.postDelayed(timeout, 90_000L)
        try { block() } finally {
            waiting.set(false)
            main.removeCallbacks(timeout)
        }
    }

    private val sessions = mutableSetOf<Session>()
    private val lock = Any()
    private var stopping = false

    private fun modelPath(path: String): String {
        val file = File(path).canonicalFile
        val root = File(noBackupFilesDir, "components").canonicalFile
        require(file.parentFile?.parentFile?.parentFile == root && file.isFile && file.extension == "gguf")
        return file.path
    }

    private val service = object : IAcceleratorService.Stub() {
        override fun open(model: String, projector: String?, threads: Int, maxSteps: Int): IAcceleratorSession {
            check(Binder.getCallingUid() == Process.myUid())
            val gpu = suffix == "gpu"
            if (gpu) check(hasVulkan())
            require(threads in 1..8 && maxSteps == (if (projector == null) 1024 else 256))
            val session = inference {
                // The parent keeps its lease for the whole IPC session. This process
                // independently verifies and loads the same catalog-pinned runtime.
                val extension = HexagonKernels.extension(!gpu)
                AppComponents.get(this@AcceleratorService).acquire(GGUF_RUNTIME, extension).use { files ->
                    if (!gpu) checkNotNull(HexagonKernels.architecture)
                    NativeLibraries.prepare(files)
                    val path = if (gpu) null else files.directory(extension ?: GGUF_RUNTIME)
                    Session(LocalGguf(modelPath(model), projector?.let(::modelPath), threads, maxSteps, gpu, path))
                }
            }
            synchronized(lock) {
                if (!stopping) {
                    sessions += session
                    return session
                }
            }
            session.release()
            error("Accelerator service closed")
        }
    }

    override fun onBind(intent: Intent): IBinder = service

    private inner class Session(private val native: GgufSession) : IAcceleratorSession.Stub() {
        @Synchronized override fun device() = native.device
        @Synchronized override fun begin(start: ByteArray, prompt: ByteArray, end: ByteArray) = inference {
            native.begin(TranslationPrompt(start.decodeToString(), prompt.decodeToString(), end.decodeToString()))
        }
        @Synchronized override fun audio(samples: ByteArray): Boolean {
            require(samples.size in 2..512_000 && samples.size % 2 == 0)
            val pcm = ShortArray(samples.size / 2)
            try {
                ByteBuffer.wrap(samples).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                return inference { native.audio(pcm) }
            } finally {
                samples.fill(0)
                pcm.fill(0)
            }
        }
        @Synchronized override fun next() = inference { native.next() }
        @Synchronized override fun ready() = native.ready()
        @Synchronized override fun release() {
            inference { native.close() }
            synchronized(lock) { sessions.remove(this) }
        }
    }

    override fun onDestroy() {
        val remaining = synchronized(lock) { stopping = true; sessions.toList() }
        if (remaining.isNotEmpty()) Thread { remaining.forEach { it.release() } }.start()
        super.onDestroy()
    }
}

/** All blocking calls, including bind and close, run inside NativeModel on Dispatchers.IO. */
internal class RemoteGguf(
    accelerator: Accelerator, model: String, projector: String?, threads: Int, steps: Int,
) : GgufSession {
    private val app = accelerator.app.applicationContext
    private val service = CompletableFuture<IAcceleratorService>()
    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service.complete(IAcceleratorService.Stub.asInterface(binder))
        }
        override fun onServiceDisconnected(name: ComponentName) { unavailable() }
        override fun onBindingDied(name: ComponentName) { unavailable() }
        override fun onNullBinding(name: ComponentName) { unavailable() }
        private fun unavailable() { service.completeExceptionally(IllegalStateException("Accelerator unavailable")) }
    }
    private val remote: IAcceleratorSession
    init {
        val worker = when (accelerator.mode) {
            GgufDevice.CPU -> error("CPU uses an in-process session")
            GgufDevice.VULKAN -> VulkanService::class.java
            GgufDevice.HEXAGON -> HexagonService::class.java
        }
        try {
            check(app.bindService(Intent(app, worker), connection, Context.BIND_AUTO_CREATE))
            remote = checkNotNull(service.get(12, TimeUnit.SECONDS).open(model, projector, threads, steps))
        } catch (failure: Throwable) {
            // Android can register the connection even when bindService returns false.
            closeNative(failure) { app.unbindService(connection) }
            throw failure
        }
    }
    override val device get() = remote.device()
    override fun begin(prompt: TranslationPrompt) = remote.begin(prompt.start.toByteArray(),
        prompt.text.toByteArray(), prompt.end.toByteArray())
    override fun audio(pcm: ShortArray): Boolean {
        require(pcm.size in 1..256_000)
        val bytes = ByteArray(pcm.size * 2)
        try {
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
            return remote.audio(bytes)
        } finally { bytes.fill(0) }
    }
    override fun next() = remote.next()
    override fun ready() = remote.ready()
    override fun close() {
        try { remote.release() }
        finally { app.unbindService(connection) }
    }
}
