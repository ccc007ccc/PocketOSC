package io.pocketosc

import androidx.compose.runtime.staticCompositionLocalOf

internal object DeviceProfile {
    @JvmStatic fun isQuest(manufacturer: String, model: String): Boolean {
        val maker = manufacturer.trim()
        val name = model.trim()
        return maker.equals("oculus", ignoreCase = true) ||
            ((maker.equals("meta", ignoreCase = true) || maker.equals("meta platforms", ignoreCase = true)) &&
                (name.startsWith("Quest ", ignoreCase = true) || name.startsWith("Meta Quest ", ignoreCase = true)))
    }

    // The tracker needs a stationary camera pointed at the player. A worn headset cannot supply that view.
    @JvmStatic fun allowsTrackingCamera(quest: Boolean, hasCamera: Boolean) = !quest && hasCamera
}

internal val LocalQuestWindow = staticCompositionLocalOf { false }
