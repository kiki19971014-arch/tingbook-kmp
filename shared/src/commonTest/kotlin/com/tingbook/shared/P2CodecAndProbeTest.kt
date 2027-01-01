package com.tingbook.shared

import com.tingbook.shared.codec.BasicAuth
import com.tingbook.shared.codec.CookieMerge
import com.tingbook.shared.codec.Hex
import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.codec.UrlCodec
import com.tingbook.shared.domain.AudioExtensions
import com.tingbook.shared.domain.naturalCompare
import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.WebDavAuth
import com.tingbook.shared.net.SetCookieParser
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.playback.RemoteProfile
import com.tingbook.shared.playback.WmaHeader
import com.tingbook.shared.remote.RemoteCredentialsProvider
import com.tingbook.shared.remote.RemoteLinkProbe
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith

class P2CodecAndProbeTest {

    @AfterTest
    fun tearDown() {
        P2MockSupport.reset()
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials = RemoteCredentials()
            override fun updateQuarkCookie(cookie: String) = Unit
        })
        PlatformBridge.registerDiagnosticsSink { _, _ -> }
    }

    // ---------- JsonOpt ----------

    @Test
    fun jsonOptHasKeyEvenWhenValueIsNull() {
        val obj = JsonOpt.parseObject("""{"dir":null,"status":200}""")
        assertNotNull(obj)
        assertTrue(JsonOpt.has(obj, "dir"))
        assertFalse(JsonOpt.has(obj, "missing"))
        assertEquals("200", JsonOpt.optString(obj, "status"))
        assertEquals("", JsonOpt.optString(obj, "dir"))
        assertEquals("fallback", JsonOpt.optString(obj, "dir", "fallback"))
    }

    @Test
    fun jsonOptNumericLiteralsAndBooleanStrings() {
        val obj = JsonOpt.parseObject(
            """{"fs_id":1234567890123,"size":"4096","dir":"true","flag":"false","name":"三体"}"""
        )
        assertNotNull(obj)
        assertEquals("1234567890123", JsonOpt.optString(obj, "fs_id"))
        assertEquals(1234567890123L, JsonOpt.optLong(obj, "fs_id"))
        assertEquals(4096L, JsonOpt.optLong(obj, "size"))
        assertTrue(JsonOpt.optBoolean(obj, "dir"))
        assertFalse(JsonOpt.optBoolean(obj, "flag"))
        assertEquals("三体", JsonOpt.optString(obj, "name"))
        assertEquals(7, JsonOpt.optInt(obj, "absent", 7))
    }

    @Test
    fun jsonOptCompactJsonArrayHasNoSpaces() {
        assertEquals("[123,456]", JsonOpt.compactJsonArray(listOf("123", "456")))
        assertEquals("""["abc",123]""", JsonOpt.compactJsonArray(listOf("abc", "123")))
        assertNull(JsonOpt.parseObject("not-json"))
        val obj = buildJsonObject { put("list", JsonOpt.json.parseToJsonElement("""[1,2]""")) }
        assertTrue(JsonOpt.optJSONArray(obj, "list")?.size == 2)
        assertTrue(JsonOpt.optJSONObject(obj, "nested") == null)
    }

    // ---------- UrlCodec（主理人 Q1 裁决：Java URLEncoder UTF-8 逐字节等价） ----------

    @Test
    fun urlEncodeUtf8MatchesJavaUrlEncoder() {
        assertEquals("a+b*c%7Ed-_.%E4%B8%AD", UrlCodec.urlEncodeUtf8("a b*c~d-_.中"))
        assertEquals("%2F%3F%26%3D%25%5B%5D%2C", UrlCodec.urlEncodeUtf8("/?&=%[],"))
        assertEquals("*%7E", UrlCodec.urlEncodeUtf8("*~"))
        assertEquals("+", UrlCodec.urlEncodeUtf8(" "))
    }

    @Test
    fun encodePathPreserveSlashAndSpaceAsPercent20() {
        assertEquals("a%20b/c%2Bd", UrlCodec.encodePath("a b/c+d"))
    }

    @Test
    fun decodeHrefPreservesPlusAndRejectsInvalidPercent() {
        assertEquals("A+前缀.mp3", UrlCodec.decodeHref("A+%E5%89%8D%E7%BC%80.mp3"))
        assertFailsWith<IllegalArgumentException> { UrlCodec.decodeHref("/dav/%ZZ.mp3") }
        assertFailsWith<IllegalArgumentException> { UrlCodec.decodeHref("/dav/%2") }
    }

    @Test
    fun resolveHrefMatchesJavaUrlWithoutDotDotNormalization() {
        assertEquals("https://dav.test/dav/a/b.mp3", UrlCodec.resolveHref("https://dav.test/dav/", "a/b.mp3"))
        assertEquals("https://dav.test/other.mp3", UrlCodec.resolveHref("https://dav.test/dav/a/", "/other.mp3"))
        assertEquals("https://dav.test/dav/../x.mp3", UrlCodec.resolveHref("https://dav.test/dav/", "../x.mp3"))
        assertEquals("https://other.test/x", UrlCodec.resolveHref("https://dav.test/dav/", "https://other.test/x"))
    }

    // ---------- BasicAuth / CookieMerge / Hex / SetCookieParser ----------

    @Test
    fun basicAuthMatchesOkHttpCredentials() {
        assertEquals("Basic dXNlcjpwYXNz", BasicAuth.encode("user", "pass"))
        assertEquals("Basic YWRtaW46", BasicAuth.encode("admin", ""))
        // ISO-8859-1 对非拉丁字符按 '?' 处理
        assertEquals("Basic Pz86cGFzcw==", BasicAuth.encode("用户", "pass"))
    }

    @Test
    fun cookieMergeOnlyReturnsNewStringWhenChanged() {
        val initial = "a=1; __pus=p; __puus=old"
        assertSame(initial, CookieMerge.absorbSetCookie(initial, listOf("__puus=old; Path=/; HttpOnly")))
        assertEquals(
            "a=1; __pus=p; __puus=new",
            CookieMerge.absorbSetCookie(initial, listOf("__puus=new; Path=/"))
        )
        assertEquals("a=1; __pus=p", CookieMerge.stripCookie(initial, "__puus"))
    }

    @Test
    fun hexAndSetCookieParser() {
        assertEquals("00FF10AB", Hex.toUpperHex(byteArrayOf(0, -1, 16, -85)))
        val merged = listOf(
            "a=1; Expires=Wed, 21 Oct 2015 07:28:00 GMT, b=2; Path=/"
        )
        assertEquals(
            listOf("a=1; Expires=Wed, 21 Oct 2015 07:28:00 GMT", "b=2; Path=/"),
            SetCookieParser.normalize(merged)
        )
    }

    // ---------- domain ----------

    @Test
    fun naturalCompareAndAudioExtensions() {
        assertTrue(naturalCompare("第2集.mp3", "第10集.mp3") < 0)
        assertTrue(AudioExtensions.isCloudAudio("a.mp4"))
        assertFalse(AudioExtensions.isWebDavAudio("a.mp4"))
        assertFalse(AudioExtensions.isWebDavAudio("a.m4v"))
        assertTrue(AudioExtensions.isWebDavAudio("A.MP3"))
        assertEquals("第2集", AudioExtensions.titleOf("第2集.mp3"))
        assertEquals("mp3", AudioExtensions.extOf("第2集.MP3"))
    }

    // ---------- RemoteProfile ----------

    @Test
    fun remoteProfileUaAndHeadersAreDynamic() {
        assertEquals("pan.baidu.com", RemoteProfile.ua(SourceType.BAIDU))
        assertEquals("quark-cloud-drive/2.5.20", RemoteProfile.ua(SourceType.QUARK))
        assertEquals(RemoteProfile.WEB_UA, RemoteProfile.ua(SourceType.WEBDAV))

        var current = RemoteCredentials(quarkCookie = "q1", baiduCookie = "b1", webDavAuth = WebDavAuth("u", "p"))
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials = current
            override fun updateQuarkCookie(cookie: String) = Unit
        })
        assertEquals("q1", RemoteProfile.headers(SourceType.QUARK)["Cookie"])
        assertEquals("q-snapshot", RemoteProfile.headers(SourceType.QUARK, "q-snapshot")["Cookie"])
        assertEquals(4, RemoteProfile.headers(SourceType.BAIDU).size)
        assertEquals("XMLHttpRequest", RemoteProfile.headers(SourceType.BAIDU)["X-Requested-With"])
        assertEquals("Basic dTpw", RemoteProfile.headers(SourceType.WEBDAV)["Authorization"])

        current = RemoteCredentials(quarkCookie = "q2")
        assertEquals("q2", RemoteProfile.headers(SourceType.QUARK)["Cookie"])
        assertTrue(RemoteProfile.headers(SourceType.WEBDAV).isEmpty())
    }

    // ---------- RemoteLinkProbe ----------

    @Test
    fun probeClassifiesByMagicAndForcesBaiduUa() = runTestCompatible {
        var seenUa = ""
        P2MockSupport.install { request ->
            seenUa = request.headers[HttpHeaders.UserAgent].orEmpty()
            respond(
                content = byteArrayOf(0x49, 0x44, 0x33, 0x03, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                status = HttpStatusCode.OK,
                headers = headersOf(HttpHeaders.ContentType, "text/html")
            )
        }
        val result = RemoteLinkProbe.probe("https://dl.test/a.mp3", SourceType.BAIDU, "cookie", "other-ua")
        assertEquals("pan.baidu.com", seenUa)
        assertTrue(result.kind is RemoteLinkProbe.Kind.Mp3)
        assertEquals("49443303000000000000000000000000", result.headHex)
        assertTrue(result.isRecognizedAudio)
        assertTrue(result.playable)
    }

    @Test
    fun probeDetectsHtmlJsonAndFailure() = runTestCompatible {
        P2MockSupport.install { respond("<html>login</html>", HttpStatusCode.OK, headersOf("Content-Type", "application/json")) }
        val html = RemoteLinkProbe.probe("https://dl.test", SourceType.QUARK, "c")
        assertTrue(html.kind is RemoteLinkProbe.Kind.Html)
        assertFalse(html.playable)

        P2MockSupport.install { respond("""{"errno":-3}""", HttpStatusCode.OK) }
        val json = RemoteLinkProbe.probe("https://dl.test", SourceType.WEBDAV, "")
        assertTrue(json.kind is RemoteLinkProbe.Kind.Json)

        P2MockSupport.install { throw IllegalStateException("offline") }
        val failed = RemoteLinkProbe.probe("https://dl.test", SourceType.LOCAL, "")
        assertTrue(failed.kind is RemoteLinkProbe.Kind.Failed)
        assertEquals(-1, failed.httpCode)
    }

    // ---------- WmaHeader ----------

    @Test
    fun wmaHeaderParsesTagsAndDeclaredSize() {
        assertEquals("wmav1", WmaHeader.codecNameForTag(0x0160))
        assertEquals("wmav2", WmaHeader.codecNameForTag(0x0161))
        assertEquals("wmapro", WmaHeader.codecNameForTag(0x0162))
        assertEquals("wmalossless", WmaHeader.codecNameForTag(0x0163))
        assertEquals("wmavoice", WmaHeader.codecNameForTag(0x000A))
        assertNull(WmaHeader.codecNameForTag(0x9999))

        for (tag in listOf(0x0160, 0x0161, 0x0162, 0x0163)) {
            val data = P2RegressionFixtures.wmaHeaderBytes(tag, 512L)
            assertEquals(512L, WmaHeader.declaredHeaderSize(data))
            val info = WmaHeader.parse(data)
            assertNotNull(info)
            assertEquals(tag, info.formatTag)
            assertEquals(2, info.channels)
            assertEquals(44100, info.sampleRate)
            assertEquals(16000, info.avgBytesPerSec)
            assertEquals(2048, info.blockAlign)
        }
        assertNull(WmaHeader.parse(ByteArray(64)))
    }

    @Test
    fun wmaProbeRemoteTwoStageRangeAndDiagnostics() = runTestCompatible {
        val ranges = mutableListOf<String>()
        val diagnostics = mutableListOf<Pair<String, String>>()
        PlatformBridge.registerDiagnosticsSink { tag, msg -> diagnostics.add(tag to msg) }
        val declared = 70_000L
        P2MockSupport.install { request ->
            ranges.add(request.headers[HttpHeaders.Range].orEmpty())
            val size = if (ranges.size == 1) 65_536 else declared.toInt()
            val data = ByteArray(size)
            P2RegressionFixtures.wmaHeaderBytes(0x0161, declared).copyInto(data, 0, 0, minOf(size, 65_536))
            respond(data, HttpStatusCode.OK)
        }
        val info = WmaHeader.probeRemote("https://dl.test/wma", mapOf("User-Agent" to "pan.baidu.com"))
        assertNotNull(info)
        assertEquals(0x0161, info.formatTag)
        assertEquals(listOf("bytes=0-65535", "bytes=0-69999"), ranges)
        assertTrue(diagnostics.any { it.first == "WMA探测" && it.second.contains("OK codec=wmav2 align=2048 header=70000B") })
    }

    @Test
    fun wmaProbeRemoteSkipsSecondStageWhenDeclaredOver4Mb() = runTestCompatible {
        val ranges = mutableListOf<String>()
        P2MockSupport.install { request ->
            ranges.add(request.headers[HttpHeaders.Range].orEmpty())
            val data = ByteArray(65_536)
            P2RegressionFixtures.wmaHeaderBytes(0x0160, 5_000_000L).copyInto(data, 0, 0, data.size)
            respond(data, HttpStatusCode.OK)
        }
        val info = WmaHeader.probeRemote("https://dl.test/huge.wma", emptyMap())
        assertNotNull(info)
        assertEquals(0x0160, info.formatTag)
        assertEquals(listOf("bytes=0-65535"), ranges)
    }
}
