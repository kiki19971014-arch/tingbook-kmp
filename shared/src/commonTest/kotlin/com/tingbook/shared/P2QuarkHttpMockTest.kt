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

class P2QuarkHttpMockTest {

    @AfterTest
    fun tearDown() = P2MockSupport.reset()

    private suspend fun batchBody(request: io.ktor.client.request.HttpRequestData): String =
        request.body.toByteArray().decodeToString()

    @Test
    fun fullBatchSuccessRecordsRequestSnapshotAndJsonBody() = runTestCompatible {
        val f1 = "a0000000000000000000000000000001"
        val f2 = "a0000000000000000000000000000002"
        val seen = mutableListOf<Triple<String, String, String>>()
        var seenReferer = ""
        var seenOrigin = ""
        var seenAccept = ""
        var seenContentType = ""
        P2MockSupport.install { request ->
            seen.add(
                Triple(
                    request.headers[HttpHeaders.UserAgent].orEmpty(),
                    request.headers[HttpHeaders.Cookie].orEmpty(),
                    batchBody(request)
                )
            )
            seenReferer = request.headers[HttpHeaders.Referrer].orEmpty()
            seenOrigin = request.headers[HttpHeaders.Origin].orEmpty()
            seenAccept = request.headers[HttpHeaders.Accept].orEmpty()
            seenContentType = request.body.contentType?.toString().orEmpty()
            respond(
                """{"status":200,"data":[
                    {"fid":"$f1","download_url":"https://dl/1"},
                    {"fid":"$f2","download_url":"https://dl/2"}
                ]}""",
                HttpStatusCode.OK,
                headersOf("Set-Cookie", "__puus=rolled")
            )
        }
        val source = QuarkSource(P2RegressionFixtures.QUARK_COOKIE)
        val result = source.downloadUrls(listOf(f1, f2)).getOrThrow()
        assertEquals(1, seen.size)
        assertEquals(QuarkSource.CLIENT_UA, seen[0].first)
        assertEquals(P2RegressionFixtures.QUARK_COOKIE, seen[0].second)
        assertEquals("""{"fids":["$f1","$f2"]}""", seen[0].third)
        assertEquals("https://pan.quark.cn/", seenReferer)
        assertEquals("https://pan.quark.cn", seenOrigin)
        assertEquals("application/json, text/plain, */*", seenAccept)
        assertTrue(seenContentType.startsWith("application/json"), "actual Content-Type=$seenContentType")
        assertTrue(seenContentType.contains("charset=utf-8", ignoreCase = true))
        assertEquals(mapOf(f1 to "https://dl/1", f2 to "https://dl/2"), result.urls)
        assertEquals(mapOf(f1 to P2RegressionFixtures.QUARK_COOKIE, f2 to P2RegressionFixtures.QUARK_COOKIE), result.cookieByFid)
        assertEquals(mapOf(f1 to QuarkSource.CLIENT_UA, f2 to QuarkSource.CLIENT_UA), result.uaByFid)
        assertTrue(result.limitedFids.isEmpty())
        assertEquals("", result.reason)
    }

    @Test
    fun uaFallbackOrderOnBatchFailures() = runTestCompatible {
        val f1 = "a0000000000000000000000000000001"
        val uas = mutableListOf<String>()
        P2MockSupport.install { request ->
            uas.add(request.headers[HttpHeaders.UserAgent].orEmpty())
            if (uas.size < 3) {
                respond("""{"status":400,"code":-1,"message":"temp"}""")
            } else {
                respond("""{"status":200,"data":[{"fid":"$f1","download_url":"https://dl/1"}]}""")
            }
        }
        val result = QuarkSource("c").downloadUrls(listOf(f1)).getOrThrow()
        assertEquals(QuarkSource.DOWNLOAD_UAS, uas)
        assertEquals(QuarkSource.WEB_UA, result.uaByFid[f1])
        assertEquals("c", result.cookieByFid[f1])
    }

