package io.pocketosc.extensions

import android.content.pm.PackageInfo
import android.content.pm.ServiceInfo
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipFile

internal class ExtensionApkException(message: String) : IllegalArgumentException(message)

/** Checks the parts of an extension APK that can be verified before Android installs it. */
internal object ExtensionApkContract {
    fun validateArchive(apk: File, checkActive: () -> Unit) {
        ZipFile(apk).use { zip ->
            require(zip.size() in 1..32_768)
            val paths = hashSetOf<String>()
            var remaining = MAX_APK_UNCOMPRESSED_BYTES
            var hasNative = false
            var hasArm64 = false
            for (entry in zip.entries()) {
                checkActive()
                val name = entry.name
                require(validArchivePath(name) && paths.add(name)) { "Invalid or duplicate APK path" }
                require(entry.size in 0..minOf(MAX_ENTRY_BYTES, remaining)) { "APK exceeds size limit" }
                remaining -= entry.size
                if (!name.startsWith("lib/") || !name.endsWith(".so")) continue
                require(name.count { it == '/' } == 2)
                hasNative = true
                if (name.startsWith("lib/arm64-v8a/")) {
                    zip.getInputStream(entry).use { validateArm64(it, entry.size) }
                    hasArm64 = true
                }
            }
            require(!hasNative || hasArm64) { "Missing ARM64 libraries" }
            require((zip.getEntry("AndroidManifest.xml")?.size ?: 0) > 0) { "Missing APK manifest" }
        }
    }

    /** Read only the ELF header and program headers. The SDK zipalign check also runs at publication. */
    internal fun validateArm64(input: InputStream, size: Long) {
        val stream = DataInputStream(input)
        fun read(length: Int): ByteBuffer =
            ByteBuffer.wrap(ByteArray(length).also(stream::readFully)).order(ByteOrder.LITTLE_ENDIAN)
        val elf = read(64)
        require(elf.getInt(0) == 0x464c457f && elf[4].toInt() == 2 && elf[5].toInt() == 1)
        require(elf.getShort(16).toInt() == 3 && elf.getShort(18).toInt() == 183)
        val offset = elf.getLong(32)
        val length = elf.getShort(54).toInt()
        val count = elf.getShort(56).toInt()
        require(length == 56 && count in 1..1024 && offset in 64L..65536L && offset + length * count <= size)
        stream.readFully(ByteArray(offset.toInt() - 64))
        var loads = 0
        repeat(count) {
            val header = read(length)
            if (header.getInt(0) != 1) return@repeat
            val fileOffset = header.getLong(8)
            val address = header.getLong(16)
            val align = header.getLong(48)
            require(align >= 16384L && (align and (align - 1)) == 0L && address % align == fileOffset % align)
            require(fileOffset in 0..size && header.getLong(32) in 0..(size - fileOffset))
            loads++
        }
        require(loads > 0)
    }

    fun signer(packageInfo: PackageInfo): String {
        val signer = packageInfo.signingInfo?.apkContentsSigners?.singleOrNull()
            ?: throw ExtensionApkException("Expected one APK signer")
        return MessageDigest.getInstance("SHA-256").digest(signer.toByteArray()).toHexString()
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
        if (!service.exported || !service.enabled || !application.enabled) {
            throw ExtensionApkException("Extension service must be enabled and exported")
        }
        require(packageInfo.longVersionCode > 0)
        return ExtensionServiceDescriptor(packageInfo.packageName, serviceClass, manifest.apiVersion, manifest.id)
    }

    private fun serviceName(service: ServiceInfo, packageName: String): String =
        if (service.name.startsWith('.')) packageName + service.name else service.name

    private const val MAX_ENTRY_BYTES = 600L * 1024 * 1024
    private const val MAX_APK_UNCOMPRESSED_BYTES = 1024L * 1024 * 1024
}
