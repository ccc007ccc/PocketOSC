package io.pocketosc

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.os.PowerManager
import io.pocketosc.translation.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Runs actual GGUF or HTP models, independent of the user's choices. No audio capture or network. */
internal object AccelerationChecks {
    @JvmStatic fun run(test: Instrumentation, results: Bundle, mode: String) = runBlocking {
        val app = test.targetContext
        check(app.packageName == "io.pocketosc.check")
        val repository = AppComponents.get(app)
        val owner = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val gpu = mode.startsWith("gpu")
        val full = mode.endsWith("Full")
        val htp = mode.startsWith("htp")
        val acceleration = when {
            htp -> Accelerator(app, GgufDevice.HEXAGON)
            gpu -> Accelerator(app, GgufDevice.VULKAN)
            else -> null
        }
        fun checkDevice(name: String) {
            results.putString(mode + "Device", name)
            check(name.isNotBlank() && (name != "CPU") == (gpu || htp))
            check((name == "Hexagon") == htp)
        }
        val power = app.getSystemService(PowerManager::class.java)
        if (android.os.Build.VERSION.SDK_INT >= 29) results.putInt("thermal", power.currentThermalStatus)
        try {
            withTimeout(360_000L) {
                when (mode) {
                    "languagesQnn", "languagesFull", "languagesLite", "languagesSense" ->
                        LanguageChecks.run(app, owner, results, mode)
                    "htpPair", "htpPairFull", "qnnPair", "qnnPairLite", "sensePair", "gpuPair" ->
                        pair(app.applicationContext as Application, results, mode)
                    "gpuAsr", "gpuAsrFull", "htpAsr", "htpAsrFull", "npuAsr" -> {
                        val selection = when {
                            acceleration == null -> SpeechBackend.QNN_LITE
                            full -> SpeechBackend.CPU
                            else -> SpeechBackend.CPU_LITE
                        }
                        check(repository.catalog.plan(selection.component).all { repository[it].inspect().ready })
                        val engine = if (acceleration != null) QwenRecognizer(repository, owner, selection, acceleration)
                            else QnnRecognizer(app, repository, owner, selection)
                        try {
                            CpuAsrCheck.measure(engine, loadOfflineBenchmarkAudio(app), mode, results)
                            if (engine is QwenRecognizer) checkDevice(engine.loadedDevice)
                            else results.putString(mode + "Device", "Hexagon " + checkNotNull(qnnDeviceSoc))
                        } finally { engine.unloadAndWait() }
                    }
                    "gpuMt", "cpuMt", "cpuMtFull", "gpuMtFull", "htpMt", "htpMtFull" -> {
                        val choice = when {
                            full -> TextModel.STANDARD
                            else -> TextModel.LIGHT
                        }
                        check(repository[choice.component].inspect().ready)
                        val engine = GgufTranslator(repository, owner, choice, acceleration)
                        try {
                            val translations = mutableListOf<String>()
                            val report = runOfflineBenchmark(Recognizer { error("Unexpected ASR") },
                                Translator { source, target -> engine.translate(source, target).also { translations += it } },
                                BenchmarkRequest.MT)
                            checkDevice(engine.loadedDevice)
                            val line = checkNotNull(report.translated)
                            results.putString(mode + "Ms", report.total.roundsMs.toString())
                            results.putString(mode + "Translation", line)
                            check("蓝" in line && "门" in line && "等" in line && translations.all { it == line }) {
                                "Unexpected fixed-fixture translation for $mode: $translations"
                            }
                            engine.unloadAndWait()
                            check(engine.warmState.value == WarmState.COLD)
                            engine.warm()
                            check(engine.translate(TranslationLine("en", OFFLINE_BENCHMARK_REFERENCE), "zh") == line)
                        } finally { engine.unloadAndWait() }
                    }
                    "mtCoverage", "mtLightCoverage" -> {
                        val model = when (mode) {
                            "mtLightCoverage" -> TextModel.LIGHT
                            else -> TextModel.STANDARD
                        }
                        check(repository[model.component].inspect().ready)
                        val engine = GgufTranslator(repository, owner, model)
                        try {
                            val prompts = mapOf(
                                "zh" to "请在蓝色传送门旁边等我。",
                                "en" to OFFLINE_BENCHMARK_REFERENCE,
                                "ja" to "青いポータルのそばで待っていてください。",
                                "ko" to "파란색 포털 옆에서 기다려 주세요.",
                            )
                            for ((source, sentence) in prompts) for (target in prompts.keys - source) {
                                val translation = engine.translate(TranslationLine("und", sentence), target)
                                results.putString(source + "To" + target, translation)
                                check(translation != sentence && translation.length in 2..200)
                            }
                            results.putString("negative", engine.translate(TranslationLine("zh", "别传送，我还没准备好。"), "en"))
                            results.putString("number", engine.translate(TranslationLine("en", "Meet me in room 23 in five minutes."), "zh"))
                        } finally { engine.unloadAndWait() }
                    }
                    else -> error("Unknown acceleration check")
                }
            }
        } finally { owner.cancel() }
    }
    /** Check the actual selector and warm sessions, including ASR while MT is generating. */
    private suspend fun pair(app: Application, results: Bundle, mode: String) = withContext(Dispatchers.Main) {
        val name = "acceleration-fixture-$mode"
        check(app.deleteSharedPreferences(name) || app.getSharedPreferences(name, Context.MODE_PRIVATE).all.isEmpty())
        val prefs = app.getSharedPreferences(name, Context.MODE_PRIVATE)
        val session = PocketSession(app, name)
        val models = session.offline
        val asr = when (mode) {
            "qnnPair" -> SpeechBackend.QNN
            "qnnPairLite" -> SpeechBackend.QNN_LITE
            "htpPairFull" -> SpeechBackend.CPU
            "sensePair" -> SpeechBackend.SENSE_VOICE
            else -> SpeechBackend.CPU_LITE
        }
        val device = if (mode == "gpuPair") GgufDevice.VULKAN else GgufDevice.HEXAGON
        val mt = TextModel.STANDARD
        suspend fun settle() {
            while (models.switching || session.components.checking) delay(40)
            check(models.failedModel.isEmpty()) { "Probe failed on ${models.failedModel}" }
        }
        try {
            settle()
            check(models.textModel == mt && models.textDevice == GgufDevice.CPU)
            check(models.backendReady(asr) && models.textReady(mt))
            check(session.useLocalModel(null, mt, device))
            check(models.checkingModel == mt.component && models.offlineBenchmarkBlocked)
            check(!session.useLocalModel(asr, null, GgufDevice.CPU))
            models.cancelCheck()
            settle()
            check(models.textDevice == GgufDevice.CPU && prefs.getString("textDevice", "") != device.name)

            val speechDevice = if (asr.gguf) device else GgufDevice.CPU
            check(session.useLocalModel(asr, null, speechDevice))
            settle()
            check(models.speechBackend == asr && models.speechDevice == speechDevice)
            check(session.useLocalModel(null, mt, device))
            check(models.textDevice == GgufDevice.CPU && models.checkingModel == mt.component)
            settle()
            check(models.textDevice == device && prefs.getString("textDevice", "") == device.name)
            check(prefs.getString("speechDevice", "") == speechDevice.name)
            check(models.selectPair(ModelPair(asr, mt)) && models.textDevice == device)
            settle()

            val report = models.benchmarkOfflineModels(BenchmarkSelection(asr, mt, speechDevice, device)) {
                check(models.benchmarkRunning && !session.useLocalModel(null, mt, GgufDevice.CPU))
            }
            check(AcceleratorCheck.transcriptSupported(checkNotNull(report.transcript).text))
            check(AcceleratorCheck.translationSupported(checkNotNull(report.translated)))
            results.putString(mode + "Ms", report.total.roundsMs.toString())
            results.putString(mode + "AsrMs", report.recognition?.roundsMs.toString())
            results.putString(mode + "MtMs", report.translation?.roundsMs.toString())
            results.putString(mode + "Translation", report.translated)
            val loaded = models.translator.loadedDevice
            check(!report.translationDevice.isNullOrBlank())
            check((report.recognitionDevice != null) == (asr.gguf || asr.qnn))
            results.putString(mode + "Device", loaded)
            check(loaded.isNotBlank() && loaded != "CPU" && (loaded == "Hexagon") == (device == GgufDevice.HEXAGON))
            if (asr.gguf) check((models.recognizer as QwenRecognizer).loadedDevice == loaded)
            val speech = async { AcceleratorCheck.speech(app, models.recognizer) }
            val translation = async { AcceleratorCheck.text(models.translator) }
            speech.await()
            translation.await()
            check(session.useLocalModel(null, mt, GgufDevice.CPU))
            settle()
            check(models.textDevice == GgufDevice.CPU && prefs.getString("textDevice", "") == "CPU")
            // Unbinding the translator must not invalidate a recognizer sharing its service.
            AcceleratorCheck.speech(app, models.recognizer)
            check(session.useLocalModel(asr, null, GgufDevice.CPU))
            settle()
            check(models.speechDevice == GgufDevice.CPU)
        } finally {
            session.close()
            app.deleteSharedPreferences(name)
        }
    }
}
