package io.pocketfbt.translation

internal enum class SpeechBackend(val title: String, val component: String) {
    CPU("CPU", ASR_COMPONENT),
    QNN("NPU · QNN HTP", ASR_QNN_COMPONENT),
}
