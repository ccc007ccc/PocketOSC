package io.pocketosc.extensions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.IOException
import java.io.FileInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class PreparedExtension(
    val packageInfo: ExtensionPackageInfo,
    val apkFile: File,
    val descriptor: ExtensionServiceDescriptor,
)

/** Owns extension package files and leaves APK installation to Android's system installer. */
internal class ExtensionPackageManager(
    private val context: Context,
    private val validator: ExtensionPackageValidator = ExtensionPackageValidator(),
) {
    private val root get() = File(context.filesDir, "extensions")
    private val clients = ConcurrentHashMap<String, ExtensionServiceClient>()

    suspend fun prepare(uri: Uri): PreparedExtension = withContext(Dispatchers.IO) {
        val packageInfo = context.contentResolver.openInputStream(uri)?.use(validator::validate)
            ?: throw IOException("Cannot open extension package")
        val temporary = writeTemporary(packageInfo.apkBytes)
        val archiveInfo = try {
            context.packageManager.getPackageArchiveInfo(
                temporary.absolutePath,
                PackageManager.GET_SERVICES or PackageManager.GET_META_DATA,
            ) ?: throw ExtensionApkException("Invalid extension APK")
        } finally {
            temporary.delete()
        }
        val descriptor = ExtensionApkContract.validatePackageInfo(archiveInfo, packageInfo.manifest)
        val directory = File(root, packageInfo.manifest.id + "/" + packageInfo.manifest.version)
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create extension directory")
        val apk = File(directory, "extension.apk")
        atomicWrite(apk, packageInfo.apkBytes)
        atomicWrite(File(directory, "manifest.json"), ExtensionManifestJson.encode(packageInfo.manifest).toByteArray())
        packageInfo.iconBytes?.let { atomicWrite(File(directory, "icon.webp"), it) }
        packageInfo.licenses.forEach { (path, bytes) ->
            val target = File(File(directory, "licenses"), path.removePrefix("licenses/"))
            if (!target.canonicalPath.startsWith(File(directory, "licenses").canonicalPath + File.separator)) {
                throw ExtensionPackageException("Unsafe license path")
            }
            atomicWrite(target, bytes)
        }
        PreparedExtension(packageInfo, apk, descriptor)
    }

    fun installIntent(prepared: PreparedExtension): Intent {
        val authority = context.packageName + ".extension-files"
        val uri = FileProvider.getUriForFile(context, authority, prepared.apkFile)
        return Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_NOT_UNKNOWN_SOURCE, true)
        }
    }

    fun uninstallIntent(manifest: ExtensionManifest): Intent = Intent(
        Intent.ACTION_DELETE,
        "package:${manifest.packageName}".toUri(),
    )

    fun installed(manifest: ExtensionManifest): PackageInfo? = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(manifest.packageName, PackageManager.GET_SERVICES or PackageManager.GET_META_DATA)
    }.getOrNull()

    fun validateInstalled(manifest: ExtensionManifest): ExtensionServiceDescriptor? = runCatching {
        val info = installed(manifest) ?: return null
        val descriptor = ExtensionApkContract.validatePackageInfo(info, manifest)
        val bindingService = context.packageManager.queryIntentServices(
            Intent(ExtensionServiceProtocol.ACTION_BIND).setPackage(manifest.packageName),
            0,
        ).any { resolved ->
            val service = resolved.serviceInfo ?: return@any false
            service.packageName == descriptor.packageName &&
                (if (service.name.startsWith('.')) service.packageName + service.name else service.name) == descriptor.serviceClass
        }
        if (!bindingService) return null
        descriptor
    }.getOrNull()

    fun serviceClient(manifest: ExtensionManifest): ExtensionServiceClient? {
        val descriptor = validateInstalled(manifest) ?: return null
        val current = clients[manifest.id]
        if (current != null && current.matches(descriptor)) return current
        current?.close()
        return ExtensionServiceClient(context.applicationContext, descriptor).also { clients[manifest.id] = it }
    }

    fun removeClient(id: String) {
        clients.remove(id)?.close()
    }

    fun close() {
        clients.values.forEach(ExtensionServiceClient::close)
        clients.clear()
    }

    fun reconcile(registry: ExtensionRegistry) {
        registry.installed.toList().forEach { record ->
            val status = if (validateInstalled(record.manifest) != null) ExtensionStatus.INSTALLED
                else ExtensionStatus.UNAVAILABLE
            if (record.status != status) registry.updateStatus(record.manifest.id, status)
        }
        for (directory in root.listFiles().orEmpty().filter(File::isDirectory)) {
            for (versionDirectory in directory.listFiles().orEmpty().filter(File::isDirectory)) {
                val manifestFile = File(versionDirectory, "manifest.json")
                val manifest = try {
                    if (!manifestFile.isFile || manifestFile.length() > 64 * 1024) continue
                    FileInputStream(manifestFile).bufferedReader().use { ExtensionManifestJson.parse(it.readText()) }
                } catch (_: Exception) { continue }
                if (manifest.id != directory.name || validateInstalled(manifest) == null) {
                    versionDirectory.deleteRecursively()
                    continue
                }
                registry.put(ExtensionRecord(manifest))
                deleteStaged(manifest.id)
                break
            }
        }
    }

    suspend fun remove(manifest: ExtensionManifest): Boolean = withContext(Dispatchers.IO) {
        deleteStaged(manifest.id)
        true
    }

    fun deleteStaged(id: String): Boolean {
        val directory = File(root, id)
        return !directory.exists() || directory.deleteRecursively()
    }

    internal fun stagedFile(id: String, version: String): File =
        File(root, "$id/$version/extension.apk")

    private fun writeTemporary(bytes: ByteArray): File {
        val directory = File(context.cacheDir, "extension-validation")
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create validation directory")
        val file = File(directory, UUID.randomUUID().toString() + ".apk")
        atomicWrite(file, bytes)
        return file
    }

    private fun atomicWrite(target: File, bytes: ByteArray) {
        val parent = target.parentFile ?: throw IOException("Extension resource has no parent directory")
        if (!parent.mkdirs() && !parent.isDirectory) {
            throw IOException("Cannot create extension resource directory")
        }
        val temporary = File(parent, target.name + ".tmp")
        temporary.outputStream().use { it.write(bytes) }
        if (!temporary.renameTo(target)) {
            temporary.delete()
            throw IOException("Cannot move extension package into place")
        }
    }
}
