package io.pocketosc.extensions

import org.junit.Assert.*
import org.junit.Test

class ExtensionInstallPolicyTest {
    private val manifest = ExtensionManifest("org.example.engine", "Engine", version = "1.0.0",
        serviceClass = "org.example.engine.Service", capabilities = setOf(ExtensionCapability.TRANSLATION),
        runtimes = setOf(ExtensionRuntime.OFFLINE))
    private val identity = ExtensionIdentity("a".repeat(64), 4, "b".repeat(64))
    private val previous = ExtensionRecord(manifest, identity = identity)

    @Test fun catalogDistinguishesReinstallFromDowngradeAndIdentityConflicts() {
        val records = listOf(previous)
        fun offer(candidate: ExtensionManifest) = candidate.offer(records, "0.6.7", identity.signerSha256)
        assertEquals(ExtensionOffer.INSTALL, manifest.offer(emptyList(), "0.6.7"))
        assertEquals(ExtensionOffer.CURRENT, offer(manifest))
        assertEquals(ExtensionOffer.REINSTALL, manifest.offer(records, "0.6.7", available = false))
        assertEquals(ExtensionOffer.UPDATE, offer(manifest.copy(version = "1.1.0")))
        assertEquals(ExtensionOffer.OLDER, offer(manifest.copy(version = "1.0.0-rc.1")))
        assertEquals(ExtensionOffer.INCOMPATIBLE, offer(manifest.copy(minAppVersion = "0.6.8")))
        assertEquals(ExtensionOffer.CONFLICT, offer(manifest.copy(packageName = "org.example.other")))
        assertEquals(ExtensionOffer.CONFLICT, offer(manifest.copy(id = "org.example.other")))
        assertEquals(ExtensionOffer.CONFLICT, manifest.offer(records, "0.6.7", "c".repeat(64)))
    }

    @Test fun upgradesMustAdvanceBothVersionsAndKeepTheSigner() {
        val next = previous.copy(manifest = manifest.copy(version = "1.1.0"), identity = identity.copy(versionCode = 5))
        next.checkUpgrade(previous)
        previous.checkUpgrade(previous)
        for (invalid in listOf(next.copy(identity = identity), next.copy(identity = identity.copy(versionCode = 3)),
            next.copy(identity = identity.copy(versionCode = 5, signerSha256 = "d".repeat(64))),
            previous.copy(identity = identity.copy(apkSha256 = "e".repeat(64))))) {
            assertThrows(IllegalArgumentException::class.java) { invalid.checkUpgrade(previous) }
        }
    }

    @Test fun refreshDoesNotReenableAnExtension() {
        val disabled = previous.copy(status = ExtensionStatus.DISABLED)
        assertEquals(ExtensionStatus.DISABLED, disabled.checkedStatus(false))
        assertEquals(ExtensionStatus.DISABLED, disabled.checkedStatus(true))
        assertEquals(ExtensionStatus.UNAVAILABLE, previous.checkedStatus(false))
        assertEquals(ExtensionStatus.INSTALLED, previous.checkedStatus(true))
    }
}
