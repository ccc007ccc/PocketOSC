package io.pocketosc.translation

internal enum class SpeechBackend(val title: String, val component: String) {
    CPU("CPU · 1.7B", ASR_COMPONENT),
    QNN("NPU · QNN HTP", ASR_QNN_COMPONENT),
    CPU_LITE("CPU · 0.6B", ASR_LITE_COMPONENT),
    SENSE_VOICE("CPU · SenseVoice", SENSE_COMPONENT),
}
