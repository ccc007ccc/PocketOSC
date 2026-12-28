package io.pocketosc.updates

import org.json.JSONObject
import java.math.BigInteger

internal const val REPOSITORY = "https://github.com/ccc007ccc/PocketOSC"
private const val TAG_PAGE = "$REPOSITORY/releases/tag/"

internal enum class ReleaseStatus {
    AVAILABLE, CURRENT, AHEAD, UNPUBLISHED, LIMITED, TIMEOUT, NETWORK, INVALID
}

internal data class Release(
    val status: ReleaseStatus,
    val version: String = "",
    val notes: String = "",
    val page: String? = null,
) {
    companion object {
        fun fromApi(installed: String, json: JSONObject, language: String = ""): Release {
            val draft = json.opt("draft") as? Boolean ?: return Release(ReleaseStatus.INVALID)
            val preview = json.opt("prerelease") as? Boolean ?: return Release(ReleaseStatus.INVALID)
            if (draft || preview) return Release(ReleaseStatus.UNPUBLISHED)
            val tag = json.opt("tag_name") as? String ?: return Release(ReleaseStatus.INVALID)
            if (json.has("html_url") && json.opt("html_url") != TAG_PAGE + tag)
                return Release(ReleaseStatus.INVALID)
            return compare(installed, tag, json.opt("body") as? String, language)
        }

        // Read a single Location header. Never visit a destination provided by the server.
        fun fromLocation(installed: String, location: String?): Release {
            if (location == null || !location.startsWith(TAG_PAGE)) return Release(ReleaseStatus.INVALID)
            return compare(installed, location.removePrefix(TAG_PAGE), null, "")
        }

        private fun compare(installed: String, tag: String, body: String?, language: String): Release {
            val remote = Version.parse(tag) ?: return Release(ReleaseStatus.INVALID)
            if (remote.preview) return Release(ReleaseStatus.UNPUBLISHED)
            val local = Version.parse(installed) ?: return Release(ReleaseStatus.INVALID)
            val order = compareValuesBy(remote, local, Version::major, Version::minor, Version::patch)
            val status = when {
                order < 0 -> ReleaseStatus.AHEAD
                order > 0 || local.preview -> ReleaseStatus.AVAILABLE
                else -> ReleaseStatus.CURRENT
            }
            val display = tag.removePrefix("v").removePrefix("V")
            // A development install must never suggest replacing itself with an older build.
            if (status == ReleaseStatus.AHEAD) return Release(status, display)
            return Release(status, display, summarize(body.orEmpty(), language), TAG_PAGE + tag)
        }
    }
}

/** SemVer core components are numeric. Build metadata has no effect on precedence. */
private data class Version(val major: BigInteger, val minor: BigInteger, val patch: BigInteger, val preview: Boolean) {
    companion object {
        private const val NUMBER = "(0|[1-9][0-9]*)"
        private const val IDENTIFIERS = "[A-Za-z0-9-]+(?:\\.[A-Za-z0-9-]+)*"
        private val pattern = Regex("[vV]?$NUMBER\\.$NUMBER\\.$NUMBER(?:-($IDENTIFIERS))?(?:\\+$IDENTIFIERS)?")

        fun parse(tag: String): Version? {
            if (tag.length !in 5..100) return null
            val match = pattern.matchEntire(tag) ?: return null
            val (major, minor, patch, preview) = match.destructured
            if (preview.split('.').any { it.length > 1 && it[0] == '0' && it.all(Char::isDigit) }) return null
            return Version(major.toBigInteger(), minor.toBigInteger(), patch.toBigInteger(), preview.isNotEmpty())
        }
    }
}

private val markdownLink = Regex("""!?\[([^\]\n]*)]\([^\n)]*\)""")
private val urlOrHtml = Regex("""(?:\s+by @[\w-]+ in )?https?://\S+|<[^>]*>""")
private val control = Regex("""[\p{Cc}\u202A-\u202E\u2066-\u2069]""")
private val item = Regex("""^(?:[-+*>]|\d+[.)])\s+""")
private val noteLanguages = mapOf("## 简体中文" to "zh", "## English" to "en", "## 日本語" to "ja", "## 한국어" to "ko")

/** Keep a short, plain-text preview. Release text can never create buttons or clickable links. */
internal fun summarize(markdown: String, language: String = ""): String {
    var fence: String? = null
    val sections = linkedMapOf<String, MutableList<String>>()
    var section = ""
    for (row in markdown.take(8192).lineSequence()) {
        val line = row.trim()
        if (fence != null) {
            if (line.startsWith(fence)) fence = null
            continue
        }
        if (line.startsWith("~~~") || line.startsWith("```")) {
            fence = line.take(3)
            continue
        }
        if (line.startsWith("## ")) section = noteLanguages[line].orEmpty()
        if (line.startsWith('#') || line.startsWith("<!--")) continue
        val lines = sections.getOrPut(section) { mutableListOf() }
        if (lines.size == 4 || lines.sumOf(String::length) > 240) continue
        val text = markdownLink.replace(item.replaceFirst(line, "")) {
            if (it.value.startsWith('!')) "" else it.groupValues[1]
        }.replace(urlOrHtml, "").replace(control, "").replace("**", "").replace("`", "").trim()
        if (text.isEmpty() || text.all { it in "-_*: " }) continue
        lines += text
    }
    // Plain releases still work. A localized release never mixes two languages in one preview.
    val available = sections.filterValues { it.isNotEmpty() }
    val lines = available[language] ?: available["en"] ?: available.values.firstOrNull() ?: return ""
    val result = lines.joinToString("\n")
    return if (result.length <= 240) result
    else result.take(239).dropLastWhile { it.isHighSurrogate() || it.isWhitespace() } + "…"
}
