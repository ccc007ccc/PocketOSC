package io.pocketosc.extensions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.FileInputStream
import java.net.HttpURLConnection
import java.net.URI
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
        prepareValidated(packageInfo)
    }

    /** Downloads an indexed package with a strict byte count and digest before validating it. */
    suspend fun prepare(entry: ExtensionIndexEntry): PreparedExtension {
        val coroutineContext = currentCoroutineContext()
        return withContext(Dispatchers.IO) {
            val packageInfo = downloadAndValidate(entry) { coroutineContext.ensureActive() }
            prepareValidated(packageInfo)
        }
    }

    private fun prepareValidated(packageInfo: ExtensionPackageInfo): PreparedExtension {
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
        return PreparedExtension(packageInfo, apk, descriptor)
    }

    private fun downloadAndValidate(entry: ExtensionIndexEntry, checkActive: () -> Unit): ExtensionPackageInfo {
        val uri = URI(entry.downloadUrl)
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.host.isNullOrBlank() || uri.rawUserInfo != null) {
            throw IOException("Extension package URL must use HTTPS")
        }
        val connection = openHttpsDownload(uri)
        val directory = File(context.cacheDir, "extension-validation")
        if (!directory.mkdirs() && !directory.isDirectory) throw IOException("Cannot create validation directory")
        val file = File(directory, UUID.randomUUID().toString() + ".pocketoscx")
        try {
            val contentLength = connection.contentLengthLong
            if (contentLength >= 0 && contentLength != entry.sizeBytes) {
                throw IOException("Extension package size does not match the index")
            }
            val digest = MessageDigest.getInstance("SHA-256")
            var total = 0L
            FileOutputStream(file).use { output ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    try {
                        while (true) {
                            checkActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (count == 0 || total > entry.sizeBytes - count) {
                                throw IOException("Extension package exceeds its indexed size")
                            }
                            total += count
                            digest.update(buffer, 0, count)
                            output.write(buffer, 0, count)
                        }
                    } finally {
                        buffer.fill(0)
                    }
                }
                output.fd.sync()
            }
            if (total != entry.sizeBytes || digest.digest().joinToString("") { "%02x".format(it) } != entry.sha256) {
                throw IOException("Extension package does not match the indexed size or SHA-256")
            }
            val packageInfo = FileInputStream(file).use(validator::validate)
            if (packageInfo.manifest != entry.manifest) throw IOException("Extension manifest does not match the index")
            return packageInfo
        } finally {
            connection.disconnect()
            file.delete()
        }
    }

    private fun openHttpsDownload(initial: URI): HttpURLConnection {
        var target = initial
        repeat(MAX_REDIRECTS + 1) { attempt ->
            if (!target.scheme.equals("https", ignoreCase = true) || target.host.isNullOrBlank() ||
                target.rawUserInfo != null || target.rawFragment != null) {
                throw IOException("Extension package redirect must use HTTPS")
            }
            val connection = target.toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = DOWNLOAD_CONNECT_TIMEOUT_MS
            connection.readTimeout = DOWNLOAD_READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.requestMethod = "GET"
            connection.setRequestProperty("User-Agent", "PocketOSC-extension-client")
            val status = try { connection.responseCode } catch (error: Exception) {
                connection.disconnect()
                throw error
            }
            if (status in 200..299) return connection
            if (status !in 300..399) {
                connection.disconnect()
                throw IOException("Extension package download returned HTTP $status")
            }
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            if (attempt == MAX_REDIRECTS || location.isNullOrBlank()) {
                throw IOException("Extension package redirect limit reached")
            }
            target = target.resolve(location)
        }
        throw IOException("Extension package redirect limit reached")
    }

    fun installIntent(prepared: PreparedExtension): Intent {
        val authority = context.packageName + ".extension-files"
        val uri = FileProvider.getUriForFile(context, authority, prepared.apkFile)
        @Suppress("DEPRECATION")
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
        descriptor.copy(serviceUid = info.applicationInfo?.uid ?: return null)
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

    private companion object {
        const val DOWNLOAD_CONNECT_TIMEOUT_MS = 8_000
        const val DOWNLOAD_READ_TIMEOUT_MS = 30_000
        const val MAX_REDIRECTS = 5
    }
}
