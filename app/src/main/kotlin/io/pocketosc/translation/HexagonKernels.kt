package io.pocketosc.translation

import android.content.Context
import android.os.Build
import io.pocketosc.BuildConfig
import org.tukaani.xz.SingleXZInputStream
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

/** The APK contains one solid archive. Only the matching DSP program reaches disk. */
internal object HexagonKernels {
    val architecture by lazy {
        if (!BuildConfig.HEXAGON || Build.VERSION.SDK_INT < 31) null else architectureFor(Build.SOC_MODEL)
    }

    internal fun architectureFor(soc: String) =
        if (soc.trim().equals("SM8550", ignoreCase = true)) 73 else qnnArch(soc)

    // Called by the private :htp process only. Never accept a path from an IPC client.
    fun prepare(context: Context): File {
        val arch = checkNotNull(architecture)
        val index = context.assets.open("hexagon/index.txt").bufferedReader().use { it.readLines() }
        val directory = File(context.codeCacheDir, "hexagon")
        check(directory.isDirectory || directory.mkdirs())
        install(arch, index, directory) { context.assets.open("hexagon/kernels.xz") }
        return directory
    }

    internal fun install(arch: Int, index: List<String>, directory: File, open: () -> InputStream) {
        val files = index.map { row ->
            val (version, count, digest) = row.split(' ')
            val size = count.toInt()
            require(size in 1..4_194_304 && digest.matches(Regex("[0-9a-f]{64}")))
            Triple(version.toInt(), size, digest)
        }
        val (_, size, expected) = files.single { it.first == arch }
        val target = File(directory, "libggml-htp-v$arch.so")
        fun valid(file: File): Boolean {
            if (!file.isFile || file.length() != size.toLong()) return false
            val digest = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered().use { input ->
                val block = ByteArray(32 * 1024)
                while (true) {
                    val count = input.read(block)
                    if (count < 0) break
                    digest.update(block, 0, count)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) } == expected
        }
        if (valid(target)) return
        val pending = File.createTempFile("htp", ".tmp", directory)
        try {
            var skip = files.takeWhile { it.first != arch }.sumOf { it.second.toLong() }
            open().buffered().use { source ->
                SingleXZInputStream(source, 12 * 1024).use { kernels ->
                    while (skip > 0) {
                        val skipped = kernels.skip(skip)
                        check(skipped > 0)
                        skip -= skipped
                    }
                    pending.outputStream().use { dest ->
                        val buffer = ByteArray(32 * 1024)
                        var remaining = size
                        while (remaining > 0) {
                            val n = kernels.read(buffer, 0, minOf(remaining, buffer.size))
                            check(n > 0)
                            dest.write(buffer, 0, n)
                            remaining -= n
                        }
                    }
                }
            }
            check(valid(pending) && pending.setReadOnly() && pending.renameTo(target))
        } finally { pending.delete() }
    }
}
