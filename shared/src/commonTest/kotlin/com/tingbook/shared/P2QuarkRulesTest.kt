package com.tingbook.shared

import com.tingbook.shared.remote.QuarkSource
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class P2QuarkRulesTest {

    @AfterTest
    fun tearDown() = P2MockSupport.reset()

    @Test
    fun quarkConstantsAndDirNullSemantics() = runTestCompatible {
        assertEquals(
            listOf(QuarkSource.CLIENT_UA, QuarkSource.DESKTOP_UA, QuarkSource.WEB_UA),
            QuarkSource.DOWNLOAD_UAS
        )
        assertEquals(5, QuarkSource.BATCH)
        assertEquals(23018, QuarkSource.CODE_SIZE_LIMIT)

        P2MockSupport.install { respond(P2RegressionFixtures.QUARK_LIST_OK) }
        val files = QuarkSource(P2RegressionFixtures.QUARK_COOKIE).list("0").getOrThrow()
        assertEquals(4, files.size)
        assertEquals("第2集.mp3", files[0].name)
        assertEquals("第10集.mp3", files[1].name)
        // {"dir": null} 时 o.has("dir") == true，optBoolean("dir") == false
        assertFalse(files[2].isDir)
        assertEquals("第一季", files[2].name)
    }

    @Test
    fun quarkValidateMessages() = runTestCompatible {
        P2MockSupport.install { respond(P2RegressionFixtures.QUARK_VALIDATE_OK) }
        assertEquals("夸克用户", QuarkSource("c").validate().getOrThrow())

        P2MockSupport.install { respond("", HttpStatusCode.NotFound) }
        assertEquals("接口地址失效，请更新 App", QuarkSource("c").validate().exceptionOrNull()?.message)

        P2MockSupport.install { respond("""{"status":403,"message":"无权限"}""") }
        assertEquals("登录已失效，请重新登录", QuarkSource("c").validate().exceptionOrNull()?.message)
    }

    @Test
    fun quarkBatchExactMatchAndStrictOrderFallback() = runTestCompatible {
        val fid1 = "a0000000000000000000000000000001"
        val fid2 = "a0000000000000000000000000000002"
        // 响应乱序但带 fid：精确匹配，不串集
        P2MockSupport.install { respond(P2RegressionFixtures.QUARK_BATCH_OK) }
        val exact = QuarkSource("c").downloadUrls(listOf(fid2, fid1)).getOrThrow()
        assertEquals("https://dl.quark.cn/1", exact.urls[fid1])
        assertEquals("https://dl.quark.cn/2", exact.urls[fid2])
        assertEquals(QuarkSource.CLIENT_UA, exact.uaByFid[fid1])
        assertEquals("c", exact.cookieByFid[fid1])

        // 完全无 fid 且数量/顺序严格一致：允许下标回退
        P2MockSupport.install { respond(P2RegressionFixtures.QUARK_BATCH_UNKEYED) }
        val unkeyed = QuarkSource("c").downloadUrls(listOf(fid1, fid2)).getOrThrow()
        assertEquals("https://dl.quark.cn/u1", unkeyed.urls[fid1])
        assertEquals("https://dl.quark.cn/u2", unkeyed.urls[fid2])

        // 带 fid 项顺序错位时，整个批次不允许下标回退
        P2MockSupport.install {
            respond(
                """{"status":200,"data":[{"fid":"$fid2","download_url":"https://dl.quark.cn/2"},{"download_url":"https://dl.quark.cn/u1"}]}"""
            )
        }
        val mismatch = QuarkSource("c").downloadUrls(listOf(fid1, fid2)).getOrThrow()
        assertEquals("https://dl.quark.cn/2", mismatch.urls[fid2])
        assertFalse(mismatch.urls.containsKey(fid1))
    }

    @Test
    fun quarkSetCookieRollsOnlyOnChangeAndSnapshotPreserved() = runTestCompatible {
        val fid = "a0000000000000000000000000000001"
        val updated = mutableListOf<String>()
        var downloadCount = 0
        P2MockSupport.install { request ->
            if (request.url.encodedPath.endsWith("/file/download")) {
                downloadCount++
                respond(
                    """{"status":200,"data":[{"fid":"$fid","download_url":"https://dl.quark.cn/1"}]}""",
                    HttpStatusCode.OK,
                    headersOf("Set-Cookie", "__puus=new-signature; Path=/; HttpOnly")
                )
            } else {
                respond("""{}""")
            }
        }
        val source = QuarkSource(P2RegressionFixtures.QUARK_COOKIE, updated::add)
        val result = source.downloadUrls(listOf(fid)).getOrThrow()
        assertFalse(source.currentCookie.contains("__puus=old-signature"))
        assertTrue(source.currentCookie.contains("__pus=pus-value"))
        assertTrue(source.currentCookie.contains("__puus=new-signature"))
        assertEquals(1, updated.size)
        // cookieByFid 必须是取链前快照，不能是滚动后的新值
        assertEquals(P2RegressionFixtures.QUARK_COOKIE, result.cookieByFid[fid])
        assertEquals(QuarkSource.CLIENT_UA, result.uaByFid[fid])

        // 再次返回相同 Set-Cookie 不应回调
        P2MockSupport.install { request ->
            if (request.url.encodedPath.endsWith("/file/download")) {
                respond(
                    """{"status":200,"data":[{"fid":"$fid","download_url":"https://dl.quark.cn/1"}]}""",
                    HttpStatusCode.OK,
                    headersOf("Set-Cookie", "__puus=new-signature; Path=/")
                )
            } else respond("{}")
        }
        source.downloadUrls(listOf(fid))
        assertEquals(1, updated.size)
    }

    @Test
    fun quark23018RefreshesSignatureAtMostOnceAndReasonPriority() = runTestCompatible {
        val bad = "a0000000000000000000000000000002"
        val good = "a0000000000000000000000000000001"
        val configCalls = mutableListOf<String>()
        P2MockSupport.install { request ->
            val body = request.body.toByteArray().decodeToString()
            when {
                request.url.encodedPath.contains("/config") || request.url.encodedPath.contains("/member") -> {
                    configCalls.add(request.headers[HttpHeaders.UserAgent].orEmpty())
                    respond(
                        P2RegressionFixtures.QUARK_CONFIG_SET_COOKIE,
                        HttpStatusCode.OK,
                        headersOf("Set-Cookie", "__puus=refreshed")
                    )
                }
                body.contains(bad) -> respond(P2RegressionFixtures.QUARK_LIMIT_23018)
                else -> respond("""{"status":200,"data":[{"fid":"$good","download_url":"https://dl.quark.cn/good"}]}""")
            }
        }
        val source = QuarkSource(P2RegressionFixtures.QUARK_COOKIE)
        val result = source.downloadUrls(listOf(bad, good)).getOrThrow()
        assertEquals(setOf(bad), result.limitedFids)
        assertEquals("夸克下载签名未生效(code=23018)", result.reason)
        assertEquals("https://dl.quark.cn/good", result.urls[good])
        assertEquals(QuarkSource.CLIENT_UA, result.uaByFid[good])
        assertFalse(result.cookieByFid[good].isNullOrBlank())
        // 一次 downloadUrls 最多一次续签（3 个候选 URL）
        assertTrue(configCalls.size in 1..3)
        assertTrue(configCalls.all { it == QuarkSource.CLIENT_UA })
        assertFalse(source.currentCookie.contains("old-signature"))
    }
}
