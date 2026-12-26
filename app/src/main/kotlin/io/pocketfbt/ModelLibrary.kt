package io.pocketfbt

import android.content.Context
import androidx.compose.runtime.mutableStateMapOf
import io.pocketfbt.pose.DownloadError
import io.pocketfbt.pose.ModelFile
import io.pocketfbt.pose.ModelStore
import io.pocketfbt.pose.PoseModels
import io.pocketfbt.pose.files
import kotlinx.coroutines.*
import java.io.File
import java.io.IOException
import java.net.UnknownHostException

internal enum class ModelPhase { CHECKING, MISSING, DOWNLOADING, PAUSING, VERIFYING, READY, REMOVING, FAILED }

internal data class ModelState(val phase: ModelPhase, val bytes: Long = 0L, val error: String = "") {
    val busy get() = phase == ModelPhase.DOWNLOADING || phase == ModelPhase.VERIFYING || phase == ModelPhase.PAUSING
    val ready get() = phase == ModelPhase.READY
}

/** Process lifetime, no Activity references. Tabs and recreation share a single writer for each model. */
internal class ModelLibrary private constructor(private val directory: File) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val states = mutableStateMapOf<PoseModels, ModelState>()
    private val jobs = mutableMapOf<PoseModels, ModelStore>()

    companion object {
        private var instance: ModelLibrary? = null
        @JvmStatic fun get(context: Context): ModelLibrary = instance
            ?: ModelLibrary(ModelFile.directory(context)).also { instance = it }
    }

    init {
        for (model in PoseModels.values()) {
            states[model] = ModelState(ModelPhase.CHECKING)
            scope.launch { run(model) { it.inspect() } }
        }
    }

    operator fun get(model: PoseModels) = states.getValue(model)
    fun ready(model: PoseModels) = this[model].ready
    val checking get() = states.values.any { it.phase == ModelPhase.CHECKING }
    val readyMask get() = PoseModels.values().sumOf { if (ready(it)) 1 shl it.ordinal else 0 }

    fun download(model: PoseModels) {
        val state = this[model]
        if (model in jobs || state.ready) return
        states[model] = ModelState(ModelPhase.DOWNLOADING, state.bytes)
        scope.launch {
            run(model) { store ->
                store.inspect()
                store.download { bytes, verifying ->
                    withContext(Dispatchers.Main.immediate) {
                        if (this@ModelLibrary[model].phase != ModelPhase.PAUSING) {
                            val phase = if (verifying) ModelPhase.VERIFYING else ModelPhase.DOWNLOADING
                            states[model] = ModelState(phase, bytes)
                        }
                    }
                }
            }
        }
    }

    fun pause(model: PoseModels) {
        if (this[model].phase != ModelPhase.DOWNLOADING) return
        states[model] = this[model].copy(phase = ModelPhase.PAUSING)
        val socket = jobs[model]?.pause() ?: return
        scope.launch(Dispatchers.IO) { socket.disconnect() }
    }

    fun remove(model: PoseModels) {
        if (model in jobs) return
        states[model] = this[model].copy(phase = ModelPhase.REMOVING)
        scope.launch { run(model) { it.remove() } }
    }

    private suspend fun run(model: PoseModels, work: suspend (ModelStore) -> Unit) {
        val store = ModelStore(directory, model.files)
        jobs[model] = store
        val (saved, error) = withContext(Dispatchers.IO) {
            val error = try {
                work(store)
                ""
            } catch (e: DownloadError) {
                e.message.orEmpty()
            } catch (_: UnknownHostException) {
                "无法连接下载源，请检查网络后重试。"
            } catch (_: IOException) {
                "操作中断，请检查网络和存储空间后重试。"
            }
            store.stored() to error
        }
        jobs.remove(model)
        val paused = this[model].phase == ModelPhase.PAUSING
        states[model] = when {
            error.isNotEmpty() && !paused -> ModelState(ModelPhase.FAILED, saved.bytes, error)
            saved.ready -> ModelState(ModelPhase.READY, saved.bytes)
            else -> ModelState(ModelPhase.MISSING, saved.bytes)
        }
    }
}
