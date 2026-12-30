package io.pocketosc.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper

/** Report registration on the main thread. Ignore late callbacks after the owner stops. */
internal class LanAdvertisement(context: Context, private val onResult: (String) -> Unit) :
    NsdManager.RegistrationListener {
    private val manager = context.nsdOrNull()
    private val main = Handler(Looper.getMainLooper())
    private var stopped = false

    fun register(info: NsdServiceInfo) {
        try { checkNotNull(manager).registerService(info, NsdManager.PROTOCOL_DNS_SD, this) }
        catch (_: RuntimeException) { onResult("") }
    }

    fun stop() {
        stopped = true
        try { manager?.unregisterService(this) } catch (_: RuntimeException) { }
    }

    override fun onServiceRegistered(info: NsdServiceInfo) {
        main.post { if (stopped) stop() else onResult(info.serviceName) }
    }
    override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
        main.post { if (!stopped) onResult("") }
    }
    override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
    override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
}
