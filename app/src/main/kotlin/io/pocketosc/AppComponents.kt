package io.pocketosc

import android.content.Context
import android.os.Build
import android.util.Log
import io.pocketosc.components.*
import io.pocketosc.pose.poseComponents
import io.pocketosc.translation.QnnAsrNative
import io.pocketosc.translation.qnnAsrComponent
import io.pocketosc.translation.qnnAsrDeviceSupported
import io.pocketosc.translation.translationComponents
import java.io.File

/** Application composition root. New tools contribute catalog entries and their own session adapters. */
internal object AppComponents {
    private var instance: ComponentRepository? = null

    @Synchronized fun get(context: Context): ComponentRepository {
        instance?.let { return it }
        val app = context.applicationContext
        val abiSupported = android.os.Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_64_BIT_ABIS
        val qnnAsr = qnnAsrComponent().let {
            when {
                !abiSupported || !qnnAsrDeviceSupported() -> it.copy(incompatibility = "此语音识别模型仅支持骁龙 8 Elite（SM8750）。")
                !QnnAsrNative.available -> it.copy(incompatibility = "当前应用未包含 QNN 语音识别适配器。")
                else -> it
            }
        }
        val models = poseComponents() + translationComponents().map {
            if (abiSupported) it else it.copy(incompatibility = "离线翻译需要 ARM64 手机和 64 位应用。")
        } + qnnAsr
        val catalog = try {
            val runtimes = RuntimeCatalog.read { name -> app.assets.open(name).use { it.readBytes() } }
            val manufacturer = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MANUFACTURER.lowercase() else ""
            val knownOther = manufacturer.isNotBlank() && manufacturer != "unknown" &&
                !manufacturer.contains("qualcomm") && manufacturer != "qti"
            Catalog(runtimes.map {
                when {
                    !abiSupported -> it.copy(incompatibility = "当前运行库需要 ARM64 手机。")
                    it.id == "qnn" && knownOther -> it.copy(incompatibility = "需要高通 HTP V79，请使用 Full 或 Lite。")
                    else -> it
                }
            } + models)
        } catch (error: Exception) {
            Log.e("PocketOSC", "Invalid runtime catalog", error)
            // Only models relying on the signed runtime catalog must be disabled.
            Catalog(models.map {
                if (it.requires.isEmpty()) it
                else it.copy(requires = emptyList(), incompatibility = "运行库清单验证失败，请重新安装应用。")
            })
        }
        return ComponentRepository(catalog, File(app.noBackupFilesDir, "components"),
            File(app.noBackupFilesDir, "models"), identity = AndroidFileIdentity).also { instance = it }
    }
}
