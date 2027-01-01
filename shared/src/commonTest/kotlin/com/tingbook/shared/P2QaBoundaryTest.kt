package com.tingbook.shared

import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.codec.UrlCodec
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.remote.BaiduSource
import com.tingbook.shared.remote.QuarkSource
import com.tingbook.shared.remote.RemoteLinkProbe
import com.tingbook.shared.remote.WebDavSource
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * QA 独立边界测试：补齐主理人验收清单中的边界/错误路径，
 * 重点验证 Java URLEncoder 字节等价、Cookie 快照、刷新次数、乱序/重复 key、XXE 拒绝。
 */
class P2QaBoundaryTest {

    @AfterTest
    fun tearDown() = P2MockSupport.reset()

    private suspend fun bodyOf(request: HttpRequestData): String =
        request.body.toByteArray().decodeToString()

    // ---------- UrlCodec：对照 java.net.URLEncoder.encode(s, "UTF-8") 实测值 ----------

    @Test
    fun urlEncodeUtf8IsByteIdenticalToJavaUrlEncoder() {
        val ascii = (0x20..0x7E).joinToString("") { it.toChar().toString() }
        assertEquals(
            "+%21%22%23%24%25%26%27%28%29*%2B%2C-.%2F0123456789%3A%3B%3C%3D%3E%3F%40" +
                "ABCDEFGHIJKLMNOPQRSTUVWXYZ%5B%5C%5D%5E_%60abcdefghijklmnopqrstuvwxyz%7B%7C%7D%7E",
            UrlCodec.urlEncodeUtf8(ascii)
        )
        assertEquals("%E4%B8%AD%E6%96%87%F0%9F%98%80", UrlCodec.urlEncodeUtf8("\u4E2D\u6587\uD83D\uDE00"))
        assertEquals("%3F", UrlCodec.urlEncodeUtf8("\uD800"))
        assertEquals("*%7E", UrlCodec.urlEncodeUtf8("*~"))
        assertEquals("%25", UrlCodec.urlEncodeUtf8("%"))
    }

    // ---------- JsonOpt：非法 JSON 与数字字面量 ----------

    @Test
    fun jsonOptToleratesInvalidJsonAndPreservesNumericStrings() {
        assertNull(JsonOpt.parseObject(""))
        assertNull(JsonOpt.parseObject("{broken"))
        assertNull(JsonOpt.parseArray("not-json"))
        assertNull(JsonOpt.parseObject("[]"))
        assertEquals(42, JsonOpt.optInt(null, "x", 42))
        assertEquals(42L, JsonOpt.optLong(JsonOpt.parseObject("""{"x":"abc"}"""), "x", 42L))
        val obj = JsonOpt.parseObject("""{"fs_id":1234567890123456789,"dir":null}""")
        assertEquals("1234567890123456789", JsonOpt.optString(obj, "fs_id"))
        assertTrue(JsonOpt.has(obj, "dir"))
        assertEquals("[1,2,3]", JsonOpt.compactJsonArray(listOf("1", "2", "3")))
    }

    // ---------- 夸克：refreshSignature Cookie 剔除/保留、次数、快照 ----------

    @Test
    fun quarkRefreshSignatureStripsPuusKeepsPusAndRunsOnceAcrossBatches() = runTestCompatible {
        val fids = (1..7).map { "a000000000000000000000000000000$it" }
        val configCookies = mutableListOf<String>()
        val downloadCookies = mutableListOf<String>()
        P2MockSupport.install { request ->
            when {
                request.url.encodedPath.contains("/config") ||
                    request.url.encodedPath.contains("/member") -> {
                    configCookies.add(request.headers[HttpHeaders.Cookie].orEmpty())
                    respond(
                        """{"status":200,"code":0}""",
                        HttpStatusCode.OK,
                        headersOf("Set-Cookie", "__puus=fresh-signature; Path=/")
                    )
                }
                request.url.encodedPath.endsWith("/file/download") -> {
                    downloadCookies.add(request.headers[HttpHeaders.Cookie].orEmpty())
                    respond(P2RegressionFixtures.QUARK_LIMIT_23018)
                }
                else -> respond("{}")
            }
        }
        val source = QuarkSource(P2RegressionFixtures.QUARK_COOKIE)
        val result = source.downloadUrls(fids).getOrThrow()
        // 一次 downloadUrls 最多触发一次 refreshSignature（首个候选 URL 成功即返回）
        assertEquals(1, configCookies.size)
        assertTrue(configCookies[0].contains("__pus=pus-value"))
        assertFalse(configCookies[0].contains("__puus="))
        assertEquals("夸克下载签名未生效(code=23018)", result.reason)
        assertTrue(result.urls.isEmpty())
        assertTrue(source.currentCookie.contains("__puus=fresh-signature"))
        assertTrue(downloadCookies.any { it.contains("__pus=pus-value") })
    }

