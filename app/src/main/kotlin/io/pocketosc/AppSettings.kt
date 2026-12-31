package io.pocketosc

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast

/** On Quest an unscoped settings intent is intercepted by the Horizon shell. Use
 * Android's exported settings actions, without depending on private class names. */
internal object AppSettings {
    internal fun destinations(device: DeviceProfile, notifications: Boolean): List<String> = buildList {
        if (notifications) add(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        add(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
        if (device == DeviceProfile.QUEST || device == DeviceProfile.PICO) add(Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS)
    }

    internal fun intent(device: DeviceProfile, packageName: String, action: String) = Intent(action).apply {
        if (device == DeviceProfile.QUEST) setPackage("com.android.settings")
        when (action) {
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS -> data = Uri.fromParts("package", packageName, null)
            Settings.ACTION_APP_NOTIFICATION_SETTINGS -> putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        }
    }

    fun open(context: Context, device: DeviceProfile, notifications: Boolean = false,
             packageName: String = context.packageName, launch: (Intent) -> Unit = { context.startActivity(it) }): Boolean {
        for (action in destinations(device, notifications)) {
            try {
                launch(intent(device, packageName, action))
                return true
            } catch (_: ActivityNotFoundException) {
                // Some firmware omits the per-app screen but exposes the app list.
            } catch (_: SecurityException) {
                // A system application can restrict a specific settings activity.
            }
        }
        return false
    }

    @JvmStatic @JvmOverloads
    fun show(context: Context, device: DeviceProfile, notifications: Boolean = false) {
        if (!open(context, device, notifications)) {
            val hint = if (device == DeviceProfile.QUEST) R.string.bg_quest_manual else R.string.bg_missing
            Toast.makeText(context, hint, Toast.LENGTH_LONG).show()
        }
    }
}
