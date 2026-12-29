package io.pocketosc.extensions

import java.util.concurrent.ConcurrentHashMap

/** Runtime bindings are separate from manifests so an installed package can be unavailable without
 * changing its saved route or affecting official engines. */
internal class ExtensionAdapterRegistry {
    private val recognizers = ConcurrentHashMap<String, ExtensionRecognizer>()
    private val translators = ConcurrentHashMap<String, ExtensionTranslator>()

    fun register(id: String, recognizer: ExtensionRecognizer? = null, translator: ExtensionTranslator? = null) {
        val oldRecognizer = if (recognizer == null) recognizers.remove(id) else recognizers.put(id, recognizer)
        val oldTranslator = if (translator == null) translators.remove(id) else translators.put(id, translator)
        listOfNotNull(oldRecognizer, oldTranslator).distinct().forEach { old ->
            if (old !== recognizer && old !== translator && old is AutoCloseable) runCatching { old.close() }
        }
    }

    fun remove(id: String) {
        listOfNotNull(recognizers.remove(id), translators.remove(id)).distinct().forEach { old ->
            if (old is AutoCloseable) runCatching { old.close() }
        }
    }

    fun closeAll() {
        (recognizers.values + translators.values).distinct().forEach { engine ->
            if (engine is AutoCloseable) runCatching { engine.close() }
        }
        recognizers.clear()
        translators.clear()
    }

    fun recognizer(id: String?): ExtensionRecognizer? = id?.let(recognizers::get)
    fun translator(id: String?): ExtensionTranslator? = id?.let(translators::get)
}

internal class ExtensionUnavailableException(id: String) : IllegalStateException(
    "Extension engine is unavailable: $id"
)
