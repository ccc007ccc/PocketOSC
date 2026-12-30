package io.pocketosc.extensions

import android.net.Network
import android.net.nsd.NsdServiceInfo
import android.os.Build

/** Builds the DNS-SD service record a LAN extension provider should register. */
object LanExtensionAnnouncement {
    const val SERVICE_TYPE = "_pocketosc-ext._tcp."
    const val NAME_PREFIX = "PocketOSC-EXT-"

    fun serviceInfo(manifest: ExtensionManifest, port: Int, network: Network, instance: java.util.UUID): NsdServiceInfo {
        require(port in 1..65535)
        require(ExtensionRuntime.LAN in manifest.runtimes)
        return NsdServiceInfo().apply {
            serviceName = NAME_PREFIX + instance.toString().take(12)
            serviceType = SERVICE_TYPE
            this.port = port
            if (Build.VERSION.SDK_INT >= 33) this.network = network
            setAttribute("device", instance.toString())
            LanExtensionAdvertisement.attributes(manifest).forEach { (key, value) ->
                setAttribute(key, value.decodeToString(throwOnInvalidSequence = true))
            }
        }
    }
}
