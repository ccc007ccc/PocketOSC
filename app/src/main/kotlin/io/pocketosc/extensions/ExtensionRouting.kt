package io.pocketosc.extensions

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

    private var speechRoute = ExtensionRoute(store.get(SPEECH_KEY))
    private var translationRoute = ExtensionRoute(store.get(TRANSLATION_KEY))

    val speech: ExtensionRoute get() = speechRoute
    val translation: ExtensionRoute get() = translationRoute
    val hasSelection: Boolean get() = speech.extensionId != null || translation.extensionId != null
    val editingAllowed: Boolean get() = !busy()

    fun route(task: ExtensionTask): ExtensionRoute = when (task) {
        ExtensionTask.SPEECH -> speechRoute
        ExtensionTask.TRANSLATION -> translationRoute
    }

    fun isAvailable(task: ExtensionTask): Boolean = registry.supports(route(task).extensionId ?: return false, task)

    fun select(task: ExtensionTask, extensionId: String?): Boolean {
        if (busy()) return false
        if (extensionId != null && !registry.supports(extensionId, task)) return false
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
        speechRoute = ExtensionRoute()
        translationRoute = ExtensionRoute()
        store.put(SPEECH_KEY, null)
        store.put(TRANSLATION_KEY, null)
        changed()
        return true
    }
}
