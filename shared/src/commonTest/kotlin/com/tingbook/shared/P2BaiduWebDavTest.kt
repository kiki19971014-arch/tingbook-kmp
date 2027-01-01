package com.tingbook.shared

import com.tingbook.shared.codec.BasicAuth
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.remote.BaiduSource
import com.tingbook.shared.remote.WebDavSource
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class P2BaiduWebDavTest {

    @AfterTest
    fun tearDown() = P2MockSupport.reset()

    // ---------- BaiduSource ----------

    @Test
    fun baiduValidateUsesFiveHeadersAndWebUa() = runTestCompatible {
        var seenUrl = ""
        var seenUa = ""
        var seenXrw = ""
        var seenReferer = ""
        var seenOrigin = ""
        var seenCookie = ""
        P2MockSupport.install { request ->
            seenUrl = request.url.toString()
            seenUa = request.headers[HttpHeaders.UserAgent].orEmpty()
            seenXrw = request.headers["X-Requested-With"].orEmpty()
            seenReferer = request.headers[HttpHeaders.Referrer].orEmpty()
            seenOrigin = request.headers[HttpHeaders.Origin].orEmpty()
            seenCookie = request.headers[HttpHeaders.Cookie].orEmpty()
            respond(P2RegressionFixtures.BAIDU_VALIDATE_OK)
        }
        val result = BaiduSource("BDUSS=abc").validate()
        assertTrue(result.isSuccess)
        assertEquals("百度用户", result.getOrThrow())
        assertEquals(
            "https://pan.baidu.com/api/list?dir=%2F&start=0&limit=1&web=web&order=name&desc=0",
            seenUrl
        )
        assertEquals(BaiduSource.WEB_UA, seenUa)
        assertEquals("XMLHttpRequest", seenXrw)
        assertEquals("https://pan.baidu.com/disk/main?channel=chunlei", seenReferer)
        assertEquals("https://pan.baidu.com", seenOrigin)
        assertEquals("BDUSS=abc", seenCookie)
    }

    @Test
    fun baiduValidateLoginExpiredMessage() = runTestCompatible {
        P2MockSupport.install { respond(P2RegressionFixtures.BAIDU_LOGIN_EXPIRED) }
        val result = BaiduSource("").validate()
        assertTrue(result.isFailure)
        assertEquals("登录已失效，请重新登录百度网盘", result.exceptionOrNull()?.message)
    }

    @Test
    fun baiduListParsesFilesAndSkipsFsIdToPath() = runTestCompatible {
        P2MockSupport.install { respond(P2RegressionFixtures.BAIDU_LIST_OK) }
        val files = BaiduSource("").list("/听书/三体").getOrThrow()
        assertEquals(3, files.size)
        assertEquals("123456789", files[0].fsId)
        assertEquals("第2集.mp3", files[0].name)
        assertEquals(2048L, files[0].size)
        assertEquals("555", files[2].fsId)
        assertTrue(files[2].isDir)
    }

    @Test
    fun baiduDownloadUrlsEncodesFsidsExactlyAndMatchesKeys() = runTestCompatible {
        var seenUrl = ""
        P2MockSupport.install { request ->
            seenUrl = request.url.toString()
            respond(P2RegressionFixtures.BAIDU_METAS_INFO)
        }
        val result = BaiduSource("").downloadUrls(listOf("123456789", "987654321")).getOrThrow()
        assertEquals(
            "https://pan.baidu.com/api/filemetas?fsids=%5B123456789%2C987654321%5D&dlink=1&web=5&origin=dlna",
            seenUrl
        )
        assertEquals("https://d.pcs.baidu.com/2", result.urls["123456789"])
        assertEquals("https://d.pcs.baidu.com/10", result.urls["987654321"])
        assertTrue(result.limitedFids.isEmpty())
        assertEquals("", result.reason)
        assertEquals(SourceType.BAIDU, BaiduSource("").sourceType)
    }

    @Test
    fun baiduErrnoMinus3WritesReasonOnlyAndListFallback() = runTestCompatible {
        P2MockSupport.install { respond(P2RegressionFixtures.BAIDU_LOGIN_EXPIRED) }
        val expired = BaiduSource("").downloadUrls(listOf("1")).getOrThrow()
        assertTrue(expired.urls.isEmpty())
        assertTrue(expired.limitedFids.isEmpty())
        assertEquals("登录已失效，请重新登录百度网盘", expired.reason)

        P2MockSupport.install { respond(P2RegressionFixtures.BAIDU_METAS_LIST_FALLBACK) }
        val fallback = BaiduSource("").downloadUrls(listOf("123456789")).getOrThrow()
        assertEquals("https://d.pcs.baidu.com/2", fallback.urls["123456789"])
    }

    @Test
    fun baiduDownloadUrlNeverGuessesByPosition() = runTestCompatible {
        P2MockSupport.install {
            respond("""{"errno":0,"info":[{"fs_id":999,"dlink":"https://d.pcs.baidu.com/wrong"}]}""")
        }
        val single = BaiduSource("").downloadUrl("123456789")
        assertTrue(single.isFailure)
        assertEquals("未返回直链", single.exceptionOrNull()?.message)
    }

    // ---------- WebDavSource ----------

    @Test
    fun webDavTestMessagesAndBasicAuth() = runTestCompatible {
        val config = WebDavConfig("https://dav.test/dav/", "alice", "secret", "/dav")
        val source = WebDavSource(config)
        assertEquals("https://dav.test/dav/a%20b/c%2Bd.mp3", source.fileUrl("a b/c+d.mp3"))

        var seenAuth = ""
        P2MockSupport.install { request ->
            seenAuth = request.headers[HttpHeaders.Authorization].orEmpty()
            respond("", HttpStatusCode(207, "Multi-Status"))
        }
        assertEquals("WebDAV", source.validate().getOrThrow())
        assertEquals(BasicAuth.encode("alice", "secret"), seenAuth)

        P2MockSupport.install { respond("", HttpStatusCode.Unauthorized) }
        assertEquals("账号或密码错误", source.test().exceptionOrNull()?.message)
        P2MockSupport.install { respond("", HttpStatusCode.NotFound) }
        assertEquals("目录不存在，请检查 WebDAV 路径", source.test().exceptionOrNull()?.message)
        P2MockSupport.install { respond("", HttpStatusCode.InternalServerError) }
        assertEquals("连接失败：HTTP 500", source.test().exceptionOrNull()?.message)
    }

    @Test
    fun webDavParsePropfindPrefixesPlusAndInvalidPercent() {
        val source = WebDavSource(WebDavConfig("https://dav.test", "u", "p", "/dav"))
        val entries = source.parsePropfind(P2RegressionFixtures.WEBDAV_PROPFIND_D_PREFIX, "https://dav.test/dav/%E4%B8%89%E4%BD%93/")
        assertEquals(5, entries.size)
        assertTrue(entries[0].isDir)
        assertEquals("A+前缀.mp3", entries[1].name)
        assertEquals(1024L, entries[1].size)
        assertEquals("https://dav.test/dav/%E4%B8%89%E4%BD%93/A+%E5%89%8D%E7%BC%80.mp3", entries[1].href)
        assertEquals("dav/三体/A+前缀.mp3", entries[1].path)

        val ns0 = source.parsePropfind(P2RegressionFixtures.WEBDAV_PROPFIND_NS0_PREFIX, "https://dav.test/dav/")
        assertEquals(1, ns0.size)
        assertEquals("S+1.mp3", ns0[0].name)

        val noPrefix = source.parsePropfind(P2RegressionFixtures.WEBDAV_PROPFIND_NO_PREFIX, "https://dav.test/dav/")
        assertEquals(1, noPrefix.size)
        assertEquals("无前缀.mp3", noPrefix[0].name)

        val invalid = source.parsePropfind(P2RegressionFixtures.WEBDAV_PROPFIND_INVALID_PERCENT, "https://dav.test/dav/")
        assertEquals(1, invalid.size) // 仅跳过非法 %ZZ 那一条
        assertEquals("good.mp3", invalid[0].name)

        assertTrue(source.parsePropfind(P2RegressionFixtures.WEBDAV_DOCTYPE_ATTACK, "https://dav.test/dav/").isEmpty())
    }

    @Test
    fun webDavScanSortsNaturallyAndExcludesMp4() = runTestCompatible {
        val xml = """
            <?xml version="1.0" encoding="utf-8"?>
            <d:multistatus xmlns:d="DAV:">
              <d:response><d:href>/dav/%E4%B9%A6%E5%8D%95/</d:href>
                <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>
              <d:response><d:href>/dav/%E4%B9%A6%E5%8D%95/%E7%AC%AC10%E9%9B%86.mp3</d:href></d:response>
              <d:response><d:href>/dav/%E4%B9%A6%E5%8D%95/%E7%AC%AC2%E9%9B%86.mp3</d:href></d:response>
              <d:response><d:href>/dav/%E4%B9%A6%E5%8D%95/video.mp4</d:href></d:response>
              <d:response><d:href>/dav/%E4%B9%A6%E5%8D%95/video.m4v</d:href></d:response>
            </d:multistatus>
        """.trimIndent()
        P2MockSupport.install { respond(xml, HttpStatusCode(207, "Multi-Status")) }
        val source = WebDavSource(WebDavConfig("https://dav.test", "u", "p", "/dav/书单"))
        val scan = source.scan()
        assertEquals(1, scan.books.size)
        assertEquals("webdav:__root__", scan.books[0].id)
        val tracks = scan.tracksByBookId["webdav:__root__"].orEmpty()
        assertEquals(2, tracks.size)
        assertEquals("第2集", tracks[0].title)
        assertEquals("第10集", tracks[1].title)
        assertFalse(tracks.any { it.ext == "mp4" || it.ext == "m4v" })

        val urls = source.downloadUrls(listOf("a b.mp3")).getOrThrow()
        assertEquals("https://dav.test/a%20b.mp3", urls.urls["a b.mp3"])
    }
}
