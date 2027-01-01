package io.pocketosc.pose

internal enum class FaceDevice { CPU, GPU, NPU }

/** Both face profiles share the same Holistic processor. GLR is only started for Enhanced. */
internal data class FaceDevices(
    val holistic: FaceDevice = FaceDevice.GPU,
    val glr: FaceDevice = FaceDevice.GPU,
) {
    init { require(holistic != FaceDevice.NPU) }

    fun runtime(enhanced: Boolean) = "qnn".takeIf { enhanced && glr == FaceDevice.NPU }

    fun select(model: String, device: FaceDevice, npuReady: Boolean): FaceDevices? = when (model) {
        FACE_MODEL -> if (device == FaceDevice.NPU) null else copy(holistic = device)
        GLR_MODEL -> if (device == FaceDevice.NPU && !npuReady) null else copy(glr = device)
        else -> null
    }

    companion object {
        fun restore(holistic: String?, glr: String?, npuSupported: Boolean): FaceDevices {
            val base = FaceDevice.entries.find { it.name == holistic && it != FaceDevice.NPU }
            val detail = FaceDevice.entries.find { it.name == glr && (it != FaceDevice.NPU || npuSupported) }
            return FaceDevices(base ?: FaceDevice.GPU, detail ?: FaceDevice.GPU)
        }
    }
}
