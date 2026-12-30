package io.pocketosc.extensions

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import io.pocketosc.BuildConfig
import io.pocketosc.updates.SemanticVersion
import java.io.File
import java.io.IOException
import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class CheckedExtension(
    val record: ExtensionRecord,
    val descriptor: ExtensionServiceDescriptor,
    val updatedAt: Long,
    val apkPath: String,
)

/** Android boundary. Package scans, downloads and staging run on the install controller's IO dispatcher. */
internal class ExtensionPackageManager(
    private val context: Context,
    private val download: ExtensionDownload = ExtensionDownload(),
) {
    internal val stage = ExtensionStaging(File(context.filesDir, "extension-installs/pending"))
    private val pm get() = context.packageManager
    private val flags = PackageManager.GET_SERVICES or PackageManager.GET_SIGNING_CERTIFICATES

    suspend fun prepare(
        uri: Uri?, entry: ExtensionIndexEntry?, records: List<ExtensionRecord>,
    ): PreparedExtension {
        val job = currentCoroutineContext()
        fun read(input: InputStream): PreparedExtension = stage.prepare(input, entry, { job.ensureActive() }) { info ->
            inspect(info, records, entry)
        }
        if (entry != null) return download.read(entry, ::read)
        require(uri?.scheme == "content")
        return context.contentResolver.openInputStream(requireNotNull(uri))?.use(::read)
            ?: throw IOException("Cannot open extension")
    }

    private fun inspect(
        info: ExtensionPackageInfo, records: List<ExtensionRecord>, entry: ExtensionIndexEntry?,
    ): ExtensionIdentity {
        val manifest = info.manifest
        require(manifest.packageName !in setOf(context.packageName, "io.pocketosc", "io.pocketosc.check", "io.pocketosc.debug"))
        val archive = pm.getPackageArchiveInfo(info.apkFile.absolutePath, flags)
            ?: throw ExtensionApkException("Invalid extension APK")
        ExtensionApkContract.validatePackageInfo(archive, manifest)
        require(checkNotNull(archive.applicationInfo).minSdkVersion <= Build.VERSION.SDK_INT)
        val signer = ExtensionApkContract.signer(archive)
        if (entry != null) require(entry.signerSha256 == signer)
        val identity = ExtensionIdentity(signer, archive.longVersionCode, info.apkSha256)
        checkCandidate(ExtensionRecord(manifest, identity = identity), records)
        return identity
    }

    fun checkCandidate(
        candidate: ExtensionRecord, records: List<ExtensionRecord>, checked: CheckedExtension? = null,
    ): CheckedExtension? {
        val manifest = candidate.manifest
        val identity = requireNotNull(candidate.identity)
        val offer = manifest.offer(records, BuildConfig.VERSION_NAME, identity.signerSha256, available = false)
        require(offer == ExtensionOffer.INSTALL || offer == ExtensionOffer.UPDATE || offer == ExtensionOffer.REINSTALL)
        candidate.checkUpgrade(records.find { it.source == ExtensionSource.PACKAGE && it.manifest.id == manifest.id })
        val existing = installed(manifest) ?: return null
        require(ExtensionApkContract.signer(existing) == identity.signerSha256)
        if (existing.longVersionCode == identity.versionCode) {
            // Explicit import of the very same APK can link an already installed extension.
            return requireNotNull(checkInstalled(candidate, checked))
        }
        require(existing.longVersionCode < identity.versionCode)
        val previous = requireNotNull(existing.versionName)
        require(checkNotNull(SemanticVersion.parse(previous)) < checkNotNull(SemanticVersion.parse(manifest.version)))
        return null
    }

    @Suppress("DEPRECATION")
    fun installed(manifest: ExtensionManifest): PackageInfo? = try {
        pm.getPackageInfo(manifest.packageName, flags)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    /** Reuse a file hash only while Android still reports the same signed installation and source path. */
    fun checkInstalled(record: ExtensionRecord, previous: CheckedExtension? = null): CheckedExtension? = runCatching {
        val identity = record.identity ?: return null
        val manifest = record.manifest
        if (!manifest.compatibleWith(BuildConfig.VERSION_NAME)) return null
        val info = installed(manifest) ?: return null
        val application = info.applicationInfo ?: return null
        if (info.longVersionCode != identity.versionCode || ExtensionApkContract.signer(info) != identity.signerSha256)
            return null
        val descriptor = ExtensionApkContract.validatePackageInfo(info, manifest).copy(serviceUid = application.uid)
        val bindingService = pm.queryIntentServices(
            Intent(ExtensionServiceProtocol.ACTION_BIND).setPackage(manifest.packageName), 0,
        ).any { resolved ->
            val service = resolved.serviceInfo ?: return@any false
            service.packageName == descriptor.packageName && service.name == descriptor.serviceClass &&
                (service.permission == null || context.checkSelfPermission(service.permission) == PackageManager.PERMISSION_GRANTED)
        }
        if (!bindingService) return null
        val validated = CheckedExtension(record.copy(status = ExtensionStatus.INSTALLED),
            descriptor, info.lastUpdateTime, application.sourceDir)
        if (previous != validated) {
            val apk = File(application.sourceDir)
            if (apk.length() !in 1..MAX_EXTENSION_PACKAGE_BYTES || apk.apkDigest() != identity.apkSha256) return null
        }
        validated
    }.getOrNull()

    fun serviceClient(checked: CheckedExtension) = ExtensionServiceClient(context.applicationContext, checked.descriptor,
        stillInstalled = { checkInstalled(checked.record, checked) == checked })

    fun permissionIntent(): Intent? = if (pm.canRequestPackageInstalls()) null
        else Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:${context.packageName}".toUri())

    fun installIntent(prepared: PreparedExtension): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".extension-files", prepared.apkFile)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun uninstallIntent(manifest: ExtensionManifest): Intent = Intent(Intent.ACTION_DELETE, "package:${manifest.packageName}".toUri())

    fun launchIntent(manifest: ExtensionManifest): Intent =
        pm.getLaunchIntentForPackage(manifest.packageName)
            ?: Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${manifest.packageName}".toUri())
}
