package io.pocketosc.quest

import io.pocketosc.chat.ChatText
import io.pocketosc.chat.fields
import io.pocketosc.osc.OscSender
import java.net.InetSocketAddress
import java.util.Locale
import kotlin.math.roundToInt

internal fun localEndpoint(host: String, port: String): InetSocketAddress {
    val endpoint = OscSender.validateEndpoint(host.trim(), port.toIntOrNull() ?: 0)
    require(endpoint.address.isSiteLocalAddress || endpoint.address.isLoopbackAddress)
    return endpoint
}

internal data class Hardware(val model: String, val soc: String, val renderer: String, val android: String, val cores: Int?) {
    val chips get() = listOf(soc, renderer).filter(String::isNotBlank).joinToString(" · ")
}

internal data class Reading(val hardware: Hardware, val cpu: Int?, val gpu: Int?, val totalKb: Long?, val usedKb: Long?) {
    val ram = if (usedKb != null && totalKb != null) percent(usedKb, totalKb) else null
    val memory get() = when {
        totalKb == null -> ""
        usedKb == null -> "${gib(totalKb)} GiB"
        else -> "${gib(usedKb)} / ${gib(totalKb)} GiB"
    }
    val message get() = ChatText(telemetry = true).render(this)
}

internal fun usage(value: Int?) = value?.let { "$it%" } ?: "—"
private fun gib(kb: Long) = String.format(Locale.ROOT, "%.1f", kb / 1048576.0)
private fun percent(busy: Long, total: Long) = if (total > 0 && busy in 0..total)
    (100.0 * busy / total).roundToInt() else null

// The first sample establishes the CPU baseline for this connection.
internal class SampleParser {
    private var previous: List<Long>? = null
    private var hardware: Hardware? = null

    fun parse(block: String): Reading {
        val fields = block.lineSequence().map(String::trim).filter { '=' in it }
            .associate { it.substringBefore('=') to it.substringAfter('=').trim() }
        fun label(key: String) = fields[key].orEmpty().filter { it in ' '..'~' }.take(24)
        val device = hardware ?: Hardware(label("model").ifBlank { "Quest" }, label("soc"), label("renderer"),
            label("android"), label("cores").toIntOrNull()?.takeIf { it in 1..256 }).also { hardware = it }
        val ticks = fields["cpu"]?.split(Regex("""\s+"""))?.takeIf { it.first() == "cpu" && it.size >= 9 }
            ?.drop(1)?.take(8)?.mapNotNull(String::toLongOrNull)?.takeIf { it.size == 8 && it.all { n -> n >= 0 } }
        val last = previous
        previous = ticks
        val cpu = if (ticks != null && last != null) {
            // Exclude guest/guest_nice (already counted) and treat iowait as idle.
            val delta = ticks.indices.map { ticks[it] - last[it] }
            val total = delta.sum()
            if (delta.any { it < 0 }) null else percent(total - delta[3] - delta[4], total)
        } else null
        val gpu = fields["gpu"]?.removeSuffix("%")?.trim()?.toIntOrNull()?.takeIf { it in 0..100 }
        val total = fields["MemTotal"]?.toLongOrNull()?.takeIf { it > 0 }
        val available = fields["MemAvailable"]?.toLongOrNull()
        val used = if (total != null && available != null && available in 0..total) total - available else null
        return Reading(device, cpu, gpu, total, used)
    }
}
