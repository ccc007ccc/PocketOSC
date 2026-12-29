package io.pocketosc.extensions

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionPackageTest {
    private fun fakeApk(): ByteArray = ByteArrayOutputStream().also { output ->
        ZipOutputStream(output).use { zip ->
            zip.putNextEntry(ZipEntry("AndroidManifest.xml"))
            zip.write("binary manifest fixture".toByteArray())
            zip.closeEntry()
        }
    }.toByteArray()

    private fun archive(apk: ByteArray = fakeApk(), checksums: Boolean = true,
                        unsafe: Boolean = false, checksumApk: ByteArray = apk): ByteArray {
        val manifest = """
            {"id":"org.example.package","name":"Package","version":"1.0.0","apiVersion":1,
             "packageName":"org.example.package","serviceClass":"org.example.package.Service",
             "capabilities":["translation"],"runtime":["offline"],"languages":["en-US"]}
        """.trimIndent().toByteArray()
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
                add("checksums.json", json.toString().toByteArray())
            }
            if (unsafe) add("../escape", byteArrayOf(1))
        }
        return output.toByteArray()
    }

    @Test fun validatesManifestApkAndChecksums() {
        val packageInfo = ExtensionPackageValidator().validate(ByteArrayInputStream(archive()))
        assertEquals("org.example.package", packageInfo.manifest.id)
        assertTrue(packageInfo.apkBytes.contentEquals(fakeApk()))
    }

    @Test(expected = ExtensionPackageException::class)
    fun rejectsMissingChecksums() {
        ExtensionPackageValidator().validate(ByteArrayInputStream(archive(checksums = false)))
    }

    @Test(expected = ExtensionPackageException::class)
    fun rejectsUnsafePaths() {
        ExtensionPackageValidator().validate(ByteArrayInputStream(archive(unsafe = true)))
    }

    @Test(expected = ExtensionPackageException::class)
    fun rejectsChecksumMismatch() {
        ExtensionPackageValidator().validate(ByteArrayInputStream(
            archive(apk = byteArrayOf(9), checksumApk = byteArrayOf(3))))
    }

    @Test(expected = ExtensionPackageException::class)
    fun rejectsNonApkPayloadEvenWhenItsChecksumMatches() {
        ExtensionPackageValidator().validate(ByteArrayInputStream(archive(apk = byteArrayOf(1, 2, 3))))
    }

    private fun sha256(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it) }
}
