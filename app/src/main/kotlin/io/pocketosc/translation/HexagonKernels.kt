package io.pocketosc.translation

import android.os.Build
import io.pocketosc.BuildConfig
import io.pocketosc.components.GGUF_HTP_RUNTIME

/** Upstream builds install the matching DSP program only on request. */
internal object HexagonKernels {
    val architecture by lazy {
        if (!(BuildConfig.HEXAGON || BuildConfig.UPSTREAM_HEXAGON) || Build.VERSION.SDK_INT < 31) null
        else architectureFor(Build.SOC_MODEL)
    }

    internal fun architectureFor(soc: String) =
        if (soc.trim().equals("SM8550", ignoreCase = true)) 73 else qnnArch(soc)

    fun extension(useNpu: Boolean) = GGUF_HTP_RUNTIME.takeIf { useNpu && BuildConfig.UPSTREAM_HEXAGON }
}