    @Test
    fun refreshThenWholeBatchSucceedsWithSnapshots() = runTestCompatible {
        val f1 = "a0000000000000000000000000000001"
        val f2 = "a0000000000000000000000000000002"
        var refreshed = false
        val snapshots = mutableListOf<String>()
        P2MockSupport.install { request ->
            when {
                request.url.encodedPath.contains("/config") -> {
                    refreshed = true
                    respond(
                        P2RegressionFixtures.QUARK_CONFIG_SET_COOKIE,
                        HttpStatusCode.OK,
                        headersOf("Set-Cookie", "__puus=fresh")
                    )
                }
                refreshed -> {
                    snapshots.add(request.headers[HttpHeaders.Cookie].orEmpty())
                    respond(
                        """{"status":200,"data":[
                            {"fid":"$f1","download_url":"https://dl/1"},
                            {"fid":"$f2","download_url":"https://dl/2"}
                        ]}"""
                    )
                }
                else -> respond(P2RegressionFixtures.QUARK_LIMIT_23018)
            }
        }
        val result = QuarkSource(P2RegressionFixtures.QUARK_COOKIE).downloadUrls(listOf(f1, f2)).getOrThrow()
        assertEquals(2, result.urls.size)
        assertEquals("", result.reason)
        assertTrue(result.limitedFids.isEmpty())
        assertTrue(snapshots.isNotEmpty())
        assertTrue(snapshots.all { it.contains("__puus=fresh") })
        assertEquals(mapOf(f1 to QuarkSource.CLIENT_UA, f2 to QuarkSource.CLIENT_UA), result.uaByFid)
        assertEquals(snapshots.last(), result.cookieByFid[f1])
        assertEquals(snapshots.last(), result.cookieByFid[f2])
    }

    @Test
    fun dropBadFidThenRestBatchSucceeds() = runTestCompatible {
        val bad = "a0000000000000000000000000000002"
        val good1 = "a0000000000000000000000000000001"
        val good2 = "a0000000000000000000000000000003"
        P2MockSupport.install { request ->
            val body = batchBody(request)
            when {
                request.url.encodedPath.contains("/member") || request.url.encodedPath.contains("/config") ->
                    respond("{}", HttpStatusCode.OK, headersOf("Set-Cookie", "__puus=still-bad"))
                body.contains(bad) && body.contains(good1) -> respond(P2RegressionFixtures.QUARK_LIMIT_23018)
                body.contains(good1) && body.contains(good2) ->
                    respond("""{"status":200,"data":[
                        {"fid":"$good1","download_url":"https://dl/1"},
                        {"fid":"$good2","download_url":"https://dl/3"}
                    ]}""")
                else -> respond(P2RegressionFixtures.QUARK_LIMIT_23018)
            }
        }
        val result = QuarkSource(P2RegressionFixtures.QUARK_COOKIE)
            .downloadUrls(listOf(bad, good1, good2)).getOrThrow()
        assertEquals(setOf(bad), result.limitedFids)
        assertEquals("夸克下载签名未生效(code=23018)", result.reason)
        assertEquals("https://dl/1", result.urls[good1])
        assertEquals("https://dl/3", result.urls[good2])
        assertFalse(result.cookieByFid[good1].isNullOrBlank())
        assertEquals(QuarkSource.CLIENT_UA, result.uaByFid[good2])
    }

    @Test
    fun perFidIsolationPreservesSnapshotsAndReasonPriority() = runTestCompatible {
        val bad = "a0000000000000000000000000000002"
        val good = "a0000000000000000000000000000001"
        P2MockSupport.install { request ->
            val body = batchBody(request)
            when {
                request.url.encodedPath.contains("/config") || request.url.encodedPath.contains("/member") ->
                    respond("{}", HttpStatusCode.OK, headersOf("Set-Cookie", "__puus=rot"))
                body.contains(bad) -> respond(P2RegressionFixtures.QUARK_LIMIT_23018)
                body.contains("[\"$good\"]") ->
                    respond("""{"status":200,"data":[{"fid":"$good","download_url":"https://dl/good"}]}""")
                else -> respond("""{"status":400,"code":9,"message":"generic"}""")
            }
        }
        val result = QuarkSource(P2RegressionFixtures.QUARK_COOKIE)
            .downloadUrls(listOf(bad, good)).getOrThrow()
        assertEquals("https://dl/good", result.urls[good])
        assertEquals(setOf(bad), result.limitedFids)
        // 23018 具体原因(3) 不被通用错误(1) 覆盖
        assertEquals("夸克下载签名未生效(code=23018)", result.reason)
        assertEquals(QuarkSource.CLIENT_UA, result.uaByFid[good])
        assertFalse(result.cookieByFid[good].isNullOrBlank())
    }

    @Test
    fun quarkDownloadUrlReturnsReadableErrorOn23018() = runTestCompatible {
        P2MockSupport.install { respond(P2RegressionFixtures.QUARK_LIMIT_23018) }
        val result = QuarkSource("c").downloadUrl("a0000000000000000000000000000002")
        assertTrue(result.isFailure)
        assertEquals("下载签名未生效(code=23018)，请重新登录夸克", result.exceptionOrNull()?.message)
    }
}
