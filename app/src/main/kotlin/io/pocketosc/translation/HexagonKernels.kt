package io.pocketosc.translation

import android.os.Build
import io.pocketosc.BuildConfig

/** The matching DSP program is installed and verified with the GGUF runtime. */
internal object HexagonKernels {
    val architecture by lazy {
        if (!BuildConfig.HEXAGON || Build.VERSION.SDK_INT < 31) null else architectureFor(Build.SOC_MODEL)
    }

    internal fun architectureFor(soc: String) =
        if (soc.trim().equals("SM8550", ignoreCase = true)) 73 else qnnArch(soc)
}
