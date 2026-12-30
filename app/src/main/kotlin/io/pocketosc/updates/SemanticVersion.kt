package io.pocketosc.updates

import java.math.BigInteger

/** SemVer precedence. Build metadata is deliberately absent from the comparison key. */
@ConsistentCopyVisibility
internal data class SemanticVersion private constructor(
    private val major: BigInteger,
    private val minor: BigInteger,
    private val patch: BigInteger,
    private val identifiers: List<String>,
) : Comparable<SemanticVersion> {
    val preview get() = identifiers.isNotEmpty()

    override fun compareTo(other: SemanticVersion): Int {
        val core = compareValuesBy(this, other, { it.major }, { it.minor }, { it.patch })
        if (core != 0) return core
        if (preview != other.preview) return if (preview) -1 else 1
        for (index in 0 until minOf(identifiers.size, other.identifiers.size)) {
            val left = identifiers[index]
            val right = other.identifiers[index]
            if (left == right) continue
            val a = left.toBigIntegerOrNull()?.takeIf { left.all(Char::isDigit) }
            val b = right.toBigIntegerOrNull()?.takeIf { right.all(Char::isDigit) }
            return when {
                a == null && b == null -> left.compareTo(right)
                a == null -> 1
                b == null -> -1
                else -> a.compareTo(b)
            }
        }
        return identifiers.size.compareTo(other.identifiers.size)
    }

    companion object {
        private const val NUMBER = "(0|[1-9][0-9]*)"
        private const val IDENTIFIERS = "[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*"
        private val pattern = Regex("$NUMBER\\.$NUMBER\\.$NUMBER(?:-($IDENTIFIERS))?(?:\\+$IDENTIFIERS)?")

        fun parse(text: String): SemanticVersion? {
            if (text.length !in 5..100) return null
            val match = pattern.matchEntire(text) ?: return null
            val (major, minor, patch, preview) = match.destructured
            val identifiers = if (preview.isEmpty()) emptyList() else preview.split('.')
            if (identifiers.any { it.length > 1 && it[0] == '0' && it.all(Char::isDigit) }) return null
            return SemanticVersion(major.toBigInteger(), minor.toBigInteger(), patch.toBigInteger(), identifiers)
        }

        fun parseTag(tag: String): SemanticVersion? =
            if (tag.length > 100) null else parse(if (tag.startsWith('v', ignoreCase = true)) tag.drop(1) else tag)
    }
}
