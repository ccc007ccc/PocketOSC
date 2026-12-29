package io.pocketosc.extensions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Small storage abstraction keeps routing tests independent of Android SharedPreferences. */
internal interface ExtensionRouteStore {
    fun get(key: String): String?
    fun put(key: String, value: String?)
}

internal class ExtensionRouting(
    private val store: ExtensionRouteStore,
    private val registry: ExtensionRegistry,
    private val changed: () -> Unit = {},
    private val busy: () -> Boolean = { false },
) {
    companion object {
        const val SPEECH_KEY = "extensionSpeechRoute"
        const val TRANSLATION_KEY = "extensionTranslationRoute"
    }

    private var speechRoute by mutableStateOf(ExtensionRoute(store.get(SPEECH_KEY)))
    private var translationRoute by mutableStateOf(ExtensionRoute(store.get(TRANSLATION_KEY)))

    val speech: ExtensionRoute get() = speechRoute
    val translation: ExtensionRoute get() = translationRoute
    val hasSelection: Boolean get() = speech.extensionId != null || translation.extensionId != null
    val editingAllowed: Boolean get() = !busy()

    fun route(task: ExtensionTask): ExtensionRoute = when (task) {
        ExtensionTask.SPEECH -> speechRoute
        ExtensionTask.TRANSLATION -> translationRoute
    }

    fun record(id: String) = registry.find(id)

    fun isAvailable(task: ExtensionTask): Boolean = registry.supports(route(task).extensionId ?: return false, task)

    fun select(task: ExtensionTask, extensionId: String?): Boolean {
        if (busy()) return false
        if (extensionId != null && !registry.supports(extensionId, task)) return false
        if (route(task).extensionId == extensionId) return true
        val next = ExtensionRoute(extensionId)
        when (task) {
            ExtensionTask.SPEECH -> {
                speechRoute = next
                store.put(SPEECH_KEY, extensionId)
            }
            ExtensionTask.TRANSLATION -> {
                translationRoute = next
                store.put(TRANSLATION_KEY, extensionId)
            }
        }
        changed()
        return true
    }

    fun clear(task: ExtensionTask): Boolean = select(task, null)

    fun clearAll(): Boolean {
        if (busy()) return false
        if (useOfficial(speech = true, text = true)) changed()
        return true
    }

    /** Called only after an explicit model selection succeeds. The model owner sends one change. */
    internal fun useOfficial(speech: Boolean, text: Boolean): Boolean {
        var cleared = false
        if (speech && !speechRoute.isLocal) {
            speechRoute = ExtensionRoute()
            store.put(SPEECH_KEY, null)
            cleared = true
        }
        if (text && !translationRoute.isLocal) {
            translationRoute = ExtensionRoute()
            store.put(TRANSLATION_KEY, null)
            cleared = true
        }
        return cleared
    }
}
