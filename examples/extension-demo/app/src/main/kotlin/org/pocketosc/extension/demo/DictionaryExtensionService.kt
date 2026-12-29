package org.pocketosc.extension.demo

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import java.util.Locale

/** Minimal external-process example for the PocketOSC extension Messenger contract. */
class DictionaryExtensionService : Service() {
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { request ->
        val callers = packageManager.getPackagesForUid(request.sendingUid).orEmpty()
        if (callers.none { it in CLIENT_PACKAGES }) return@Handler true
        val data = request.data
        val requestId = data.getLong(KEY_REQUEST_ID, -1)
        val replyTo = request.replyTo
        if (data.getString(KEY_EXTENSION_ID) != EXTENSION_ID || data.getInt(KEY_API_VERSION, -1) != API_VERSION) {
            reply(replyTo, EVENT_ERROR, requestId, Bundle().apply {
                putString("code", "unsupported_contract")
                putString("message", "This example supports extension API 1 only")
            })
            return@Handler true
        }

        when (request.what) {
            TRANSLATE -> {
                val text = data.getString("text").orEmpty()
                val translated = DICTIONARY[text.lowercase(Locale.ROOT)] ?: text
                reply(replyTo, EVENT_TRANSLATION_RESULT, requestId, Bundle().apply {
                    putString("text", translated)
                    putString("sourceLanguage", data.getString("sourceLanguage"))
                    putString("targetLanguage", data.getString("targetLanguage"))
                })
            }
            else -> reply(replyTo, EVENT_ERROR, requestId, Bundle().apply {
                putString("code", "unsupported_request")
                putString("message", "This example only provides text translation")
            })
        }
        true
    })

    override fun onBind(intent: Intent): IBinder = messenger.binder

    private fun reply(target: Messenger?, type: Int, requestId: Long, payload: Bundle) {
        if (target == null) return
        val response = Message.obtain(null, type).apply {
            data = Bundle(payload).apply { putLong(KEY_REQUEST_ID, requestId) }
        }
        try { target.send(response) } catch (_: RemoteException) { }
    }

    private companion object {
        const val EXTENSION_ID = "org.pocketosc.extension.dictionary-demo"
        val CLIENT_PACKAGES = setOf("io.pocketosc", "io.pocketosc.debug", "io.pocketosc.check")
        const val API_VERSION = 1
        const val KEY_EXTENSION_ID = "io.pocketosc.extension.ID"
        const val KEY_API_VERSION = "io.pocketosc.extension.API_VERSION"
        const val KEY_REQUEST_ID = "io.pocketosc.extension.REQUEST_ID"
        const val TRANSLATE = 5
        const val EVENT_ERROR = 103
        const val EVENT_TRANSLATION_RESULT = 104
        val DICTIONARY = mapOf("hello" to "你好", "good morning" to "早上好", "thank you" to "谢谢")
    }
}
