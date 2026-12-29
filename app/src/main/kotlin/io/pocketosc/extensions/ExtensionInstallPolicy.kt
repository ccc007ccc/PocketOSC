package io.pocketosc.extensions

import io.pocketosc.updates.SemanticVersion
import org.json.JSONObject

/** Identifies the exact signed APK accepted for a package route. Stored independently of the catalog. */
data class ExtensionIdentity(val signerSha256: String, val versionCode: Long, val apkSha256: String) {
    init {
        require(SHA256_HEX.matches(signerSha256) && SHA256_HEX.matches(apkSha256))
        require(versionCode > 0)
    }

    internal fun json(): JSONObject = JSONObject().put("signer", signerSha256)
        .put("versionCode", versionCode).put("apk", apkSha256)

    internal companion object {
        fun parse(json: JSONObject) = ExtensionIdentity(json.stringField("signer"), json.getLong("versionCode"),
            json.stringField("apk"))
    }
}

internal enum class ExtensionOffer { INSTALL, UPDATE, REINSTALL, CURRENT, INCOMPATIBLE, CONFLICT, OLDER, ARCHIVED }

/** The same decision is used for catalog actions, manual imports and recovery after a restart. */
internal fun ExtensionManifest.offer(
    records: List<ExtensionRecord>,
    hostVersion: String,
    signer: String? = null,
    available: Boolean = true,
): ExtensionOffer {
    if (!compatibleWith(hostVersion)) return ExtensionOffer.INCOMPATIBLE
    val packages = records.filter { it.source == ExtensionSource.PACKAGE }
    if (packages.any { it.manifest.packageName == packageName && it.manifest.id != id }) return ExtensionOffer.CONFLICT
    val previous = packages.find { it.manifest.id == id } ?: return ExtensionOffer.INSTALL
    if (previous.manifest.packageName != packageName ||
        signer != null && previous.identity != null && previous.identity.signerSha256 != signer) {
        return ExtensionOffer.CONFLICT
    }
    val order = checkNotNull(SemanticVersion.parse(version))
        .compareTo(checkNotNull(SemanticVersion.parse(previous.manifest.version)))
    return when {
        order < 0 -> ExtensionOffer.OLDER
        order > 0 -> ExtensionOffer.UPDATE
        previous.manifest != this -> ExtensionOffer.CONFLICT
        !available || previous.identity == null -> ExtensionOffer.REINSTALL
        else -> ExtensionOffer.CURRENT
    }
}

internal fun ExtensionRecord.checkUpgrade(previous: ExtensionRecord?) {
    if (previous == null) return
    val old = previous.identity ?: return
    val next = requireNotNull(identity)
    require(next.signerSha256 == old.signerSha256 && previous.manifest.packageName == manifest.packageName)
    if (manifest == previous.manifest) require(old == next)
    else {
        require(checkNotNull(SemanticVersion.parse(manifest.version)) >
            checkNotNull(SemanticVersion.parse(previous.manifest.version)))
        require(next.versionCode > old.versionCode)
    }
}

internal fun ExtensionRecord.checkedStatus(available: Boolean): ExtensionStatus = when {
    status == ExtensionStatus.DISABLED -> ExtensionStatus.DISABLED
    available -> ExtensionStatus.INSTALLED
    else -> ExtensionStatus.UNAVAILABLE
}
