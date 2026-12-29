package io.pocketosc.online

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.pocketosc.translation.Recognizer
import io.pocketosc.translation.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * No active provider, automatic discovery or fallback. The session explicitly chooses an adapter
 * for each task after consent. Merely opening a profile or creating an adapter performs no request.
 */
internal class OnlineModels(
    private val vault: OnlineVault,
    private val http: OnlineHttp = OnlineHttp(),
) {
    constructor(context: Context) : this(androidOnlineVault(context))

    fun profile(provider: OnlineProvider): OnlineProfile = vault.profile(provider)
    fun hasKey(profile: OnlineProfile): Boolean = vault.hasKey(profile)
    /** Built-in cloud extensions are listed only for a saved provider/task pair. */
    fun extensionAvailable(provider: OnlineProvider, speech: Boolean): Boolean {
        val configured = profile(provider)
        return configured.configuredFor(speech) && hasKey(configured)
    }
    var selected: SelectedProviders by vault::selected

    private val mutations = Mutex()
    var editing by mutableStateOf(false)
        private set
    var revision by mutableLongStateOf(0L)
        private set

    suspend fun save(profile: OnlineProfile, apiKey: String = "", invalidate: (OnlineProvider) -> Unit = {}) {
        val value = profile.normalized()
        if (!value.hasTask) failOnline(OnlineError.INVALID_MODEL)
        change(value.provider, invalidate) { vault.save(value, apiKey) }
    }

    suspend fun deleteKey(provider: OnlineProvider, invalidate: (OnlineProvider) -> Unit = {}) =
        change(provider, invalidate) { vault.deleteKey(provider) }

    /** Withdraw consent before leaving the UI thread. The editor may go away while Keystore
     * or SharedPreferences is busy. Unlock selection and refresh the list even on cancellation. */
    private suspend fun change(provider: OnlineProvider, invalidate: (OnlineProvider) -> Unit,
                               persist: suspend () -> Unit) = mutations.withLock {
        editing = true
        try {
            invalidate(provider)
            persist()
        } finally {
            revision++
            editing = false
        }
    }

    /** A successful catalog read does not imply permission to run any given model. No prompt or audio. */
    suspend fun listModels(profile: OnlineProfile, apiKey: String = "", speech: Boolean = false): List<String> = withContext(Dispatchers.IO) {
        val selected = profile.copy(baseUrl = profile.address())
        val auth = vault.authorization(selected, apiKey)
        withTimeoutOrNull(20_000L) {
            val ids = linkedSetOf<String>()
            var page = 1
            while (true) {
                ensureActive()
                val catalog = http.execute(selected.catalogRequest(page, speech), auth).modelPage()
                catalog.models.forEach(auth::checkPublic)
                val newModels = ids.addAll(catalog.models)
                if (!selected.provider.dashScope || !catalog.more || !newModels || ++page > 12) break
            }
            ids.filter { selected.provider.supportsCatalogId(it, speech) }.sortedWith(String.CASE_INSENSITIVE_ORDER)
        } ?: failOnline(OnlineError.TIMEOUT)
    }

    fun translator(profile: OnlineProfile): Translator {
        val version = vault.version(profile.provider)
        return Translator { source, target ->
            withContext(Dispatchers.IO) {
                val selected = profile.normalized()
                val auth = vault.authorization(selected, expectedVersion = version)
                ensureActive()
                val response = http.execute(selected.translationRequest(source, target), auth)
                response.translation().also(auth::checkPublic)
            }
        }
    }

    fun recognizer(profile: OnlineProfile): Recognizer {
        val version = vault.version(profile.provider)
        return Recognizer { segment ->
            withContext(Dispatchers.IO) {
                val selected = profile.normalized()
                val auth = vault.authorization(selected, expectedVersion = version)
                ensureActive()
                val response = http.execute(selected.speechRequest(segment), auth)
                response.transcript(selected.speechApi).also { auth.checkPublic(it.text) }
            }
        }
    }
}
