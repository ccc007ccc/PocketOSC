package io.pocketfbt.translation

/** Local fixtures, never a fallback for a failed model or a source of public messages. */
internal enum class PreviewSample(val title: String, private vararg val markers: Int) {
    SHORT("短句", 1), LONG("长句", 2), PAIR("连续两句", 1, 3);

    // Only the fake recognizer interprets these constant PCM markers. Exercise both
    // end-of-silence and normal mute, with unrelated frames before/after the open turn.
    fun segments(): List<AudioSegment> {
        var time = 0L
        var frame = ShortArray(Segmenter.FRAME_SAMPLES)
        val captured = mutableListOf<AudioSegment>()
        val gate = MicGate(AudioSource { frame.copyOf() }, { time },
            { if (it[0].toInt() == 0) Vad.SILENCE else Vad.SPEECH }, captured::add)
        fun feed(marker: Int, count: Int) {
            frame = ShortArray(Segmenter.FRAME_SAMPLES) { marker.toShort() }
            repeat(count) {
                gate.read()
                time += Segmenter.FRAME_MS
            }
        }
        gate.start()
        try {
            feed(-1, 10)
            gate.signal(MicSignal.MUTED)
            feed(-1, 10)
            gate.signal(MicSignal.OPEN)
            for ((index, marker) in markers.withIndex()) {
                if (index > 0) feed(0, 30)
                feed(marker, if (marker == 2) 210 else 50)
            }
            gate.signal(MicSignal.MUTED)
            feed(-1, 10)
            return captured
        } finally {
            gate.stop()
        }
    }

    suspend fun pages(options: TranslationOptions): List<TranslationPage> {
        val results = TranslationBatch(sampleRecognizer, sampleTranslator).preview(segments(), options)
        check(results.all { it.missing.isEmpty() })
        return PagePlanner.plan(results.map { it.sentence }, options.showOriginal, options.labels)
    }
}

private val phrases = listOf(
    mapOf("zh" to "在镜子前等我。", "en" to "Wait for me in front of the mirror.",
        "ja" to "鏡の前で待って。", "ko" to "거울 앞에서 기다려 줘."),
    mapOf("zh" to "你们先在蓝色传送门旁边等我，我去入口找一下小林，我们五分钟后在二楼的镜子前集合。",
        "en" to "Wait by the blue portal while I look for Lin at the entrance. Let's meet in front of the mirror upstairs in five minutes.",
        "ja" to "青いポータルのそばで待っててね。入口に小林さんを探しに行くから、5分後に2階の鏡の前で集合しよう。",
        "ko" to "파란색 포털 옆에서 기다려 줘. 나는 입구에서 샤오린을 찾아볼게. 5분 뒤에 2층 거울 앞에서 만나자."),
    mapOf("zh" to "我去叫小林。", "en" to "I'll go get Lin.",
        "ja" to "小林さんを呼んでくるね。", "ko" to "샤오린을 불러올게.")
)

private val sampleRecognizer = Recognizer { segment ->
    val marker = segment.pcm.first { it.toInt() != 0 }.toInt()
    TranslationLine("zh", phrases[marker - 1].getValue("zh"))
}
private val sampleTranslator = Translator { source, target ->
    phrases.single { it[source.language] == source.text }.getValue(target)
}

internal fun pageDurationMs(text: String): Long = (2_000L + text.length * 1_000L / 30).coerceIn(3_000L, 7_000L)
