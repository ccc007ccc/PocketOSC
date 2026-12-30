package io.pocketosc.extensions

import io.pocketosc.updates.SemanticVersion

/** The catalog URL is part of the update identity. Local packages are maintained by manual import. */
data class ExtensionIdentity(val sha256: String, val origin: String? = null) {
    init {
        require(SHA256_HEX.matches(sha256))
        require(origin == null || validHttpsUrl(origin))
    }
}

internal enum class ExtensionOffer { INSTALL, UPDATE, CURRENT, INCOMPATIBLE, CONFLICT, OLDER, ARCHIVED }

internal fun ExtensionManifest.offer(
    records: List<ExtensionRecord>,
    hostVersion: String,
    origin: String? = null,
    digest: String? = null,
): ExtensionOffer {
    if (!compatibleWith(hostVersion) || !supported()) return ExtensionOffer.INCOMPATIBLE
    val old = records.singleOrNull { it.source == ExtensionSource.PACKAGE && it.routeId == id }
        ?: return ExtensionOffer.INSTALL
    if (old.manifest.engine != engine || old.identity?.origin != origin ||
        !modelPacks().containsAll(old.manifest.modelPacks())) return ExtensionOffer.CONFLICT
    val order = checkNotNull(SemanticVersion.parse(version))
        .compareTo(checkNotNull(SemanticVersion.parse(old.manifest.version)))
    return when {
        order < 0 -> ExtensionOffer.OLDER
        order > 0 -> ExtensionOffer.UPDATE
        old.manifest != this || digest != null && old.identity?.sha256 != digest -> ExtensionOffer.CONFLICT
        else -> ExtensionOffer.CURRENT
    }
}
