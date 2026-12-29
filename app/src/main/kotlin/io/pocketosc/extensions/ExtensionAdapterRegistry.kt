package io.pocketosc.extensions

import java.util.concurrent.ConcurrentHashMap

/** Runtime bindings are separate from manifests so an installed package can be unavailable without
 * changing its saved route or affecting official engines. */
internal class ExtensionAdapterRegistry {
    private val recognizers = ConcurrentHashMap<String, ExtensionRecognizer>()
    private val translators = ConcurrentHashMap<String, ExtensionTranslator>()

    fun register(id: String, recognizer: ExtensionRecognizer? = null, translator: ExtensionTranslator? = null) {
        if (recognizer == null) recognizers.remove(id) else recognizers[id] = recognizer
        if (translator == null) translators.remove(id) else translators[id] = translator
    }

    fun remove(id: String) {
        recognizers.remove(id)
        translators.remove(id)
    }

    fun recognizer(id: String?): ExtensionRecognizer? = id?.let(recognizers::get)
    fun translator(id: String?): ExtensionTranslator? = id?.let(translators::get)
}

internal class ExtensionUnavailableException(id: String) : IllegalStateException(
    "Extension engine is unavailable: $id"
)
