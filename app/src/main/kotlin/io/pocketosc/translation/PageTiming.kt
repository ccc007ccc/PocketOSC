package io.pocketosc.translation

internal fun pageDurationMs(text: String): Long = (2_000L + text.length * 1_000L / 30).coerceIn(3_000L, 7_000L)
