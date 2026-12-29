package io.pocketosc.online

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Base64
import java.util.concurrent.atomic.AtomicLongArray
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection
import kotlin.coroutines.cancellation.CancellationException

internal class OnlineRecord(val profile: OnlineProfile, val sealed: String?)

/** Keep only provider IDs alongside the encrypted accounts. Replacing an account also
 * removes both references to that provider, even when the model IDs stay the same. */
internal data class SelectedProviders(val speech: OnlineProvider? = null, val text: OnlineProvider? = null) {
    fun without(provider: OnlineProvider) = SelectedProviders(speech?.takeUnless { it == provider },
        text?.takeUnless { it == provider })
}

internal interface OnlineRecords {
    var selected: SelectedProviders
    fun read(provider: OnlineProvider): OnlineRecord?
    fun write(record: OnlineRecord, selected: SelectedProviders)
}

internal interface OnlineKeys {
    fun key(provider: OnlineProvider, create: Boolean): SecretKey
    fun delete(provider: OnlineProvider)
}

/** No getter, string representation, equality or serialization of the bearer value. */
internal class OnlineAuthorization(private val value: String) {
    init {
        if (value.isEmpty()) failOnline(OnlineError.KEY_REQUIRED)
        if (value.length > 4096 || value.any { it.code !in 33..126 }) failOnline(OnlineError.INVALID_KEY)
    }

    fun applyTo(connection: HttpsURLConnection) = connection.setRequestProperty("Authorization", "Bearer $value")

    /** A custom proxy may reflect its incoming headers, including in a nominally successful response. */
    fun checkPublic(text: String) {
        if (text.contains(value)) failOnline(OnlineError.UNEXPECTED_RESPONSE)
    }

    fun checkProfile(profile: OnlineProfile) {
        if (profile.baseUrl.contains(value) || profile.translationModel.contains(value) ||
            profile.speechModel.contains(value)) failOnline(OnlineError.INVALID_KEY)
    }
}

/** Profiles contain no secret. Every use reopens the record, so deleting a key also disables old adapters. */
internal class OnlineVault(private val records: OnlineRecords, private val keys: OnlineKeys) {
    private val mutex = Mutex()
    private val versions = AtomicLongArray(OnlineProvider.entries.size)

    fun version(provider: OnlineProvider) = versions.get(provider.ordinal)

    var selected: SelectedProviders by records::selected

    fun profile(provider: OnlineProvider) = records.read(provider)?.profile ?: OnlineProfile(provider)

    fun hasKey(profile: OnlineProfile): Boolean {
        val address = try { profile.address() } catch (_: OnlineException) { return false }
        val saved = records.read(profile.provider) ?: return false
        return saved.profile.baseUrl == address && !saved.sealed.isNullOrBlank()
    }

    suspend fun save(value: OnlineProfile, apiKey: String) = access {
        val profile = value.normalized()
        if (!profile.hasTask) failOnline(OnlineError.INVALID_MODEL)
        val sealed = if (apiKey.isEmpty()) {
            val old = recordFor(profile)
            decrypt(profile, old).checkProfile(profile)
            old
        } else {
            OnlineAuthorization(apiKey).checkProfile(profile)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, keys.key(profile.provider, create = true))
            cipher.updateAAD(binding(profile))
            val raw = apiKey.toByteArray()
            try {
                check(cipher.iv.size == IV_BYTES)
                Base64.getEncoder().encodeToString(cipher.iv + cipher.doFinal(raw))
            } finally {
                raw.fill(0)
            }
        }
        // A failed commit can still have changed SharedPreferences in memory. Invalidate
        // previous adapters before committing, including same-address key replacement.
        versions.incrementAndGet(profile.provider.ordinal)
        records.write(OnlineRecord(profile, sealed), selected.without(profile.provider))
    }

    suspend fun deleteKey(provider: OnlineProvider) = access {
        versions.incrementAndGet(provider.ordinal)
        try {
            records.write(OnlineRecord(profile(provider), null), selected.without(provider))
        } finally {
            keys.delete(provider)
        }
    }

    /** A typed but unsaved key may be used for discovery. It never replaces a saved key here. */
    suspend fun authorization(profile: OnlineProfile, input: String = "", expectedVersion: Long? = null) = access {
        if (expectedVersion != null && expectedVersion != version(profile.provider)) failOnline(OnlineError.KEY_REQUIRED)
        if (input.isNotEmpty()) OnlineAuthorization(input).also { it.checkProfile(profile) }
        else decrypt(profile, recordFor(profile))
    }

    private fun recordFor(profile: OnlineProfile): String {
        val saved = records.read(profile.provider)
        if (saved == null || saved.profile.baseUrl != profile.address()) failOnline(OnlineError.KEY_REQUIRED)
        return saved.sealed ?: failOnline(OnlineError.KEY_REQUIRED)
    }

    private fun decrypt(profile: OnlineProfile, sealed: String): OnlineAuthorization {
        val data = Base64.getDecoder().decode(sealed)
        check(data.size in (IV_BYTES + 17)..(IV_BYTES + 16 + 4096))
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, keys.key(profile.provider, create = false),
            GCMParameterSpec(128, data, 0, IV_BYTES))
        cipher.updateAAD(binding(profile))
        val raw = cipher.doFinal(data, IV_BYTES, data.size - IV_BYTES)
        return try {
            OnlineAuthorization(raw.decodeToString(throwOnInvalidSequence = true))
        } finally {
            raw.fill(0)
        }
    }

    private fun binding(profile: OnlineProfile) =
        "PocketOSC/online/v1\n${profile.provider.name}\n${profile.baseUrl}".toByteArray()

    private suspend fun <T> access(block: () -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            ensureActive()
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: OnlineException) {
                throw e
            } catch (_: Exception) {
                failOnline(OnlineError.STORAGE)
            }
        }
    }

    private companion object {
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
