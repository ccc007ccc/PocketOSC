package io.pocketosc

import android.app.Instrumentation
import android.content.Context
import io.pocketosc.network.localEndpoint
import io.pocketosc.quest.*
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import kotlinx.coroutines.*

/** Talk to tools/adb-fixture on loopback only. The synthetic code is fixed and never
 * supplied through instrumentation arguments or read from the clipboard. */
internal object AdbChecks {
    private const val HOST = "127.0.0.1"
    private const val CODE = "012345"
    private const val GUID = "adb-PocketOSC-Fixture"

    @JvmStatic fun run(test: Instrumentation, ports: String) = runBlocking {
        val app = test.targetContext.applicationContext
        check(app.packageName == "io.pocketosc.check")
        val (pair, connect) = ports.split(',')
        val prefs = app.getSharedPreferences("adb-fixture", Context.MODE_PRIVATE)
        check(prefs.edit().clear().commit())
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        var monitor = withContext(Dispatchers.Main) { QuestMonitor(app, prefs, scope) {} }
        suspend fun await(reason: String, ready: () -> Boolean) = withContext(Dispatchers.Main) {
            check(withTimeoutOrNull(15_000) { while (!ready()) delay(50); true } == true) {
                reason + " stage=" + monitor.setup.stage + " error=" + monitor.error
            }
        }
        try {
            // Close the picker while the synthetic peer is still waiting for a handshake.
            ServerSocket(0, 1, InetAddress.getByName(HOST)).use { server ->
                server.soTimeout = 5_000
                withContext(Dispatchers.Main) {
                    monitor.setup.open()
                    monitor.setup.pair(localEndpoint(HOST, server.localPort.toString()), CODE, null)
                }
                server.accept().use {
                    withContext(Dispatchers.Main) {
                        check(monitor.setup.busy)
                        monitor.setup.close()
                        check(!monitor.setup.active && !monitor.setup.discovery.running)
                    }
                }
            }
            val address = localEndpoint(HOST, pair)
            // The peer tries three invalid self-signed certificates before valid pairing.
            for (reason in listOf("client only", "no signing usage", "unknown critical extension")) {
                withContext(Dispatchers.Main) {
                    monitor.setup.open()
                    monitor.setup.pair(address, CODE, null)
                }
                await(reason) { !monitor.setup.busy }
                withContext(Dispatchers.Main) {
                    check(monitor.setup.stage == PairStage.FAILED && prefs.all.isEmpty() && !monitor.running) { reason }
                }
            }
            withContext(Dispatchers.Main) {
                monitor.setup.open()
                monitor.setup.pair(address, "654321", null)
            }
            await("mismatched code") { !monitor.setup.busy }
            withContext(Dispatchers.Main) {
                check(monitor.setup.stage == PairStage.REJECTED && prefs.all.isEmpty() && !monitor.running)
                monitor.setup.pair(address, CODE, null)
            }
            await("pairing") { !monitor.setup.busy }
            withContext(Dispatchers.Main) {
                check(monitor.setup.stage == PairStage.NEED_PORT) { "Pairing result: " + monitor.setup.stage }
                check(monitor.host == HOST && monitor.port.isEmpty() && !monitor.running)
                check(!monitor.setup.canConnect(pair) && monitor.setup.canConnect(connect))
                check(monitor.known(AdbDevice(AdbService.TLS, GUID, HOST, connect.toInt())))
                check(prefs.getString("adbPort", null) == "" && prefs.all.values.none { CODE in it.toString() })
                monitor.setup.connect(connect)
                check(!monitor.setup.active && !monitor.setup.discovery.running)
            }
            val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            check(store.getKey(AdbTls.ALIAS, null).encoded == null)
            repeat(2) { round ->
                await("monitor") { monitor.ready || !monitor.running }
                withContext(Dispatchers.Main) {
                    check(monitor.fresh && monitor.encrypted) { monitor.error }
                    val sample = checkNotNull(monitor.reading)
                    check(sample.hardware.model == "Fixture" && sample.cpu == 25 && sample.ram == 70 && sample.gpu == 57)
                    check(prefs.getString("adbPort", null) == connect)
                    if (round == 0) {
                        checkNotNull(monitor.socket).shutdownInput()
                    } else monitor.stop()
                }
                if (round == 0) await("dropped stream") { monitor.retry > 0 && monitor.reading == null }
            }
            withContext(Dispatchers.Main) {
                check(!monitor.running && monitor.socket == null && !monitor.encrypted && !monitor.ready)
                monitor = QuestMonitor(app, prefs, scope) {}
                check(monitor.host == HOST && monitor.port == connect)
                check(monitor.known(AdbDevice(AdbService.TLS, GUID, HOST, connect.toInt())))
                monitor.start()
            }
            await("restored device") { monitor.ready || !monitor.running }
            withContext(Dispatchers.Main) {
                check(monitor.fresh && monitor.encrypted && monitor.reading?.cpu == 25)
            }
        } finally {
            withContext(Dispatchers.Main) { monitor.stop(); scope.cancel() }
            check(prefs.edit().clear().commit())
            app.deleteSharedPreferences("adb-fixture")
        }
        Unit
    }
}
