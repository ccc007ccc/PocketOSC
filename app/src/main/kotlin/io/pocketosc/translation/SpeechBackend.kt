package io.pocketosc.translation

/** Persisted recognition model. CPU, Vulkan and Hexagon share the same downloaded GGUF files. */
internal enum class SpeechBackend(val title: String, private val id: String) {
    CPU("CPU · 1.7B", ASR_COMPONENT),
    QNN("NPU · QNN · 1.7B", ASR_QNN_COMPONENT),
    CPU_LITE("CPU · 0.6B", ASR_LITE_COMPONENT),
    QNN_LITE("NPU · QNN · 0.6B", ASR_QNN_LITE_COMPONENT),
    SENSE_VOICE("CPU · SenseVoice", SENSE_COMPONENT);

    val gguf get() = this == CPU || this == CPU_LITE
    val qnn get() = this == QNN || this == QNN_LITE
    val component: String get() {
        val soc = if (qnn) qnnDeviceSoc else null
        return if (soc == null) id else qnnComponentId(this == QNN_LITE, soc)
    }
    val source: String get() = when (this) {
        CPU -> ASR_SOURCE
        CPU_LITE -> ASR_LITE_SOURCE
        SENSE_VOICE -> SENSE_SOURCE
        QNN, QNN_LITE -> qnnSource(this == QNN_LITE, qnnDeviceSoc ?: "SM8750")
    }
}
