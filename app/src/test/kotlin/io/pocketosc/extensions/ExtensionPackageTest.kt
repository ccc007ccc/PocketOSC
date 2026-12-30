package io.pocketosc.extensions

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Test

internal fun indexedPackage(size: Long, digest: String = "a".repeat(64)) = ExtensionIndexEntry(
    manifest = ExtensionManifest(
        id = "org.example.package", name = "Package", version = "1.0.0",
        serviceClass = "org.example.package.Service",
        capabilities = setOf(ExtensionCapability.TRANSLATION), runtimes = setOf(ExtensionRuntime.OFFLINE),
        languages = listOf("en-US"), author = "Example", license = "MIT",
        sourceUrl = "https://example.org/src", minAppVersion = "0.6.8",
    ),
    downloadUrl = "https://example.org/download/package.pocketoscx", sha256 = digest, sizeBytes = size,
    channel = ExtensionIndexChannel.STABLE, signerSha256 = "b".repeat(64),
    verifiedAt = "2026-12-25", verifiedDevices = listOf("android"),
)

class ExtensionPackageTest {
    @get:Rule val temp = TemporaryFolder()

    private fun validate(input: ByteArrayInputStream) = ExtensionPackageValidator().validate(input, temp.root)

    private fun fakeApk(): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write("binary manifest fixture".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    private fun archive(apk: ByteArray = fakeApk(), checksums: Boolean = true,
                        unsafe: Boolean = false, checksumApk: ByteArray = apk,
                        manifestSuffix: String = "", checksumSuffix: String = ""): ByteArray {
        val manifest = (ExtensionManifestJson.encode(indexedPackage(1).manifest) + manifestSuffix).toByteArray()
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { zip ->
            fun add(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            add("manifest.json", manifest)
            add("extension.apk", apk)
            if (checksums) {
                val json = JSONObject().put("extension.apk", sha256(checksumApk)).put("manifest.json", sha256(manifest))
                add("checksums.json", (json.toString() + checksumSuffix).toByteArray())
            }
            if (unsafe) add("../escape", byteArrayOf(1))
        }
        return output.toByteArray()
    }

    @Test fun validatesManifestApkAndChecksums() {
        val apk = fakeApk()
        val packageInfo = validate(ByteArrayInputStream(archive(apk)))
        assertEquals("org.example.package", packageInfo.manifest.id)
        assertArrayEquals(apk, packageInfo.apkFile.readBytes())
        assertEquals(sha256(apk), packageInfo.apkSha256)
        assertEquals(listOf("extension.apk"), temp.root.list()!!.toList())
    }

    @Test(expected = ExtensionPackageException::class)
    fun rejectsMissingChecksums() {
        validate(ByteArrayInputStream(archive(checksums = false)))
    }

    @Test(expected = ExtensionPackageException::class)
    fun rejectsUnsafePaths() {
        validate(ByteArrayInputStream(archive(unsafe = true)))
    }

    @Test(expected = ExtensionPackageException::class)
    fun rejectsChecksumMismatch() {
        validate(ByteArrayInputStream(
            archive(apk = byteArrayOf(9), checksumApk = byteArrayOf(3))))
    }

    @Test(expected = ExtensionPackageException::class)
    fun rejectsNonApkPayloadEvenWhenItsChecksumMatches() {
        validate(ByteArrayInputStream(archive(apk = byteArrayOf(1, 2, 3))))
    }

    @Test fun metadataMustBeOneBoundedJsonDocumentEvenWhenTheDigestMatches() {
        for (extra in listOf("{}", "/* trailing comment */", "[".repeat(64) + "]".repeat(64))) {
            for (input in listOf(archive(manifestSuffix = extra), archive(checksumSuffix = extra))) {
                val failure = assertThrows(ExtensionPackageException::class.java) { validate(input.inputStream()) }
                assertTrue(failure.cause is io.pocketosc.network.InvalidJsonResponse)
                assertTrue(temp.root.list()!!.isEmpty())
            }
        }
    }

    @Test fun oversizedOrCancelledPackageLeavesNoTemporaryFiles() {
        val input = archive()
        assertThrows(ExtensionPackageException::class.java) {
            ExtensionPackageValidator(maxArchiveBytes = input.size - 1L).validate(input.inputStream(), temp.root)
        }
        assertThrows(ExtensionPackageException::class.java) {
            ExtensionPackageValidator(maxEntryBytes = 128).validate(input.inputStream(), temp.root)
        }
        var reads = 0
        assertThrows(CancellationException::class.java) {
            ExtensionPackageValidator().validate(input.inputStream(), temp.root) {
                if (++reads == 7) throw CancellationException()
            }
        }
        assertTrue(temp.root.list()!!.isEmpty())
    }

    @Test fun downloadedBytesAndManifestMustMatchTheIndexBeforeStaging() {
        val bytes = archive()
        val entry = indexedPackage(bytes.size.toLong(), sha256(bytes))
        val stage = ExtensionStaging(File(temp.root, "staging"))
        for (invalid in listOf(
            entry.copy(sizeBytes = entry.sizeBytes + 1),
            entry.copy(sizeBytes = entry.sizeBytes - 1),
            entry.copy(sha256 = "0".repeat(64)),
            entry.copy(manifest = entry.manifest.copy(version = "1.0.1")),
        )) {
            assertThrows(ExtensionPackageException::class.java) {
                stage.prepare(bytes.inputStream(), invalid, {}) { error("Must reject before APK inspection") }
            }
            assertTrue(temp.root.list()!!.isEmpty())
        }
        val prepared = stage.prepare(bytes.inputStream(), entry, {}) {
            ExtensionIdentity(entry.signerSha256, 1, it.apkSha256)
        }
        assertEquals(entry.manifest, prepared.manifest)
        assertEquals(prepared, stage.recover {})
    }

    @Test fun stagedRequestRecoversOnlyTheSameApkAndCanBeDiscarded() {
        val root = File(temp.root, "staging")
        val stage = ExtensionStaging(root)
        val prepared = stage.prepare(archive().inputStream(), null, {}) {
            ExtensionIdentity("a".repeat(64), 1, it.apkSha256)
        }
        assertEquals(prepared, ExtensionStaging(root).recover {})
        stage.requestInstall()
        assertEquals(prepared.copy(requested = true), ExtensionStaging(root).recover {})
        stage.cancelRequest()
        stage.cancelRequest()
        assertEquals(prepared, ExtensionStaging(root).recover {})
        prepared.apkFile.appendBytes(byteArrayOf(1))
        assertThrows(IllegalArgumentException::class.java) { stage.recover {} }
        stage.clear()
        assertNull(stage.recover {})
    }

    @Test fun arm64SharedObjectsRequireSixteenKibLoadAlignment() {
        val elf = ByteBuffer.allocate(120).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0, 0x464c457f)
            put(4, 2)
            put(5, 1)
            putShort(16, 3)
            putShort(18, 183)
            putLong(32, 64)
            putShort(54, 56)
            putShort(56, 1)
            putInt(64, 1)
            putLong(112, 16384)
        }
        fun validate() = ExtensionApkContract.validateArm64(elf.array().inputStream(), 120L)
        validate()
        elf.putLong(112, 4096)
        assertThrows(IllegalArgumentException::class.java) { validate() }
        elf.putLong(112, 16384).putLong(80, 12)
        assertThrows(IllegalArgumentException::class.java) { validate() }
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
