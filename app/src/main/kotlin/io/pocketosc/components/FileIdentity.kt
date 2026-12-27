package io.pocketosc.components

import android.os.Build
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileInputStream
import java.io.IOException

/** Never persisted. File.lastModified() loses ctime and sub-millisecond changes. */
internal data class FileIdentity(
    val device: Long, val inode: Long, val bytes: Long, val links: Long,
    val mode: Int, val uid: Int, val gid: Int,
    val regular: Boolean, val readOnly: Boolean, val owned: Boolean,
    val ctime: Long, val ctimeNanos: Long, val mtime: Long, val mtimeNanos: Long,
) {
    val singleFile get() = regular && links == 1L

    // Kernel updates within one clock tick may receive the same timestamp. Only
    // remember files already stable *before* we open them, never fresh installs.
    // Fail back to hashing on coarse or incomplete stat implementations.
    fun reusable(nowSeconds: Long) = singleFile && owned && readOnly && device != 0L && inode > 0L &&
        ctime in 1..nowSeconds - 2 && mtime in 1..nowSeconds - 2 &&
        ctimeNanos in 1L..999_999_999L && ctimeNanos % 1_000_000 != 0L &&
        mtimeNanos in 1L..999_999_999L && mtimeNanos % 1_000_000 != 0L
}

internal fun interface FileIdentityReader {
    /** lstat for paths, fstat for a stream. Never substitute the path for the descriptor. */
    fun read(file: File, stream: FileInputStream?): FileIdentity

    companion object {
        // Android exposes full struct timespec from API 27. Hosts without it must hash.
        val platform: FileIdentityReader? = if (Build.VERSION.SDK_INT >= 27) AndroidFileIdentity else null
    }
}

private object AndroidFileIdentity : FileIdentityReader {
    override fun read(file: File, stream: FileInputStream?): FileIdentity {
        val stat = try {
            if (stream == null) Os.lstat(file.absolutePath) else Os.fstat(stream.fd)
        } catch (error: ErrnoException) {
            throw IOException("Cannot inspect ${file.name}", error)
        }
        val writable = OsConstants.S_IWUSR or OsConstants.S_IWGRP or OsConstants.S_IWOTH
        return FileIdentity(stat.st_dev, stat.st_ino, stat.st_size, stat.st_nlink,
            stat.st_mode, stat.st_uid, stat.st_gid, OsConstants.S_ISREG(stat.st_mode),
            stat.st_mode and writable == 0, stat.st_uid == Process.myUid(),
            stat.st_ctim.tv_sec, stat.st_ctim.tv_nsec, stat.st_mtim.tv_sec, stat.st_mtim.tv_nsec)
    }
}
