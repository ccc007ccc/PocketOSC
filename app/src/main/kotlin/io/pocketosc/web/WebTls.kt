package io.pocketosc.web

import io.pocketosc.network.DeviceTls
import java.security.MessageDigest
import java.util.Locale
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocketFactory

/** Reuse the same app-private certificate so users can verify it on a trusted LAN. */
internal class WebTls private constructor(val factory: SSLServerSocketFactory, val fingerprint: String) {
    companion object {
        @JvmStatic fun create(): WebTls? = try {
            val device = DeviceTls.identity("io.pocketosc.web.v1", "CN=PocketOSC Web", rotate = false)
            val context = SSLContext.getInstance("TLS").apply { init(arrayOf(device.keys), null, null) }
            val fingerprint = MessageDigest.getInstance("SHA-256").digest(device.certificate)
                .joinToString(":") { "%02X".format(Locale.ROOT, it) }
            WebTls(context.serverSocketFactory, fingerprint)
        } catch (_: Exception) {
            null // A platform without EC keys can still use the text controller.
        }
    }
}
