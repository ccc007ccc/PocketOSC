package io.pocketosc

import android.content.Context
import android.os.Build
import android.util.Log
import io.pocketosc.components.*
import io.pocketosc.pose.poseComponents
import io.pocketosc.translation.*
import java.io.File

/** Application composition root. New tools contribute catalog entries and their own session adapters. */
internal object AppComponents {
    private var instance: ComponentRepository? = null

    @Synchronized fun get(context: Context): ComponentRepository {
        instance?.let { return it }
        val app = context.applicationContext
        val abiSupported = android.os.Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS
        val soc = qnnDeviceSoc
        val profile = soc ?: "SM8750"
        // This second index belongs to the APK signature. Invalid engine metadata
        // must not disable the separately signed tracking and SenseVoice runtimes.
        val adapters = if (!abiSupported) emptyList() else try {
            val index = app.assets.open("inference.txt").bufferedReader().use { it.readText() }
            EngineCatalog.read(index, HexagonKernels.architecture, BuildConfig.QNN_ASR, BuildConfig.HEXAGON)
                .filter { it.id != QNN_ASR_RUNTIME || soc != null }
        } catch (error: Exception) {
            Log.e("PocketOSC", "Invalid inference index", error)
            emptyList()
        }
        val extension = HexagonKernels.architecture?.takeIf {
            BuildConfig.UPSTREAM_HEXAGON && adapters.any { adapter -> adapter.id == GGUF_RUNTIME }
        }?.let { arch ->
            try {
                UpstreamHexagon.read(app.assets.open("hexagon.txt").bufferedReader().use { it.readText() }, arch)
            } catch (error: Exception) {
                Log.e("PocketOSC", "Invalid optional GGML backend index", error)
                null
            }
        }
        val engines = adapters + listOfNotNull(extension)
        fun Component.requiringEngine(id: String): Component =
            if (engines.any { it.id == id }) copy(requires = listOf(id) + requires)
            else copy(incompatibility = "运行库清单验证失败，请重新安装应用。")
        val qnnAsr = listOf(qnnAsrComponent(profile), qnnLiteComponent(profile)).map {
            when {
                !abiSupported || soc == null -> it.copy(incompatibility = "此设备没有匹配的 QNN 语音识别模型。")
                !QnnAsrNative.available -> it.copy(incompatibility = "当前应用未包含 QNN 语音识别适配器。")
                else -> it.requiringEngine(QNN_ASR_RUNTIME)
            }
        }
        val models = poseComponents() + (translationComponents() + textComponents()).map {
            when {
                !abiSupported -> it.copy(incompatibility = "离线翻译需要 ARM64 手机和 64 位应用。")
                it.files.any { file -> file.name.endsWith(".gguf") } -> it.requiringEngine(GGUF_RUNTIME)
                else -> it
            }
        } + qnnAsr
        val catalog = try {
            val runtimes = RuntimeCatalog.read { name -> app.assets.open(name).use { it.readBytes() } }
            val manufacturer = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER.lowercase() else ""
            val arch = if (Build.VERSION.SDK_INT >= 31) HexagonKernels.architectureFor(Build.SOC_MODEL) else null
            val knownOther = manufacturer.isNotBlank() && manufacturer != "unknown" &&
                !manufacturer.contains("qualcomm") && manufacturer != "qti"
            Catalog(runtimes.filter { !it.id.startsWith("qnn-v") || it.id == qnnRuntimeId(profile) }.map {
                when {
                    !abiSupported -> it.copy(incompatibility = "当前运行库需要 ARM64 手机。")
                    it.id == "qnn" && (knownOther || arch != null && arch != 79) ->
                        it.copy(incompatibility = "需要高通 HTP V79，请使用 Full 或 Lite。")
                    else -> it
                }
            } + engines + models)
        } catch (error: Exception) {
            Log.e("PocketOSC", "Invalid runtime catalog", error)
            // Only models relying on the signed runtime catalog must be disabled.
            Catalog(engines + models.map {
                if (it.requires.all { dep -> engines.any { engine -> dep == engine.id } }) it
                else it.copy(requires = emptyList(), incompatibility = "运行库清单验证失败，请重新安装应用。")
            })
        }
        return ComponentRepository(catalog, File(app.noBackupFilesDir, "components"),
            File(app.noBackupFilesDir, "models"), identity = AndroidFileIdentity).also { instance = it }
    }
}
