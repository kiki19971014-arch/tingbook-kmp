package com.tingbook.shared

import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.platform.currentTimeMillis
import com.tingbook.shared.remote.RemoteCredentialsProvider
import com.tingbook.shared.storage.DownloadLinkCache
import com.tingbook.shared.storage.PlaybackCredentials
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class P3LinkCacheAndCredentialsTest {

    private lateinit var stores: Map<String, RecordingKeyValueStore>

    @BeforeTest
    fun setUp() {
        stores = P3TestSupport.resetBridge()
    }

    @Test
    fun linkCacheKeyForTtlAndSnapshots() {
        val store = stores.getValue(DownloadLinkCache.STORE_NAME)
        assertEquals("quark_download_links", DownloadLinkCache.STORE_NAME)
        assertEquals(30 * 60 * 1000L, DownloadLinkCache.TTL_MS)
        assertEquals("f123", DownloadLinkCache.keyFor(SourceType.QUARK, "f123"))
        assertEquals("baidu:987", DownloadLinkCache.keyFor(SourceType.BAIDU, "987"))
        assertEquals("/dav/a.mp3", DownloadLinkCache.keyFor(SourceType.WEBDAV, "/dav/a.mp3"))

        DownloadLinkCache.putAll(store, emptyMap())
        assertTrue(store.writes.isEmpty(), "空 map 不写")

        DownloadLinkCache.putAll(
            store,
            mapOf("f1" to "https://dl/1", "baidu:9" to "https://d/9"),
            uaByFid = mapOf("f1" to "quark-cloud-drive/2.5.20"),
            cookieByFid = mapOf("f1" to "BDUSS=x")
        )
        assertEquals("https://dl/1", DownloadLinkCache.get(store, "f1"))
        assertEquals("quark-cloud-drive/2.5.20", DownloadLinkCache.getUa(store, "f1"))
        assertEquals("BDUSS=x", DownloadLinkCache.getCookie(store, "f1"))
        assertEquals("https://d/9", DownloadLinkCache.get(store, "baidu:9"))
        assertNull(DownloadLinkCache.getUa(store, "baidu:9"))
        assertNull(DownloadLinkCache.getCookie(store, "baidu:9"))
        assertTrue(store.writes.all { !it.second }, "DownloadLinkCache 全部写入 commit=false")

        DownloadLinkCache.remove(store, listOf("f1"))
        assertNull(DownloadLinkCache.get(store, "f1"))
    }

    @Test
    fun linkCacheLegacyEntriesAndExpiryBoundary() {
        val store = stores.getValue(DownloadLinkCache.STORE_NAME)
        val future = currentTimeMillis() + DownloadLinkCache.TTL_MS - 1000L
        store.putString("legacy", P3RegressionFixtures.downloadLinkEntry(future, null, null))
        assertEquals("https://dl.quark.cn/signed", DownloadLinkCache.get(store, "legacy"))
        assertNull(DownloadLinkCache.getUa(store, "legacy"))
        assertNull(DownloadLinkCache.getCookie(store, "legacy"))

        store.putString("expired", P3RegressionFixtures.downloadLinkEntry(1L))
        assertNull(DownloadLinkCache.get(store, "expired"))
        assertFalse(store.contains("expired"), "命中过期即删除")
    }

    @Test
    fun linkCacheCleanupRemovesOnlyExpiredOver2000() {
        val store = stores.getValue(DownloadLinkCache.STORE_NAME)
        val past = currentTimeMillis() - 10_000L
        val future = currentTimeMillis() + DownloadLinkCache.TTL_MS
        // 2001 条：1000 过期 + 1001 未过期
        repeat(1000) { store.putString("old_$it", P3RegressionFixtures.downloadLinkEntry(past)) }
        repeat(1001) { store.putString("new_$it", P3RegressionFixtures.downloadLinkEntry(future)) }
        assertEquals(2001, store.allKeys().size)
        val writesBefore = store.writes.size
        DownloadLinkCache.putAll(store, mapOf("fresh" to "https://dl/fresh"))
        assertTrue(store.writes.size > writesBefore + 1)
        assertFalse(store.contains("old_0"))
        assertFalse(store.contains("old_999"))
        assertTrue(store.contains("new_0"))
        assertTrue(store.contains("new_1000"))
        assertEquals("https://dl/fresh", DownloadLinkCache.get(store, "fresh"))
        assertEquals(1002, store.allKeys().size)
    }

    @Test
    fun playbackCredentialsFourKeysCommitTrueAndDoubleWrite() {
        val store = stores.getValue(PlaybackCredentials.STORE_NAME)
        assertEquals("tingbook_playback_credentials", PlaybackCredentials.STORE_NAME)
        assertEquals("quark_cookie", PlaybackCredentials.K_COOKIE)
        assertEquals("webdav_user", PlaybackCredentials.K_USER)
        assertEquals("webdav_pass", PlaybackCredentials.K_PASS)
        assertEquals("baidu_cookie", PlaybackCredentials.K_BAIDU_COOKIE)
        assertEquals(PlaybackCredentials.Cred(), PlaybackCredentials.load(store))

        PlaybackCredentials.save(
            store, PlaybackCredentials.Cred("q1", "u", "p", "b1")
        )
        assertEquals(PlaybackCredentials.Cred("q1", "u", "p", "b1"), PlaybackCredentials.load(store))
        assertEquals(
            RemoteCredentials("q1", "b1", com.tingbook.shared.model.WebDavAuth("u", "p")),
            PlaybackCredentials.toRemoteCredentials(PlaybackCredentials.load(store))
        )
        PlaybackCredentials.saveQuarkCookie(store, "q2")
        PlaybackCredentials.saveBaiduCookie(store, "b2")
        assertEquals(PlaybackCredentials.Cred("q2", "u", "p", "b2"), PlaybackCredentials.load(store))
        assertTrue(store.writes.isNotEmpty() && store.writes.all { it.second }, "4 键镜像必须 commit=true")

        var synced = ""
        PlaybackCredentials.updateQuarkCookie(store, "q3") { synced = it }
        assertEquals("q3", synced)
        assertEquals("q3", PlaybackCredentials.load(store).quarkCookie)
        // 回调异常不影响镜像
        PlaybackCredentials.updateQuarkCookie(store, "q4") { throw IllegalStateException("datastore busy") }
        assertEquals("q4", PlaybackCredentials.load(store).quarkCookie)
    }

    @Test
    fun playbackCredentialsRestorePriorityAndNoProviderRecursion() {
        val store = stores.getValue(PlaybackCredentials.STORE_NAME)
        var fallbackCalls = 0
        val fallbackCred = PlaybackCredentials.Cred("from-datastore", "u", "p", "b")
        val restored = PlaybackCredentials.restore(store) {
            fallbackCalls++
            fallbackCred
        }
        assertEquals(fallbackCred, restored)
        assertEquals(fallbackCred, PlaybackCredentials.load(store))
        assertEquals(1, fallbackCalls)

        val mirrorFirst = PlaybackCredentials.restore(store) {
            fallbackCalls++
            fallbackCred
        }
        assertEquals(fallbackCred, mirrorFirst)
        assertEquals(1, fallbackCalls, "镜像优先时不得再调用 fallback")

        // 注册一个会计数的 P2 Provider，验证 updateQuarkCookie 不触发回调递归
        var providerUpdates = 0
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials =
                PlaybackCredentials.toRemoteCredentials(PlaybackCredentials.load(store))
            override fun updateQuarkCookie(cookie: String) {
                providerUpdates++
            }
        })
        var callbackCount = 0
        PlaybackCredentials.updateQuarkCookie(store, "q5") {
            callbackCount++
            PlatformBridge.credentialsProvider().current()
        }
        assertEquals(1, callbackCount)
        assertEquals(0, providerUpdates, "不得调用 P2 Provider.updateQuarkCookie 造成递归")
        assertEquals("q5", PlatformBridge.credentialsProvider().current().quarkCookie)
    }
}
