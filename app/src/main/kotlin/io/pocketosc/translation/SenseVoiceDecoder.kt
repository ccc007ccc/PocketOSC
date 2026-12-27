package io.pocketosc.translation

import java.nio.FloatBuffer

/** Greedy CTC decoding for the indexed SentencePiece table supplied with this export. */
internal class SenseVoiceDecoder(table: Sequence<String>, val vocabularySize: Int) {
    private val tokens = table.mapIndexed { index, line ->
        val separator = line.lastIndexOf(' ')
        require(separator > 0 && line.substring(separator + 1).toInt() == index)
        line.substring(0, separator).replace('▁', ' ')
    }.toList()

    init {
        require(tokens.size == vocabularySize && tokens.take(3) == listOf("<unk>", "<s>", "</s>"))
    }

    fun decode(logits: FloatBuffer, checkActive: () -> Unit = {}): TranslationLine {
        require(logits.hasRemaining() && logits.remaining() % vocabularySize == 0)
        val scores = FloatArray(vocabularySize)
        var previous = 0
        var language = "und"
        val text = StringBuilder()
        while (logits.hasRemaining()) {
            checkActive()
            // Copy only one row from the pinned direct buffer. Avoid returning a
            // second managed copy of all logits from OnnxTensor.getFloatBuffer().
            logits.get(scores)
            var id = 0
            for (i in 1 until scores.size) if (scores[i] > scores[id]) id = i
            check(scores[id].isFinite())
            val repeat = id == previous
            previous = id
            // Blank resets the previous token. This keeps separated repeats.
            if (repeat || id <= 2) continue
            val token = tokens[id]
            if (token.startsWith("<|")) {
                when (token) {
                    "<|zh|>", "<|en|>", "<|yue|>", "<|ja|>", "<|ko|>" ->
                        if (language == "und") language = token.substring(2, token.length - 2)
                    "<|nospeech|>" -> return TranslationLine("und", "")
                }
                // Language, emotion, event and punctuation controls never reach chat.
                continue
            }
            text.append(token)
        }
        return TranslationLine(language, text.toString().trim())
    }
}
