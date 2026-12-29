package io.pocketosc.sharing

import io.pocketosc.translation.AudioSegment
import io.pocketosc.translation.Recognizer
import io.pocketosc.translation.TranslationLine
import io.pocketosc.translation.Translator
import io.pocketosc.translation.mtLanguages
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Only the two explicitly selected offline adapters are reachable from the wire. */
internal data class ModelOffer(val speech: String, val text: String) {
    init {
        require(speech.isNotBlank() || text.isNotBlank())
        for (name in listOf(speech, text)) {
            require(name.length <= 96 && name.none { it.isISOControl() || Character.getType(it) == Character.FORMAT.toInt() })
        }
    }
    fun label(asr: Boolean) = if (asr) speech else text
    fun available(asr: Boolean) = label(asr).isNotBlank()
}

internal class SharedEngines(val offer: ModelOffer, val speech: Recognizer?, val text: Translator?) {
    init {
        require((speech != null) == offer.available(true) && (text != null) == offer.available(false))
    }

    suspend fun infer(frame: ModelFrame): ModelFrame {
        val line = when (frame.kind) {
            ModelFrame.SPEECH -> {
                val engine = checkNotNull(speech)
                val pcm = ShortArray(frame.data.size / 2)
                ByteBuffer.wrap(frame.data).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(pcm)
                frame.clear()
                try {
                    engine.recognize(AudioSegment(0, 0, 0, pcm.size / 16L, pcm, 0, AudioSegment.End.SILENCE))
                } finally { pcm.fill(0) }
            }
            ModelFrame.TRANSLATE -> {
                val (target, source) = frame.line()
                require(target in mtLanguages && source.isNotBlank() && source.length <= 4096)
                TranslationLine(target, checkNotNull(text).translate(TranslationLine("und", source), target))
            }
            else -> throw IOException()
        }
        return ModelFrame.line(ModelFrame.RESULT, frame.id, line.language, line.text)
    }
}

internal const val SHARED_LOST = "局域网模型已断开，请重新连接或选择其他模型。"
internal const val SHARED_FAILED = "局域网模型处理失败，请检查共享设备。"
/** A single clip can fail without ending a healthy connection or the capture loop. */
internal class SharedModelFailure(val requestOnly: Boolean = false) : IOException()

/** Lengths are checked before allocation. No URLs, file names, prompts or shell commands. */
internal class ModelFrame(val kind: Int, val id: Int, val data: ByteArray = byteArrayOf()) {
    init { validate(kind, id, data.size) }

    fun clear() = data.fill(0)

    fun write(out: DataOutputStream) {
        out.writeByte(kind)
        out.writeInt(id)
        out.writeInt(data.size)
        out.write(data)
        out.flush()
    }

    fun line(): TranslationLine {
        val offset = data.indexOf(0)
        require(offset in 2..8)
        val tag = data.decodeToString(0, offset, true)
        val text = data.decodeToString(offset + 1, data.size, true)
        require(tag.all { it in 'a'..'z' } && '\u0000' !in text)
        return TranslationLine(tag, text)
    }

    companion object {
        const val SPEECH = 1
        const val TRANSLATE = 2
        const val RESULT = 3
        const val FAILED = 4
        const val CANCEL = 5
        const val PING = 6
        const val PONG = 7
        private const val MAX_SAMPLES = 16 * 16_000

        private fun validate(kind: Int, id: Int, size: Int) {
            require(if (kind == PING || kind == PONG) id == 0 else id > 0)
            require(when (kind) {
                SPEECH -> size in 800..MAX_SAMPLES * 2 && size % 2 == 0
                TRANSLATE, RESULT -> size in 3..16_400
                FAILED, CANCEL, PING, PONG -> size == 0
                else -> false
            })
        }

        fun read(input: DataInputStream): ModelFrame {
            val kind = input.readUnsignedByte()
            val id = input.readInt()
            val length = input.readInt()
            validate(kind, id, length)
            val frame = ModelFrame(kind, id, ByteArray(length))
            try { input.readFully(frame.data) }
            catch (error: IOException) { frame.clear(); throw error }
            return frame
        }

        fun speech(id: Int, pcm: ShortArray): ModelFrame {
            require(pcm.size in 400..MAX_SAMPLES)
            val bytes = ByteArray(pcm.size * 2)
            ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(pcm)
            return ModelFrame(SPEECH, id, bytes)
        }

        fun line(kind: Int, id: Int, tag: String, text: String): ModelFrame {
            require(tag.length in 2..8 && tag.all { it in 'a'..'z' } && '\u0000' !in text && text.length <= 16_384)
            return ModelFrame(kind, id, (tag + '\u0000' + text).encodeToByteArray(throwOnInvalidSequence = true))
        }
    }
}
