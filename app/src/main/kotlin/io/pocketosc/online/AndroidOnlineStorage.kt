package io.pocketosc.online

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import org.json.JSONObject
import java.security.KeyStore
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

internal fun androidOnlineVault(context: Context, checkId: UUID? = null): OnlineVault {
    // Device checks use real Keystore operations, with fresh names for every run.
    if (checkId != null) check(context.applicationContext.packageName == "io.pocketosc.check")
    val suffix = if (checkId == null) "" else ".instrumentation.$checkId"
    return OnlineVault(Preferences(context, "online-models$suffix"), AndroidKeys("io.pocketosc.online.v1$suffix"))
}

/** Replace a single per-provider record, so an address update cannot retain another address's key. */
private class Preferences(context: Context, name: String) : OnlineRecords {
    private val prefs = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)

    override fun read(provider: OnlineProvider): OnlineRecord? {
        return try {
            val json = JSONObject(prefs.getString(provider.name, null) ?: return null)
            val profile = OnlineProfile(
                provider, json.getString("baseUrl"), json.getString("translationModel"),
                json.getString("speechModel"), SpeechApi.valueOf(json.getString("speechApi")),
            ).normalized()
            OnlineRecord(profile, json.opt("sealed") as? String)
        } catch (_: Exception) {
            // Never route a damaged profile to another provider or a default endpoint with an old key.
            null
        }
    }

    // The KTX editor discards commit()'s boolean. Report a failed write before
    // allowing the UI to treat a key change or deletion as durable.
    @SuppressLint("UseKtx")
    override fun write(record: OnlineRecord) {
        val profile = record.profile
        val json = JSONObject()
            .put("baseUrl", profile.baseUrl)
            .put("translationModel", profile.translationModel)
            .put("speechModel", profile.speechModel)
            .put("speechApi", profile.speechApi.name)
            .put("sealed", record.sealed)
        check(prefs.edit().putString(profile.provider.name, json.toString()).commit())
    }
}

/** AES keys are generated in Android Keystore, never imported from or exported to a preferences file. */
private class AndroidKeys(private val namespace: String) : OnlineKeys {
    private val store by lazy { KeyStore.getInstance(KEYSTORE).apply { load(null) } }

    override fun key(provider: OnlineProvider, create: Boolean): SecretKey {
        val name = alias(provider)
        (store.getKey(name, null) as? SecretKey)?.let { return it }
        check(create)
        val spec = KeyGenParameterSpec.Builder(name, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
            .setKeySize(256)
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE).run {
            init(spec)
            generateKey()
        }
    }

    override fun delete(provider: OnlineProvider) {
        val name = alias(provider)
        if (store.containsAlias(name)) store.deleteEntry(name)
    }

    private fun alias(provider: OnlineProvider) = "$namespace.${provider.name}"

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
    }
}
