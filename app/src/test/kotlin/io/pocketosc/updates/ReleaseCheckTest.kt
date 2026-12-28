package io.pocketosc.updates

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ReleaseCheckTest {
    private val api = "https://api.github.com/repos/ccc007ccc/PocketOSC/releases/latest"
    private val latest = "https://github.com/ccc007ccc/PocketOSC/releases/latest"
    private val prefix = "https://github.com/ccc007ccc/PocketOSC/releases/tag/"

    private fun published(tag: String = "v0.7.0") = JSONObject()
        .put("tag_name", tag).put("draft", false).put("prerelease", false)
        .put("html_url", prefix + tag).put("body", "## Update\n- Fixes")

    @Test fun numericVersionsIgnoreBuildMetadataAndAcceptOptionalPrefix() {
        fun status(local: String, tag: String) = Release.fromApi(local, published(tag)).status
        assertEquals(ReleaseStatus.AVAILABLE, status("0.9.17", "v0.10.0"))
        assertEquals(ReleaseStatus.AVAILABLE, status("1.5.9", "1.5.12"))
        assertEquals(ReleaseStatus.AVAILABLE, status("v1.0.0-beta.2", "1.0.0"))
        assertEquals(ReleaseStatus.AVAILABLE, status("2.3.4", "V10000000000000000000000.0.0"))
        assertEquals(ReleaseStatus.CURRENT, status("1.3.2+arm64", "v1.3.2+build.10"))
        assertEquals(ReleaseStatus.AHEAD, status("10.0.0", "v9.99.999"))
        val newer = Release.fromApi("0.6.0", published("v0.3.0"))
        assertEquals(ReleaseStatus.AHEAD, newer.status)
        assertEquals("0.3.0", newer.version)
        assertNull(newer.page)
        assertTrue(newer.notes.isEmpty())
    }

    @Test fun rejectBadVersionsDraftsAndPreviewLabelsEvenWhenGitHubMarksStable() {
        for (tag in listOf("", "0", "1.0", "1.2.3.4", "1.2.-3", "1.02.3", "1.2.03", " v1.0.0", "vx.2.3",
                "1.2.3 ", "1.2.3+", "1.2.3-rc.01", "1.2.3-rc..2", "1.2.3/tag", "0".repeat(400))) {
            assertEquals(tag, ReleaseStatus.INVALID, Release.fromApi("0.1.0", published(tag)).status)
        }
        for (tag in listOf("v2.0.0-rc.2+build.9", "v2.0.0-alpha", "v1.0.0-1")) {
            assertEquals(tag, ReleaseStatus.UNPUBLISHED, Release.fromLocation("0.1.0", prefix + tag).status)
        }
        for (flag in listOf("draft", "prerelease")) {
            assertEquals(ReleaseStatus.UNPUBLISHED, Release.fromApi("0.1.0", published().put(flag, true)).status)
            assertEquals(ReleaseStatus.INVALID, Release.fromApi("0.1.0", published().put(flag, "false")).status)
            assertEquals(ReleaseStatus.INVALID, Release.fromApi("0.1.0", published().apply { remove(flag) }).status)
        }
        assertEquals(ReleaseStatus.INVALID, Release.fromApi("n/a", published()).status)
    }

    @Test fun browserTargetMustExactlyMatchOfficialProjectAndVersion() {
        val tag = "v0.7.0"
        for (other in listOf(
            "http://github.com/ccc007ccc/PocketOSC/releases/tag/$tag",
            "https://github.com.example/ccc007ccc/PocketOSC/releases/tag/$tag",
            "https://github.com@other.example/ccc007ccc/PocketOSC/releases/tag/$tag",
            "https://github.com/ccc007ccc/PocketOSC1/releases/tag/$tag",
            "$prefix$tag?next=https://example.net", "$prefix$tag#topic", "$prefix$tag/../../x",
            "$prefix$tag%2fasset", "javascript:alert(1)", "/ccc007ccc/PocketOSC/releases/tag/$tag",
        )) {
            assertEquals(other, ReleaseStatus.INVALID, Release.fromLocation("0.6.0", other).status)
            assertEquals(other, ReleaseStatus.INVALID, Release.fromApi("0.6.0", published().put("html_url", other)).status)
        }
        assertEquals(ReleaseStatus.INVALID, Release.fromApi("0.6.0", published().put("html_url", prefix + "v1.0.0")).status)
        assertEquals(ReleaseStatus.INVALID, Release.fromLocation("0.6.0", null).status)
        assertEquals(prefix + tag, Release.fromLocation("0.6.0", prefix + tag).page)
    }

    @Test fun notesAreBoundedPlainTextAndDoNotBreakSurrogatePairs() {
        val notes = "## Release\n- **Faster** [loading](https://example.net)\r\n" +
            "~~~sh\nignored\n~~~\n![image](https://example.net)\n* 字幕\u202E更新 by @user in https://example.net\n" +
            "1. Three\n+ Four\n+ Five"
        assertEquals("Faster loading\n字幕更新\nThree\nFour", summarize(notes))
        assertEquals("a".repeat(238) + "…", summarize("a".repeat(238) + "🌐" + "x".repeat(600)))
        assertTrue(summarize("<!-- hidden -->\n## Title\n---").isEmpty())
    }

    @Test fun localizedNotesSelectOnlyTheAppLanguageAndIgnoreExamples() {
        val notes = """
            ## 简体中文
            - 字幕
            - 发送
            - 模型
            - 更新
            ~~~
            ## English
            Ignore this example
            ~~~
            ## English
            * Captions
            ## 日本語
            * 字幕を表示
            ## 한국어
            * 자막
            ## Checksums
            SHA256SUMS
        """.trimIndent()
        val apiResponse = published().put("body", notes)
        for ((language, expected) in mapOf("zh" to "字幕\n发送\n模型\n更新", "en" to "Captions",
                "ja" to "字幕を表示", "ko" to "자막", "fr" to "Captions")) {
            assertEquals(expected, Release.fromApi("0.6.2", apiResponse, language).notes)
        }
        assertEquals("Fixes", Release.fromApi("0.6.2", published(), "ja").notes)
    }

    private open class Connection(
        url: URL, private val status: Int, private val body: String = "", private val location: String? = null,
    ) : HttpURLConnection(url) {
        val closed = CountDownLatch(1)
        var read = false
        override fun connect() = Unit
        override fun disconnect() = closed.countDown()
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getHeaderField(name: String?) = if (name == "Location") location else null
        override fun getContentLengthLong() = -1L
        override fun getInputStream(): InputStream {
            read = true
            return ByteArrayInputStream(body.toByteArray())
        }
    }

    @Test fun successfulCheckUsesOnlyOneAnonymousGet() = runBlocking {
        val calls = mutableListOf<Connection>()
        val checker = ReleaseCheck { url ->
            Connection(url, 200, published().toString()).also { calls += it }
        }
        assertTrue(calls.isEmpty())
        val result = checker.check("0.6.0")
        assertEquals(Release(ReleaseStatus.AVAILABLE, "0.7.0", "Fixes", prefix + "v0.7.0"), result)
        val call = calls.single()
        assertEquals(api, call.url.toString())
        assertEquals("GET", call.requestMethod)
        assertFalse(call.instanceFollowRedirects)
        assertFalse(call.doOutput)
        assertFalse(call.useCaches)
        assertNull(call.getRequestProperty("Authorization"))
        assertNull(call.getRequestProperty("Cookie"))
        assertTrue(call.connectTimeout > 0 && call.readTimeout > 0)
        assertEquals(0L, call.closed.count)
    }

    @Test fun limitFallbackReadsOnlyTheLocationFromTheOfficialLatestPage() = runBlocking {
        for (status in listOf(403, 429)) {
            val calls = mutableListOf<Connection>()
            val result = ReleaseCheck { url ->
                val call = if (calls.isEmpty()) Connection(url, status)
                    else Connection(url, 302, location = prefix + "v0.3.0")
                calls += call
                call
            }.check("0.6.0")
            assertEquals(Release(ReleaseStatus.AHEAD, "0.3.0"), result)
            assertEquals(listOf(api, latest), calls.map { it.url.toString() })
            assertTrue(calls.all { !it.instanceFollowRedirects && !it.read && it.closed.count == 0L })
        }
        val invalid = ReleaseCheck { url ->
            if (url.toString() == api) Connection(url, 403)
            else Connection(url, 302, location = "https://example.net/v1.0.0")
        }.check("0.6.0")
        assertEquals(ReleaseStatus.INVALID, invalid.status)
        assertNull(invalid.page)
    }

    @Test fun failuresNeverBecomeSuccessfulChecksOrOpenResponseLinks() = runBlocking {
        suspend fun status(code: Int, body: String = "") = ReleaseCheck { url ->
            Connection(url, code, body, location = prefix + "v0.9.9")
        }.check("0.6.0").status
        assertEquals(ReleaseStatus.UNPUBLISHED, status(404))
        assertEquals(ReleaseStatus.LIMITED, status(429))
        assertEquals(ReleaseStatus.TIMEOUT, status(504))
        assertEquals(ReleaseStatus.NETWORK, status(503))
        assertEquals(ReleaseStatus.INVALID, status(302))
        assertEquals(ReleaseStatus.INVALID, status(200, "<html>not a release</html>"))
        assertEquals(ReleaseStatus.INVALID, status(200, published().put("body", "a".repeat(524_289)).toString()))
        assertEquals(ReleaseStatus.TIMEOUT, ReleaseCheck { throw SocketTimeoutException() }.check("1.0.0").status)
        assertEquals(ReleaseStatus.NETWORK, ReleaseCheck { throw IOException() }.check("1.0.0").status)
    }

    @Test fun leavingDuringCheckDisconnectsWithoutLaunchingFallback() = runBlocking {
        val started = CountDownLatch(1)
        val call = object : Connection(URL(api), 403) {
            override fun getResponseCode(): Int {
                started.countDown()
                closed.await(5, TimeUnit.SECONDS)
                return 403
            }
        }
        val seen = mutableListOf<String>()
        val task = async(Dispatchers.Default) {
            ReleaseCheck { url -> seen += url.toString(); call }.check("0.6.0")
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        task.cancelAndJoin()
        assertTrue(call.closed.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(api), seen)
    }
}
