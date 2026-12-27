package io.pocketosc.online

import android.content.Context
import io.pocketosc.translation.Recognizer
import io.pocketosc.translation.Translator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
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

    suspend fun save(profile: OnlineProfile, apiKey: String = "") = vault.save(profile, apiKey)
    suspend fun deleteKey(provider: OnlineProvider) = vault.deleteKey(provider)

    /** A successful catalog read does not imply permission to run any given model. No prompt or audio. */
    suspend fun listModels(profile: OnlineProfile, apiKey: String = ""): List<String> = withContext(Dispatchers.IO) {
        val selected = profile.copy(baseUrl = profile.address())
        val auth = vault.authorization(selected, apiKey)
        withTimeoutOrNull(20_000L) {
            val ids = linkedSetOf<String>()
            var page = 1
            while (true) {
                ensureActive()
                val catalog = http.execute(selected.catalogRequest(page), auth).modelPage()
                catalog.models.forEach(auth::checkPublic)
                val newModels = ids.addAll(catalog.models)
                if (!selected.provider.dashScope || !catalog.more || !newModels || ++page > 12) break
            }
            ids.sortedWith(String.CASE_INSENSITIVE_ORDER)
        } ?: failOnline(OnlineError.TIMEOUT)
    }

    fun translator(profile: OnlineProfile): Translator = Translator { source, target ->
        withContext(Dispatchers.IO) {
            val selected = profile.normalized()
            val auth = vault.authorization(selected)
            ensureActive()
            val response = http.execute(selected.translationRequest(source, target), auth)
            response.translation().also(auth::checkPublic)
        }
    }

    fun recognizer(profile: OnlineProfile): Recognizer = Recognizer { segment ->
        withContext(Dispatchers.IO) {
            val selected = profile.normalized()
            val auth = vault.authorization(selected)
            ensureActive()
            val response = http.execute(selected.speechRequest(segment), auth)
            response.transcript(selected.speechApi).also { auth.checkPublic(it.text) }
        }
    }
}
