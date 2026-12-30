package io.pocketosc.extensions

import io.pocketosc.extension.runtime.AudioInput
import io.pocketosc.extension.runtime.SpeechEngine
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** LAN and on-device requests use the same private worker. No recording or model copy on the guest. */
internal class ExtensionSpeechRelay(
    private val client: ExtensionRecognizer,
    private val selected: String,
) : SpeechEngine {
    override fun resolveLanguage(requested: String?): String {
        require(requested.isNullOrBlank() || requested == "auto" || requested == "und" ||
            requested.substringBefore('-').equals(selected.substringBefore('-'), ignoreCase = true))
        return selected
    }

    override suspend fun recognize(audio: AudioInput, language: String?, partial: (String) -> Unit): String =
        coroutineScope {
            val session = client.open(RecognitionRequest(resolveLanguage(language)))
            val sender = launch {
                audio.read { session.pushAudio(AudioFrame(it)) }
                session.finish()
            }
            try {
                val result = session.events.first { event ->
                    when (event) {
                        is RecognitionEvent.Partial -> { partial(event.text); false }
                        is RecognitionEvent.Final -> true
                        is RecognitionEvent.Error -> throw ExtensionUnavailableException()
                    }
                }
                (result as RecognitionEvent.Final).text
            } finally {
                sender.cancel()
                session.cancel()
            }
        }
}
