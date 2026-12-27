package io.pocketfbt.components

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class FileIdentityTest {
    @get:Rule val temp = TemporaryFolder()
    private val data = ByteArray(100_000) { it.toByte() }
    private val invalid = data.clone().apply { this[0] = 42 }
    private val digest = MessageDigest.getInstance("SHA-256").digest(data).hex()
    private val file = Artifact("weights.dat", data.size.toLong(), digest, "https://example.org/model")
    private val spec = Component("fixture", "Test", "1", Kind.MODEL, listOf(file))
    private val probe = Probe()
    private val store by lazy { ComponentStore(temp.root, spec, identity = probe) }
    private val target get() = File(store.installed, file.name)

    // Keep sub-second clock values deterministic even on coarse test filesystems.
    // Observe completed digest reads via the stream position, without mocking SHA.
    private class Probe : FileIdentityReader {
        var hashes = 0
        var changeNanos = 123_456_789L
        var adjust: (FileIdentity, FileInputStream?) -> FileIdentity = { stamp, _ -> stamp }
        override fun read(file: File, stream: FileInputStream?): FileIdentity {
            if (stream != null && stream.channel.position() == file.length()) hashes++
            val attrs = Files.readAttributes(file.toPath(), "unix:dev,ino,nlink,mode,uid,gid,size", NOFOLLOW_LINKS)
            val mode = attrs["mode"] as Int
            val stamp = FileIdentity(attrs["dev"] as Long, attrs["ino"] as Long,
                attrs["size"] as Long, (attrs["nlink"] as Number).toLong(), mode, attrs["uid"] as Int,
                attrs["gid"] as Int, file.isFile, mode and 0x92 == 0, owned = true,
                ctime = 1_670_000_000L, ctimeNanos = changeNanos, mtime = 1_670_000_000L, mtimeNanos = 456_789_123L)
            return adjust(stamp, stream)
        }
    }

    private fun publish(path: File = target, body: ByteArray = data) {
        path.parentFile!!.mkdirs()
        path.writeBytes(body)
        check(path.setReadOnly())
    }

    @Test fun onlyAStableModelInThisStoreReusesAColdDigest() {
        publish()
        assertTrue(store.inspect().ready)
        assertTrue(store.verified(forLoad = true))
        assertTrue(store.map(file).isReadOnly)
        assertEquals(1, probe.hashes)
        assertTrue(store.inspect().ready)
        assertEquals(2, probe.hashes)
        val restarted = ComponentStore(temp.root, spec, identity = probe)
        assertTrue(restarted.verified(forLoad = true))
        assertEquals(3, probe.hashes)
    }

    @Test fun simultaneousFirstLoadsShareOneVerifiedDigest() {
        publish()
        val workers = Executors.newFixedThreadPool(4)
        try {
            val checks = List(8) { workers.submit<Boolean> { store.verified(forLoad = true) } }
            checks.forEach { assertTrue(it.get(5, TimeUnit.SECONDS)) }
            assertEquals(1, probe.hashes)
        } finally { workers.shutdownNow() }
    }

    @Test fun executableCodeAlwaysRehashes() {
        val binary = file.copy(name = "library.so")
        val runtime = ComponentStore(temp.root, spec.copy(kind = Kind.RUNTIME, files = listOf(binary)), identity = probe)
        publish(File(runtime.installed, binary.name))
        assertTrue(runtime.inspect().ready)
        repeat(3) { assertTrue(runtime.verified(forLoad = true)) }
        assertEquals(4, probe.hashes)
        assertThrows(IllegalArgumentException::class.java) { runtime.map(binary) }
    }

    @Test fun restoredMtimeAndSizeCannotHideOneNanosecondOfCtimeChange() {
        publish()
        assertTrue(store.verified())
        val original = Files.getLastModifiedTime(target.toPath())
        check(target.setWritable(true))
        publish(target, invalid)
        Files.setLastModifiedTime(target.toPath(), original)
        probe.changeNanos++
        assertFalse(store.verified(forLoad = true))
        // A failed digest also drops the previous entry.
        probe.changeNanos--
        assertFalse(store.verified(forLoad = true))
    }

    @Test fun replacementInodeCannotReuseIdenticalSizePermissionsAndTimestamps() {
        publish()
        assertTrue(store.verified())
        val replacement = temp.newFile("replacement")
        publish(replacement, invalid)
        Files.move(replacement.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
        assertThrows(IllegalStateException::class.java) { store.map(file) }
        assertFalse(store.verified(forLoad = true))
    }

    @Test fun rejectLinksIncludingAnUnchangedInodeWithAnotherName() {
        publish()
        assertTrue(store.verified())
        val other = File(temp.root, "other")
        Files.createLink(other.toPath(), target.toPath())
        assertFalse(store.verified(forLoad = true))
        assertFalse(store.inspect().ready)
        assertArrayEquals(data, other.readBytes())
        target.parentFile!!.mkdirs()
        Files.createSymbolicLink(target.toPath(), other.toPath())
        assertFalse(store.verified(forLoad = true))
        assertThrows(IllegalStateException::class.java) { store.map(file) }
    }

    @Test fun descriptorMismatchAtOpenOrDuringHashCannotSeedACache() {
        publish()
        probe.adjust = { stamp, stream -> if (stream != null) stamp.copy(device = stamp.device + 1) else stamp }
        assertFalse(store.verified())
        assertEquals(0, probe.hashes)
        probe.adjust = { stamp, stream ->
            if (stream?.channel?.position() == file.bytes) stamp.copy(mtimeNanos = stamp.mtimeNanos + 1) else stamp
        }
        assertFalse(store.verified())
        probe.adjust = { stamp, _ -> stamp }
        assertTrue(store.verified(forLoad = true))
        assertEquals(2, probe.hashes)
    }

    @Test fun writableForeignCoarseOrRecentlyChangedFilesNeverGetAHit() {
        publish()
        val cases = listOf<(FileIdentity) -> FileIdentity>(
            { it.copy(owned = false) }, { it.copy(readOnly = false) }, { it.copy(ctimeNanos = 0) },
            { it.copy(mtimeNanos = 234_000_000) }, { it.copy(ctime = System.currentTimeMillis() / 1000) },
            { it.copy(inode = 0) }, { it.copy(device = 0) })
        for (alter in cases) {
            val change = alter(probe.read(target, null))
            probe.adjust = { _, _ -> change }
            repeat(2) { assertTrue(store.verified(forLoad = true)) }
            probe.adjust = { stamp, _ -> stamp }
        }
        assertEquals(cases.size * 2, probe.hashes)
    }

    @Test fun withoutReliableStatAlwaysHashAndCheckAgainOnTheMappingDescriptor() {
        publish()
        val fallback = ComponentStore(temp.root, spec, identity = null)
        assertTrue(fallback.inspect().ready)
        assertTrue(fallback.verified(forLoad = true))
        check(target.setWritable(true))
        publish(target, invalid)
        assertFalse(fallback.verified(forLoad = true))
        assertThrows(IllegalStateException::class.java) { fallback.map(file) }
    }
}
