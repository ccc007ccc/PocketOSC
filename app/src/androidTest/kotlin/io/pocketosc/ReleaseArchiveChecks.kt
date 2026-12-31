package io.pocketosc

import android.Manifest
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Bundle
import java.io.File

/** Let the device parse both signed releases without opening or replacing the user's running app. */
internal object ReleaseArchiveChecks {
    @Suppress("DEPRECATION")
    @JvmStatic fun run(app: Context, results: Bundle) {
        check(app.packageName == "io.pocketosc.check")
        val pm = app.packageManager
        val flags = PackageManager.GET_SIGNING_CERTIFICATES or PackageManager.GET_SERVICES or PackageManager.GET_PERMISSIONS
        fun archive(name: String) = checkNotNull(pm.getPackageArchiveInfo(File(app.cacheDir, name).path, flags))
        val previous = archive("release-previous.apk")
        val current = archive("release-candidate.apk")
        val fixture = pm.getPackageInfo(app.packageName, 0)
        check(previous.packageName == "io.pocketosc" && current.packageName == previous.packageName)
        check(current.longVersionCode > previous.longVersionCode && current.longVersionCode == fixture.longVersionCode)
        check(current.versionName == fixture.versionName)
        check(checkNotNull(previous.signingInfo).apkContentsSigners.single() ==
            checkNotNull(current.signingInfo).apkContentsSigners.single())
        val application = checkNotNull(current.applicationInfo)
        check(application.flags and (ApplicationInfo.FLAG_DEBUGGABLE or ApplicationInfo.FLAG_TEST_ONLY) == 0)
        check(application.minSdkVersion <= Build.VERSION.SDK_INT)
        val permissions = checkNotNull(current.requestedPermissions).toSet()
        check(permissions.containsAll(listOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.WAKE_LOCK,
            Manifest.permission.FOREGROUND_SERVICE, Manifest.permission.FOREGROUND_SERVICE_MICROPHONE)))
        val service = checkNotNull(current.services).single { it.name == "io.pocketosc.service.VoiceTranslationService" }
        check(!service.exported)
        if (Build.VERSION.SDK_INT >= 30) check(service.foregroundServiceType == ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        results.putLong("previousCode", previous.longVersionCode)
        results.putLong("candidateCode", current.longVersionCode)
        results.putString("candidateVersion", current.versionName)
        results.putInt("newPermissions", (permissions - checkNotNull(previous.requestedPermissions).toSet()).size)
        results.putString("sameSigner", "PASS")
        results.putString("captionService", "PASS")
    }
}
