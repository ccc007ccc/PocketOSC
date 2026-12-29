package io.pocketosc.online

import io.pocketosc.extensions.ExtensionTranslator
import io.pocketosc.extensions.TranslationRequest
import io.pocketosc.extensions.TranslationResult
import io.pocketosc.translation.BufferedExtensionRecognizer
import io.pocketosc.translation.BufferedExtensionTranslator
import io.pocketosc.translation.TranslationLine

/** Reuses the configured provider transport and encrypted credential store while keeping
 * extension routing independent from the official ModelRouting selection. */
internal fun OnlineModels.extensionRecognizer(provider: OnlineProvider) = BufferedExtensionRecognizer(
    recognize = { _, segment ->
        check(extensionAvailable(provider, speech = true)) { "Cloud speech profile is unavailable." }
        recognizer(profile(provider)).recognize(segment)
    })

internal fun OnlineModels.extensionTranslator(provider: OnlineProvider): ExtensionTranslator =
    BufferedExtensionTranslator(translate = { request: TranslationRequest ->
        check(extensionAvailable(provider, speech = false)) { "Cloud translation profile is unavailable." }
        val result = translator(profile(provider)).translate(
            TranslationLine(request.sourceLanguage ?: "und", request.text), request.targetLanguage)
        TranslationResult(result, request.sourceLanguage, request.targetLanguage)
    })
