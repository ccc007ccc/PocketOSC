package io.pocketosc

import android.Manifest
import android.app.Instrumentation
import android.content.pm.PackageManager
import io.pocketosc.extensions.ExtensionTask
import io.pocketosc.translation.TranslationOptions
import java.util.concurrent.FutureTask
import kotlinx.coroutines.*

/** A loopback browser supplies the public sample. No Android microphone permission. */
internal object BrowserVoiceChecks {
    @JvmStatic fun prepare(test: Instrumentation, activity: MainActivity) {
        check(activity.packageName == "io.pocketosc.check")
        check(activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
        val host = activity.tools
        fun <T> ui(block: () -> T) = FutureTask(block).also { test.runOnMainSync(it) }.get()
        runBlocking {
            withTimeout(90_000) {
                ui { host.extensionPackages.refresh() }.join()
                while (ui { host.components.checking || host.extensionPackages.busy }) delay(60)
                val id = "io.pocketosc.extension.vosk"
                ui {
                    checkNotNull(host.extensionPackages.state(id)) { "Run extensionPackage online-vosk first" }
                    check(host.selectExtension(ExtensionTask.SPEECH, id))
                    host.extensionPackages.prepareSpeech(id)
                }?.join()
                while (ui { !host.dictationReady || !host.translationModelReady }) delay(70)
                ui {
                    check(host.setCaptionOptions(TranslationOptions(listOf("zh"), showOriginal = true, labels = false)))
                    host.webMicrophone.grant(true)
                    check(host.webMicrophone.mayConfigureCaptions)
                }
            }
        }
    }

    @JvmStatic fun checkClosed(test: Instrumentation, activity: MainActivity) {
        test.runOnMainSync {
            val host = activity.tools
            check(!host.webMicrophone.active && !host.webMicrophone.allowed)
            check(host.voice == null && !host.dictationBusy && !host.chat.live)
        }
    }
}
