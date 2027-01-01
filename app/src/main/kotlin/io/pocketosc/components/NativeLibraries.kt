package io.pocketosc.components

import android.annotation.SuppressLint
import java.io.File

/** Load in catalog order from the verified lease. Android keeps native handles until process exit. */
internal object NativeLibraries {
    private val loaded = mutableMapOf<String, String>()

    // acquire() verifies every native digest against the signed catalog, under a private lease.
    // An absolute path prevents Android from substituting a same-named system library.
    @SuppressLint("UnsafeDynamicallyLoadedCode")
    @Synchronized fun prepare(files: ComponentFiles, include: (String) -> Boolean = { true }) {
        for (runtime in files.runtimes) {
            if (!include(runtime.id)) continue
            val dir = files.directory(runtime.id)
            for (file in runtime.files) {
                if (file.name in runtime.deferredLibraries) continue
                val previous = loaded[file.name]
                if (previous == null) {
                    try {
                        System.load(File(dir, file.name).absolutePath)
                    } catch (error: LinkageError) {
                        throw IllegalStateException("Incompatible native runtime: ${runtime.id}", error)
                    }
                    loaded[file.name] = file.digest
                } else check(previous == file.digest) { "Restart required to change runtime versions" }
            }
        }
    }

    // The third-party Java bindings call this instead of looking up same-named system libraries.
    @JvmStatic @Synchronized fun loadLibrary(name: String) {
        if (System.mapLibraryName(name) !in loaded) throw UnsatisfiedLinkError("Runtime not prepared: $name")
    }
}
