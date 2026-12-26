package io.pocketfbt.components

import java.io.File

/** Load in catalog order from the verified lease. Android keeps native handles until process exit. */
internal object NativeLibraries {
    private val loaded = mutableMapOf<String, String>()

    @Synchronized fun prepare(files: ComponentFiles) {
        for (runtime in files.runtimes) {
            val dir = files.directory(runtime.id)
            for (file in runtime.files) {
                if (file.name in runtime.deferredLibraries) continue
                val previous = loaded[file.name]
                if (previous == null) {
                    System.load(File(dir, file.name).absolutePath)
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