    @Test
    fun quarkRefreshBranchPersistsPreRequestCookieSnapshot() = runTestCompatible {
        val good = "a0000000000000000000000000000001"
        val bad = "a0000000000000000000000000000002"
        val snapshotBefore = P2RegressionFixtures.QUARK_COOKIE
        var refreshed = false
        val downloadCookies = mutableListOf<String>()
        P2MockSupport.install { request ->
            val body = bodyOf(request)
            when {
                request.url.encodedPath.contains("/config") -> {
                    refreshed = true
                    respond("{}", HttpStatusCode.OK, headersOf("Set-Cookie", "__puus=rolled-by-refresh"))
                }
                body.contains(bad) && body.contains(good) -> respond(P2RegressionFixtures.QUARK_LIMIT_23018)
                body.contains("[\"$good\"]") -> {
                    downloadCookies.add(request.headers[HttpHeaders.Cookie].orEmpty())
                    respond(
                        """{"status":200,"data":[{"fid":"$good","download_url":"https://dl/good"}]}""",
                        HttpStatusCode.OK,
                        headersOf("Set-Cookie", "__puus=rolled-by-download")
                    )
                }
                else -> respond(P2RegressionFixtures.QUARK_LIMIT_23018)
            }
        }
        val source = QuarkSource(snapshotBefore)
        val result = source.downloadUrls(listOf(bad, good)).getOrThrow()
        assertTrue(refreshed)
        assertEquals("https://dl/good", result.urls[good])
        assertEquals(1, downloadCookies.size)
        assertEquals(downloadCookies[0], result.cookieByFid[good])
        assertEquals(QuarkSource.CLIENT_UA, result.uaByFid[good])
        assertTrue(source.currentCookie.contains("__puus=rolled-by-download"))
    }

    // ---------- 百度：重复/未知 fs_id 与严格顺序回退 ----------

    @Test
    fun baiduDuplicateAndUnknownFsIdsNeverCrossTracks() = runTestCompatible {
        val id1 = "111111111"
        val id2 = "222222222"
        P2MockSupport.install {
            respond(
                """{"errno":0,"info":[
                    {"fs_id":$id2,"dlink":"https://d/2"},
                    {"fs_id":$id2,"dlink":"https://d/duplicate"},
                    {"fs_id":999999999,"dlink":"https://d/unknown"},
                    {"fs_id":$id1,"dlink":"https://d/1"}
                ]}"""
            )
        }
        val result = BaiduSource("").downloadUrls(listOf(id1, id2)).getOrThrow()
        assertEquals(mapOf(id1 to "https://d/1", id2 to "https://d/2"), result.urls)
        assertTrue(result.limitedFids.isEmpty())
        assertEquals("", result.reason)
    }

    @Test
    fun baiduUnkeyedFallbackRequiresStrictOrderAndErrno110WritesReasonOnly() = runTestCompatible {
        val id1 = "111"
        val id2 = "222"
        P2MockSupport.install { respond("""{"errno":0,"info":[{"dlink":"https://d/1"},{"dlink":"https://d/2"}]}""") }
        val strict = BaiduSource("").downloadUrls(listOf(id1, id2)).getOrThrow()
        assertEquals(mapOf(id1 to "https://d/1", id2 to "https://d/2"), strict.urls)

        P2MockSupport.install { respond("""{"errno":0,"info":[{"fs_id":222,"dlink":"https://d/2"},{"dlink":"https://d/1"}]}""") }
        val mismatch = BaiduSource("").downloadUrls(listOf(id1, id2)).getOrThrow()
        assertEquals(mapOf(id2 to "https://d/2"), mismatch.urls)

        P2MockSupport.install { respond("""{"errno":110,"errmsg":"登录过期"}""") }
        val expired = BaiduSource("").downloadUrls(listOf(id1)).getOrThrow()
        assertEquals("登录已失效，请重新登录百度网盘", expired.reason)
        assertTrue(expired.limitedFids.isEmpty())
        assertTrue(expired.urls.isEmpty())
    }

    // ---------- WebDAV：大小写 DOCTYPE 与非 DAV 命名空间 ----------

    @Test
    fun webDavRejectsLowercaseDoctypeAndNonDavNamespace() {
        val source = WebDavSource(WebDavConfig("https://dav.test", "u", "p", "/dav"))
        val lowerDoctype = """
            <?xml version="1.0" encoding="utf-8"?>
            <!doctype multistatus [ <!ENTITY xxe SYSTEM "file:///etc/passwd"> ]>
            <D:multistatus xmlns:D="DAV:">
              <D:response><D:href>/dav/&xxe;.mp3</D:href></D:response>
            </D:multistatus>
        """.trimIndent()
        assertTrue(source.parsePropfind(lowerDoctype, "https://dav.test/dav/").isEmpty())

        val wrongNamespace = """
            <?xml version="1.0" encoding="utf-8"?>
            <x:multistatus xmlns:x="urn:not-dav">
              <x:response><x:href>/dav/fake.mp3</x:href></x:response>
            </x:multistatus>
        """.trimIndent()
        assertTrue(source.parsePropfind(wrongNamespace, "https://dav.test/dav/").isEmpty())
    }

    // ---------- RemoteLinkProbe：Range 与魔数优先 ----------

    @Test
    fun probeUses4096RangeAndUppercaseHeadHexForWma() = runTestCompatible {
        var seenRange = ""
        var seenUa = ""
        P2MockSupport.install { request ->
            seenRange = request.headers[HttpHeaders.Range].orEmpty()
            seenUa = request.headers[HttpHeaders.UserAgent].orEmpty()
            respond(
                P2RegressionFixtures.wmaHeaderBytes(0x0161),
                HttpStatusCode.OK,
                headersOf(HttpHeaders.ContentType, "text/plain")
            )
        }
        val result = RemoteLinkProbe.probe("https://dl.test/a.wma", SourceType.BAIDU, "BDUSS=x", "ignored")
        assertEquals("bytes=0-4095", seenRange)
        assertEquals("pan.baidu.com", seenUa)
        assertTrue(result.kind is RemoteLinkProbe.Kind.Wma)
        assertEquals(0x0161, result.wmaTag)
        assertEquals("WMA2", result.wmaVariant)
        assertTrue(result.headHex.startsWith("3026B275"))
        assertEquals(result.headHex, result.headHex.uppercase())
        assertTrue(result.isRecognizedAudio)
        assertFalse(result.playable)
    }
}
