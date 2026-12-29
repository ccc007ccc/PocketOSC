package io.pocketosc.extensions

import android.content.pm.PackageInfo
import android.content.pm.ServiceInfo
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream

internal class ExtensionApkException(message: String) : IllegalArgumentException(message)

/** Checks the parts of an extension APK that can be verified before Android installs it. */
internal object ExtensionApkContract {
    fun validateArchive(apkBytes: ByteArray, manifest: ExtensionManifest) {
        if (apkBytes.isEmpty()) throw ExtensionApkException("Empty extension APK")
        var hasAndroidManifest = false
        var hasSupportedAbi = false
        val paths = hashSetOf<String>()
        var totalBytes = 0L
        ZipInputStream(ByteArrayInputStream(apkBytes)).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val name = entry.name
                if (name.isBlank() || name.startsWith('/') || name.contains('\\') ||
                    name.split('/').any { it == ".." }) {
                    throw ExtensionApkException("Unsafe APK path")
                }
                if (!paths.add(name)) throw ExtensionApkException("Duplicate APK entry")
                if (name == "AndroidManifest.xml") hasAndroidManifest = true
                if (name.startsWith("lib/arm64-v8a/") && name.endsWith(".so")) hasSupportedAbi = true
                val buffer = ByteArray(16 * 1024)
                var entryBytes = 0L
                while (true) {
                    val read = zip.read(buffer)
                    if (read < 0) break
                    entryBytes += read
                    totalBytes += read
                    if (entryBytes > MAX_ENTRY_BYTES || totalBytes > MAX_APK_UNCOMPRESSED_BYTES) {
                        throw ExtensionApkException("APK contents exceed the size limit")
                    }
                }
            }
        }
        if (!hasAndroidManifest) throw ExtensionApkException("APK has no Android manifest")
        // Java/Kotlin-only extensions do not need a native library. If native code is present,
        // arm64-v8a is the only ABI supported by PocketOSC's current Android builds.
        val hasNativeLibrary = paths.any { it.startsWith("lib/") && it.endsWith(".so") }
        if (hasNativeLibrary && !hasSupportedAbi) {
            throw ExtensionApkException("Extension APK has no arm64-v8a native library")
        }
        if (manifest.packageName.isBlank()) throw ExtensionApkException("Extension package name is blank")
    }

    fun validatePackageInfo(packageInfo: PackageInfo, manifest: ExtensionManifest): ExtensionServiceDescriptor {
        val application = packageInfo.applicationInfo
            ?: throw ExtensionApkException("Extension APK has no application info")
        if (packageInfo.packageName != manifest.packageName || application.packageName != manifest.packageName) {
            throw ExtensionApkException("Extension package name does not match manifest")
        }
        if (packageInfo.versionName != manifest.version) {
            throw ExtensionApkException("Extension APK version does not match manifest")
        }
        val serviceClass = manifest.serviceClass
        if (serviceClass.isBlank()) throw ExtensionApkException("Extension serviceClass is required")
        val service = packageInfo.services.orEmpty().firstOrNull { serviceName(it, packageInfo.packageName) == serviceClass }
            ?: throw ExtensionApkException("Extension service is not declared")
        if (!service.exported) throw ExtensionApkException("Extension service must be exported for binding")
        return ExtensionServiceDescriptor(packageInfo.packageName, serviceClass, manifest.apiVersion, manifest.id)
    }

    private fun serviceName(service: ServiceInfo, packageName: String): String =
        if (service.name.startsWith('.')) packageName + service.name else service.name

    private const val MAX_ENTRY_BYTES = 600L * 1024 * 1024
    private const val MAX_APK_UNCOMPRESSED_BYTES = 1024L * 1024 * 1024
}
