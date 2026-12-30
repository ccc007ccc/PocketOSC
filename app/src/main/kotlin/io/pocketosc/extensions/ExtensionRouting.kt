package io.pocketosc.extensions

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Small storage abstraction keeps routing tests independent of Android SharedPreferences. */
internal interface ExtensionRouteStore {
    fun get(key: String): String?
    fun save(speech: String?, translation: String?): Boolean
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
    var storageFailure by mutableStateOf(false)
        private set
    fun dismissStorageFailure() { storageFailure = false }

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
        return save(if (task == ExtensionTask.SPEECH) extensionId else speech.extensionId,
            if (task == ExtensionTask.TRANSLATION) extensionId else translation.extensionId, notify = true)
    }

    private fun save(asr: String?, text: String?, notify: Boolean): Boolean {
        if (asr == speech.extensionId && text == translation.extensionId) return true
        storageFailure = !store.save(asr, text)
        if (storageFailure) return false
        speechRoute = ExtensionRoute(asr)
        translationRoute = ExtensionRoute(text)
        if (notify) changed()
        return true
    }

    /** The user explicitly deleted this local extension. Leave unrelated selections untouched. */
    fun removed(id: String): Boolean = save(speech.extensionId?.takeUnless { it == id },
        translation.extensionId?.takeUnless { it == id }, notify = true)

    fun clear(task: ExtensionTask): Boolean = select(task, null)

    fun clearAll(): Boolean = !busy() && save(null, null, notify = true)

    /** Called only after an explicit model selection succeeds. The model owner sends one change. */
    internal fun useOfficial(speech: Boolean, text: Boolean): Boolean =
        save(if (speech) null else speechRoute.extensionId,
            if (text) null else translationRoute.extensionId, notify = false)
}
