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
import io.pocketosc.extensions.ExtensionServiceProtocol.*

/** Minimal external-process example for the PocketOSC extension Messenger contract. */
class DictionaryExtensionService : Service() {
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { request ->
        val callers = packageManager.getPackagesForUid(request.sendingUid).orEmpty()
        if (callers.none { it in CLIENT_PACKAGES }) return@Handler true
        val data = request.data
        val requestId = data.getLong(EXTRA_REQUEST_ID, -1)
        val replyTo = request.replyTo
        if (data.getString(EXTRA_EXTENSION_ID) != EXTENSION_ID || data.getInt(EXTRA_API_VERSION, -1) != API_VERSION) {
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
            data = Bundle(payload).apply {
                putLong(EXTRA_REQUEST_ID, requestId)
                putString(EXTRA_EXTENSION_ID, EXTENSION_ID)
                putInt(EXTRA_API_VERSION, API_VERSION)
            }
        }
        try { target.send(response) } catch (_: RemoteException) { }
    }

    private companion object {
        const val EXTENSION_ID = "org.pocketosc.extension.dictionary-demo"
        val CLIENT_PACKAGES = setOf("io.pocketosc", "io.pocketosc.debug", "io.pocketosc.check")
        val DICTIONARY = mapOf("hello" to "你好", "good morning" to "早上好", "thank you" to "谢谢")
    }
}
