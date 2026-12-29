package io.pocketosc

import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build

internal enum class DeviceProfile {
    STANDARD, QUEST, PICO, OTHER_HEADSET;

    val headset get() = this != STANDARD

    // Quest has an existing, tested subset of the glass effects. Other headsets
    // use the solid renderer even on firmware with Android 12+ APIs.
    val supportsGlass get() = this == STANDARD || this == QUEST

    // Body tracking needs a stationary view of the player, even when the
    // headset advertises a passthrough camera to Android.
    fun allowsTrackingCamera(hasCamera: Boolean) = !headset && hasCamera

    companion object {
        @JvmStatic fun current(pm: PackageManager, config: Configuration) = detect(
            Build.MANUFACTURER, Build.BRAND, Build.MODEL, config.uiMode,
            pm.hasSystemFeature(PackageManager.FEATURE_VR_HEADTRACKING),
            pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN),
        )

        fun detect(manufacturer: String, brand: String, model: String, uiMode: Int,
                   headTracking: Boolean, touchscreen: Boolean): DeviceProfile {
            val maker = manufacturer.trim().lowercase()
            val name = model.trim().lowercase()
            val vendor = brand.trim().lowercase()
            if (maker == "oculus" || vendor == "oculus" ||
                ((maker == "meta" || maker == "meta platforms" || vendor == "meta") &&
                    (name.startsWith("quest ") || name.startsWith("meta quest ")))) return QUEST

            // Android does not guarantee a particular retail name on every ROM.
            if (picoVendor(maker) || picoVendor(vendor) || name.startsWith("pico 4") ||
                name.startsWith("pico neo") || name.startsWith("pico g3") || name.startsWith("pico space pro")) return PICO
            if (uiMode and Configuration.UI_MODE_TYPE_MASK == Configuration.UI_MODE_TYPE_VR_HEADSET ||
                (headTracking && !touchscreen)) return OTHER_HEADSET
            return STANDARD
        }

        private fun picoVendor(value: String) = value == "pico" || value == "picovr" ||
            value == "pico interactive" || value == "pico technology"
    }
}
