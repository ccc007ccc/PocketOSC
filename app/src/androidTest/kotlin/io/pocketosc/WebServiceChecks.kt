package io.pocketosc

import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.os.Bundle
import io.pocketosc.heart.HeartRadio
import io.pocketosc.network.LOCAL_OSC_HOST
import io.pocketosc.online.*
import io.pocketosc.web.webRequest
import java.io.Closeable
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import org.json.JSONObject

/** Real controller and adapters, synthetic service and heart radio. Never read
 * existing accounts, make a provider request or enumerate nearby peripherals. */
internal object WebServiceChecks {
    private val fixture = OnlineProfile(OnlineProvider.CUSTOM, "https://fixture.example/v1",
        "fixture-text-v2", "fixture-asr", SpeechApi.TRANSCRIPTIONS)

    private class Sensors : HeartRadio {
        override fun unavailable() = null
        override fun scan(found: (HeartRadio.Device) -> Unit, failed: () -> Unit): Closeable {
            found(object : HeartRadio.Device {
                override val label = "Watch <fixture> · AA:BB"
                override fun connect(measurement: (Int?) -> Unit, lost: () -> Unit): Closeable {
                    measurement(82)
                    return Closeable {}
                }
            })
            return Closeable {}
        }
    }

    @JvmStatic fun run(test: Instrumentation, name: String) = runBlocking {
        val app = test.targetContext.applicationContext as Application
        check(app.packageName == "io.pocketosc.check")
        val id = UUID.randomUUID()
        val calls = AtomicInteger()
        val models = OnlineModels(androidOnlineVault(app, id), OnlineHttp { url ->
            calls.incrementAndGet()
            OnlineChecks.SyntheticConnection(url)
        })
        val host = withContext(Dispatchers.Main) {
            PocketSession.getOrCreate(name) { PocketSession(app, name, models, Sensors()) }
        }
        val activity = test.startActivitySync(Intent(app, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        suspend fun <T> ui(action: () -> T) = withContext(Dispatchers.Main) { action() }
        try {
            models.save(fixture, OnlineChecks.TEST_CUSTOM)
            ui {
                check(activity.tools === host && PocketSession.current === host)
                host.remote.open(InetAddress.getByName(LOCAL_OSC_HOST), 0)
            }
            withTimeout(20_000) {
                while (ui { !host.webInfo.startsWith("http://") || host.components.checking ||
                        host.extensionPackages.busy || !host.routes.editable }) delay(60)
            }
            ui {
                host.webMicrophone.grant(true)
                host.webServices.grant(true)
                host.webServices.grantHeart(true)
                host.webModelControl = true
                val state = JSONObject().put("action", "state")
                fun menu() = host.webRequest(state, true).getJSONObject("services")
                fun protectedState(secure: Boolean) = host.webRequest(JSONObject().put("action", "state")
                    .put("detail", "benchmark"), secure)
                val info = protectedState(true)
                val modelsOnDisk = info.getJSONObject("offline").getJSONArray("models")
                val removable = (0 until modelsOnDisk.length()).map(modelsOnDisk::getJSONObject)
                    .firstOrNull { it.has("removeTicket") }
                val staleRemoval = removable?.let { JSONObject().put("action", "remove")
                    .put("offline", it.getString("id")).put("removeTicket", it.getString("removeTicket")) }
                val staleScore = JSONObject().put("action", "benchmarkControl").put("op", "start")
                    .put("ticket", info.getJSONObject("services").getJSONObject("benchmark").getString("ticket"))
                    .put("asr", 0).put("mt", -1)
                fun denied(secure: Boolean) {
                    val denied = protectedState(secure)
                    check(!denied.getJSONObject("services").has("benchmark") && "removeTicket" !in denied.toString())
                    check(host.webRequest(staleScore, secure).has("error"))
                    if (staleRemoval != null) check(host.webRequest(staleRemoval, secure).has("error"))
                }
                denied(false)
                host.webModelControl = false
                denied(true)
                host.webModelControl = true
                check(host.webRequest(staleScore, true).has("error"))
                if (staleRemoval != null) check(host.webRequest(staleRemoval, true).has("error"))
                val shown = menu()
                check("fixture.example" !in shown.toString() && OnlineChecks.TEST_CUSTOM !in shown.toString())
                val untrusted = host.webRequest(state.put("secure", true)).getJSONObject("services")
                check(!untrusted.getBoolean("allowed") && !untrusted.has("heart") && "fixture-asr" !in untrusted.toString())
                val task = shown.getJSONObject("asr")
                val select = JSONObject().put("action", "selectService").put("speech", true).put("index", 1)
                    .put("ticket", task.getString("ticket")).put("confirmed", true)
                check(host.webRequest(select).has("error"))
                host.webServices.grant(false)
                check(host.webRequest(select, true).has("error"))
                host.webServices.grant(true)
                check(host.webRequest(select, true).has("error"))
                check(host.routes.local(true) && host.routes.local(false))
                check(host.routes.select(true, fixture))
                val mic = host.webMicrophone
                val command = JSONObject().put("action", "start").put("mode", "dictation")
                    .put("consent", mic.state().getString("consent"))
                val stream = "ff".repeat(16)
                check(mic.dispatch(stream, -1, -1L, null, command).has("error"))
                check(mic.dispatch(stream, -1, -1L, null, command.put("serviceConfirmed", true)).has("ok"))
                host.webServices.grant(false)
                check(!mic.active && !mic.state().getBoolean("asrReady"))
                host.webServices.grant(true)
                check(mic.dispatch(stream, -1, -1L, null, command).has("error"))
                check(host.routes.select(true, null))
                check(calls.get() == 0)
                test.sendStatus(1, Bundle().apply {
                    putString("controller", host.webInfo.substringBefore('\n'))
                    putString("secureController", host.remote.secureAddress())
                    putString("certificate", host.remote.fingerprint())
                })
            }
            withTimeout(300_000) { while (ui { host.remote.enabled() }) delay(100) }
            ui {
                check(!host.webMicrophone.allowed && !host.webModelControl && !host.webServices.allowed &&
                    !host.webServices.heartAllowed && !host.heart.running && !host.sharing.active)
                check(calls.get() >= 2) { "No browser ASR / MT requests" }
            }
        } finally {
            ui { host.close(); activity.finish() }
            test.waitForIdleSync()
            models.deleteKey(fixture.provider)
            app.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            app.deleteSharedPreferences(name)
            app.deleteSharedPreferences("online-models.instrumentation.$id")
        }
        Unit
    }
}
