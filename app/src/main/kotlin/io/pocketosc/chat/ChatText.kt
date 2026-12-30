package io.pocketosc.chat

import io.pocketosc.quest.Reading
import io.pocketosc.quest.usage
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress

internal const val DEFAULT_TEMPLATE = "{model} · {soc} · {gpuName}\nCPU {cpu}   GPU {gpu}   RAM {ram}\n{memory}"
internal const val SHORT_TEMPLATE = "CPU {cpu} · GPU {gpu} · RAM {ram}"
internal const val HEART_TEMPLATE = "♥ {hr} bpm"
internal const val FULL_TEMPLATE = "{model} · {android}\n{soc} ×{cores} · {gpuName}\n$SHORT_TEMPLATE\n{memory} · $HEART_TEMPLATE"
internal data class BroadcastPreset(val id: String, val label: String, val template: String)
internal val broadcastPresets = listOf(
    BroadcastPreset("standard", "默认模板", DEFAULT_TEMPLATE),
    BroadcastPreset("shortText", "精简模板", SHORT_TEMPLATE),
    BroadcastPreset("heartOnly", "只显示心率", HEART_TEMPLATE),
    BroadcastPreset("heartLoad", "心率和负载", "$HEART_TEMPLATE · $SHORT_TEMPLATE"),
    BroadcastPreset("everything", "全部显示", FULL_TEMPLATE)
)
internal const val CHAT_LIMIT = 144
internal const val LINE_LIMIT = 9
// Keep extra space for pasting and IME composition. Only the final message has a 144-unit limit.
internal const val EDITOR_LIMIT = 512
internal val intervals = listOf(3, 5, 10, 15, 30, 60)
internal val fields = linkedMapOf("model" to "机型", "soc" to "芯片", "gpuName" to "显卡", "cores" to "核心数",
    "android" to "系统", "cpu" to "CPU", "gpu" to "GPU", "ram" to "内存", "memory" to "内存用量", "hr" to "心率")
private val token = Regex("""\{([a-zA-Z]+)\}""")

/** The browser uses these same formatted values for previews while typing offline edits. */
internal fun fieldValue(key: String, reading: Reading?, bpm: Int? = null): String {
    val device = reading?.hardware
    val value = when (key) {
        "model" -> device?.model
        "soc" -> device?.soc
        "gpuName" -> device?.renderer
        "cores" -> device?.cores?.toString()
        "android" -> device?.android?.takeIf { it.isNotEmpty() }?.let { "Android $it" }
        "cpu" -> usage(reading?.cpu)
        "gpu" -> usage(reading?.gpu)
        "ram" -> usage(reading?.ram)
        "memory" -> reading?.memory
        "hr" -> bpm?.toString()
        else -> return "{$key}"
    }
    return value?.takeIf { it.isNotBlank() } ?: "—"
}

/** Immutable input for both editors. Free text is literal, even when it contains braces. */
internal data class ChatText(
    val telemetry: Boolean = false,
    val template: String = DEFAULT_TEMPLATE,
    val plain: String = "",
    val seconds: Int = 5,
    val sound: Boolean = false
) {
    init {
        require(seconds in intervals && editProblem(plain).isEmpty() && editProblem(template).isEmpty())
    }
    val editor get() = if (telemetry) template else plain
    fun edit(input: String) = if (telemetry) copy(template = input) else copy(plain = input)
    val needsHeart = telemetry && "{hr}" in template
    val needsDevice = telemetry && token.findAll(template).any {
        val key = it.groupValues[1]
        key != "hr" && key in fields
    }

    fun render(reading: Reading?, bpm: Int? = null): String {
        if (!telemetry) return plain
        return token.replace(template) { fieldValue(it.groupValues[1], reading, bpm) }
    }
}

internal fun editProblem(value: String) = when {
    value.length > EDITOR_LIMIT -> "编辑框最多容纳 $EDITOR_LIMIT 个字符，本次输入未写入。"
    '\u0000' in value -> "文字中含无效字符，本次输入未写入。"
    else -> ""
}

internal fun chatLines(value: String) = value.lineSequence().count()

internal fun malformedText(value: String) = value.indices.any { i ->
    val c = value[i]
    c.isHighSurrogate() && value.getOrNull(i + 1)?.isLowSurrogate() != true ||
        c.isLowSurrogate() && value.getOrNull(i - 1)?.isHighSurrogate() != true
}

internal fun textProblem(value: String) = when {
    value.isBlank() -> "请输入要发送的文字。"
    '\u0000' in value -> "文字中含无效字符。"
    value.length > CHAT_LIMIT -> "超出 ${value.length - CHAT_LIMIT} 个字符，请缩短内容。"
    chatLines(value) > LINE_LIMIT -> "聊天框最多显示 $LINE_LIMIT 行，请减少换行。"
    malformedText(value) -> "文字中含不完整的字符，请重新输入。"
    else -> ""
}

/** An optional asynchronous transform (e.g. translation) sits before validation and OSC encoding. */
internal fun interface TextProcessor {
    suspend fun process(text: String): String
}

internal object Chatbox {
    fun packet(message: String, publish: Boolean, sound: Boolean = false): ByteArray {
        require(textProblem(message).isEmpty())
        val bytes = ByteArrayOutputStream()
        fun field(value: String) {
            bytes.write(value.toByteArray(Charsets.UTF_8))
            do { bytes.write(0) } while (bytes.size() % 4 != 0)
        }
        field("/chatbox/input")
        field(",s" + (if (publish) "T" else "F") + (if (sound) "T" else "F"))
        field(message)
        return bytes.toByteArray()
    }

    fun send(destination: InetSocketAddress, message: String, publish: Boolean, sound: Boolean = false) {
        send(destination, message, publish, sound, {}, { write -> write(); true })
    }

    fun send(destination: InetSocketAddress, message: String, publish: Boolean, sound: Boolean,
             bind: (DatagramSocket) -> Unit, sendIfCurrent: (() -> Unit) -> Boolean): Boolean {
        val data = packet(message, publish, sound)
        return DatagramSocket(null).use { socket ->
            socket.broadcast = false
            bind(socket)
            val packet = DatagramPacket(data, data.size, destination)
            sendIfCurrent { socket.send(packet) }
        }
    }
}
