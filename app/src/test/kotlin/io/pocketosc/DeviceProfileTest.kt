package io.pocketosc

import android.content.res.Configuration
import android.provider.Settings
import org.junit.Assert.*
import org.junit.Test

class DeviceProfileTest {
    private fun profile(maker: String = "", model: String = "", brand: String = "", mode: Int = 0,
                        tracking: Boolean = false, touch: Boolean = true) =
        DeviceProfile.detect(maker, brand, model, mode, tracking, touch)

    @Test fun questKeepsItsOwnWindowAndAndroidSettingsRoute() {
        for (device in listOf(profile("Oculus", "Quest 3"), profile("Meta Platforms", "Meta Quest Pro"),
            profile("Meta", "Quest 3S"), profile(brand = "oculus"))) {
            assertEquals(DeviceProfile.QUEST, device)
            assertTrue(device.headset)
            assertFalse(device.allowsTrackingCamera(true))
            assertTrue(device.supportsGlass)
            assertEquals(listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS, Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS), AppSettings.destinations(device, true))
            assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, AppSettings.destinations(device, false).first())
        }
    }

    @Test fun picoDoesNotDependOnAnAndroidVrFeatureOrASpecificChipset() {
        for (device in listOf(profile("Pico Interactive"), profile("PicoVR"), profile(brand = " PICO "),
            profile(model = "PICO 4 Ultra"), profile(model = "Pico Neo3 Pro"), profile(model = "PICO G3"))) {
            assertEquals(DeviceProfile.PICO, device)
            assertTrue(device.headset)
            assertFalse(device.allowsTrackingCamera(true))
            assertFalse(device.supportsGlass)
            assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS), AppSettings.destinations(device, false))
        }
    }

    @Test fun vrConfigurationCanIncludeNightModeAndTrackingIsSupplementary() {
        val night = Configuration.UI_MODE_NIGHT_YES
        assertEquals(DeviceProfile.OTHER_HEADSET, profile(mode = Configuration.UI_MODE_TYPE_VR_HEADSET or night))
        assertEquals(DeviceProfile.OTHER_HEADSET, profile(tracking = true, touch = false))
        assertEquals(DeviceProfile.STANDARD, profile(mode = Configuration.UI_MODE_TYPE_NORMAL or night, tracking = true))
        assertEquals(DeviceProfile.STANDARD, profile(mode = Configuration.UI_MODE_TYPE_TELEVISION, touch = false))
    }

    @Test fun ordinaryDevicesRetainThePhoneCameraAndSystemSettings() {
        for (device in listOf(profile("OnePlus", "PJZ110"), profile("Meta", "Tablet"),
            profile("ByteDance", "Phone"), profile("PicoMobile", "Picophone"))) {
            assertEquals(DeviceProfile.STANDARD, device)
            assertTrue(device.allowsTrackingCamera(true))
            assertFalse(device.allowsTrackingCamera(false))
            assertTrue(device.supportsGlass)
            assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), AppSettings.destinations(device, false))
        }
    }
}
