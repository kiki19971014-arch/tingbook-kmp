package com.tingbook.shared

import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.WebDavAuth
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.playback.RemoteProfile
import com.tingbook.shared.playback.VlcOptions
import com.tingbook.shared.remote.BaiduSource
import com.tingbook.shared.remote.QuarkSource
import com.tingbook.shared.remote.RemoteCredentialsProvider
import com.tingbook.shared.remote.RemoteSource
import com.tingbook.shared.remote.ResolveResult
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

class P2IntegrationTest {

    @AfterTest
    fun tearDown() {
        P2MockSupport.reset()
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials = RemoteCredentials()
            override fun updateQuarkCookie(cookie: String) = Unit
        })
    }

    @Test
    fun allSourcesImplementUnifiedRemoteSourceContract() = runTestCompatible {
        P2MockSupport.install { respond("{}") }
        val sources: List<RemoteSource> = listOf(
            QuarkSource("c"),
            BaiduSource("b"),
            WebDavSource(WebDavConfig("https://dav.test", "u", "p", "/dav"))
        )
        assertEquals(SourceType.QUARK, sources[0].sourceType)
        assertEquals(SourceType.BAIDU, sources[1].sourceType)
        assertEquals(SourceType.WEBDAV, sources[2].sourceType)
        sources.forEach { source ->
            val empty = source.downloadUrls(emptyList()).getOrThrow()
            assertEquals(ResolveResult(), empty)
        }
    }

    @Test
    fun resolveResultSnapshotsFeedVlcOptions() = runTestCompatible {
        val fid = "a0000000000000000000000000000001"
        var seenCookie = ""
        var seenUa = ""
        var seenReferer = ""
        P2MockSupport.install { request ->
            seenCookie = request.headers[HttpHeaders.Cookie].orEmpty()
            seenUa = request.headers[HttpHeaders.UserAgent].orEmpty()
            seenReferer = request.headers[HttpHeaders.Referrer].orEmpty()
            respond(
                """{"status":200,"data":[{"fid":"$fid","download_url":"https://dl.quark.cn/signed"}]}""",
                HttpStatusCode.OK,
                headersOf("Set-Cookie", "__puus=rolled-after-link")
            )
        }
        val source = QuarkSource(P2RegressionFixtures.QUARK_COOKIE)
        val resolve = source.downloadUrls(listOf(fid)).getOrThrow()
        assertEquals("https://dl.quark.cn/signed", resolve.urls[fid])
        assertEquals(seenUa, resolve.uaByFid[fid])
        assertEquals(P2RegressionFixtures.QUARK_COOKIE, resolve.cookieByFid[fid])
        assertEquals("https://pan.quark.cn/", seenReferer)
        assertTrue(source.currentCookie.contains("__puus=rolled-after-link"))

        // 播放端只用取链瞬间快照，不读 Provider 当前值
        val headers = RemoteProfile.headers(SourceType.QUARK, resolve.cookieByFid[fid])
        assertEquals(resolve.cookieByFid[fid], headers["Cookie"])
        val options = VlcOptions.mediaOptionsForNetwork(
            resolve.uaByFid[fid].orEmpty(),
            RemoteProfile.headers(SourceType.QUARK)[HttpHeaders.Referrer].orEmpty(),
            resolve.cookieByFid[fid].orEmpty()
        )
        assertEquals(
            listOf(
                ":http-user-agent=${QuarkSource.CLIENT_UA}",
                ":http-referrer=https://pan.quark.cn/",
                ":http-cookies=${P2RegressionFixtures.QUARK_COOKIE}",
                ":http-forward-cookies",
                ":network-caching=1500"
            ),
            options
        )
    }

    @Test
    fun dynamicProviderRefreshBaiduHeadersWithoutRecreatingSource() {
        var cookie = "BDUSS=old"
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials = RemoteCredentials(
                quarkCookie = "q", baiduCookie = cookie, webDavAuth = WebDavAuth("u", "p")
            )
            override fun updateQuarkCookie(cookie: String) = Unit
        })
        val headers1 = RemoteProfile.headers(SourceType.BAIDU)
        assertEquals("BDUSS=old", headers1["Cookie"])
        cookie = "BDUSS=new"
        val headers2 = RemoteProfile.headers(SourceType.BAIDU)
        assertEquals("BDUSS=new", headers2["Cookie"])
        assertEquals("Basic dTpw", RemoteProfile.headers(SourceType.WEBDAV)["Authorization"])
        assertFalse(RemoteProfile.headers(SourceType.LOCAL).isNotEmpty())
    }
}
