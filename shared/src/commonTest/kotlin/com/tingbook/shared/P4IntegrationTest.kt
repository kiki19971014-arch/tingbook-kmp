package com.tingbook.shared

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackCoordinator
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.SharedPlaybackServices
import com.tingbook.shared.remote.ResolveResult
import com.tingbook.shared.storage.BookSkipStore
import com.tingbook.shared.storage.BookSpeedStore
import com.tingbook.shared.storage.DownloadLinkCache
import com.tingbook.shared.storage.PlaybackCredentials
import com.tingbook.shared.storage.ProgressStore
import com.tingbook.shared.storage.SettingsKeys
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** T05：P2/P3 真实服务 + 协调器端到端集成 */
class P4IntegrationTest {

    private lateinit var stores: Map<String, RecordingKeyValueStore>

    @BeforeTest
    fun setUp() {
        stores = P3TestSupport.resetBridge()
        P2MockSupport.install { respond(P2RegressionFixtures.QUARK_VALIDATE_OK) }
    }

    private fun services(): SharedPlaybackServices = SharedPlaybackServices(
        progressStore = stores.getValue(ProgressStore.STORE_NAME),
        skipStore = stores.getValue(BookSkipStore.STORE_NAME),
        speedStore = stores.getValue(BookSpeedStore.STORE_NAME),
        linkStore = stores.getValue(DownloadLinkCache.STORE_NAME),
        credentialStore = stores.getValue(PlaybackCredentials.STORE_NAME)
    )

    @Test
    fun sharedServicesReadsP3ConfigAndCookieMirror() = runTestCompatible {
        val settings = stores.getValue(SettingsKeys.STORE_NAME)
        settings.putBoolean(SettingsKeys.INTRO_ENABLED, false)
        settings.putInt(SettingsKeys.INTRO_SECONDS, 12)
        val skip = stores.getValue(BookSkipStore.STORE_NAME)
        BookSkipStore.save(skip, "book1", com.tingbook.shared.model.SkipSettings(true, 7, true, 9))
        val speed = stores.getValue(BookSpeedStore.STORE_NAME)
        BookSpeedStore.save(speed, "book1", 1.8f)
        val cred = stores.getValue(PlaybackCredentials.STORE_NAME)
        PlaybackCredentials.save(cred, PlaybackCredentials.Cred(quarkCookie = "q=1", baiduCookie = "b=2"))

        val s = services()
        assertEquals(com.tingbook.shared.model.SkipSettings(false, 12, true, 30), s.globalSkip())
        assertEquals(com.tingbook.shared.model.SkipSettings(true, 7, true, 9), s.bookSkip("book1"))
        assertEquals(1.8f, s.speedFor("book1"))
        assertEquals("q=1", s.cookieFor(SourceType.QUARK))
        assertEquals("b=2", s.cookieFor(SourceType.BAIDU))

        s.onQuarkCookieUpdated("q=2")
        assertEquals("q=2", PlaybackCredentials.load(cred).quarkCookie)
        assertTrue(cred.writes.all { it.second }, "PlaybackCredentials 写入必须 commit=true")
    }

    @Test
    fun cookieForFallsBackToP2ProviderWhenMirrorEmpty() {
        PlatformBridge.registerCredentialsProvider(object : com.tingbook.shared.remote.RemoteCredentialsProvider {
            override fun current(): com.tingbook.shared.model.RemoteCredentials =
                com.tingbook.shared.model.RemoteCredentials(quarkCookie = "provider-q", baiduCookie = "provider-b")
            override fun updateQuarkCookie(cookie: String) = Unit
        })
        val s = services()
        assertEquals("provider-q", s.cookieFor(SourceType.QUARK))
        assertEquals("provider-b", s.cookieFor(SourceType.BAIDU))
    }

    @Test
    fun baiduCacheUsesPrefixedKeyAndFullEntryReusesWithoutNetwork() = runTestCompatible {
        val linkStore = stores.getValue(DownloadLinkCache.STORE_NAME)
        val expire = com.tingbook.shared.platform.currentTimeMillis() + DownloadLinkCache.TTL_MS
        DownloadLinkCache.putAll(
            linkStore,
            mapOf(DownloadLinkCache.keyFor(SourceType.BAIDU, "fs1") to "https://dl.baidu/1"),
            mapOf(DownloadLinkCache.keyFor(SourceType.BAIDU, "fs1") to "pan.baidu.com"),
            mapOf(DownloadLinkCache.keyFor(SourceType.BAIDU, "fs1") to "BDUSS=x")
        )
        assertTrue(linkStore.contains("baidu:fs1"))
        val r = services().resolve(listOf("fs1"), SourceType.BAIDU, "BDUSS=x").getOrThrow()
        assertEquals("https://dl.baidu/1", r.urls["fs1"])
        assertEquals("pan.baidu.com", r.uaByFid["fs1"])
        assertEquals("BDUSS=x", r.cookieByFid["fs1"])
    }

    @Test
    fun quarkUnreliableCacheEntryIsRemovedBeforeRefetch() = runTestCompatible {
        val linkStore = stores.getValue(DownloadLinkCache.STORE_NAME)
        val expire = com.tingbook.shared.platform.currentTimeMillis() + DownloadLinkCache.TTL_MS
        // 旧缓存缺 ua/cookie → unreliable，必须删除
        linkStore.putString("f1", """{"url":"https://dl.quark/old","expire":$expire}""")
        val r = services().resolve(listOf("f1"), SourceType.QUARK, "cookie=valid").getOrThrow()
        assertFalse(linkStore.contains("f1"))
        assertNull(r.urls["f1"])
        assertTrue(r.reason.isNotBlank())
    }

    @Test
    fun coordinatorEndToEndPersistsProgressAndCompletionThroughP3() = runTestCompatible {
        val sink = FakeEngineSink()
        val coord = PlaybackCoordinator(sink, services(), CoroutineScope(Dispatchers.Unconfined))
        PlaybackCredentials.saveQuarkCookie(
            stores.getValue(PlaybackCredentials.STORE_NAME), "pus=1; __puus=2"
        )
        val linkStore = stores.getValue(DownloadLinkCache.STORE_NAME)
        val expire = com.tingbook.shared.platform.currentTimeMillis() + DownloadLinkCache.TTL_MS
        // 为窗口内 f0/f1 预置完整缓存，避免真实网络
        DownloadLinkCache.putAll(
            linkStore,
            mapOf("f0" to "https://dl.quark/0", "f1" to "https://dl.quark/1"),
            mapOf("f0" to "quark-cloud-drive/2.5.20", "f1" to "quark-cloud-drive/2.5.20"),
            mapOf("f0" to "c=1", "f1" to "c=1")
        )
        coord.onEvent(PlaybackEvent.PlayBook(P4RegressionFixtures.netDiskTracks(SourceType.QUARK, 14), 0))
        for (i in 0 until 200) {
            if (sink.events.any { it.startsWith("load:") }) break
            kotlinx.coroutines.delay(10)
        }
        assertTrue(sink.events.any { it.startsWith("load:0:0:") }, "sink events=${sink.events}")

        coord.onEvent(PlaybackEvent.EnginePlayingChanged(true))
        coord.onEvent(PlaybackEvent.PositionTick(120_000L, 600_000L, 100_000L))
        val progressStore = stores.getValue(ProgressStore.STORE_NAME)
        assertEquals(120_000L, ProgressStore.loadTracks(progressStore)["f0"])
        assertEquals("f0", ProgressStore.loadAll(progressStore)["book1"]?.trackId)

        coord.onEvent(PlaybackEvent.AutoAdvanced(0, 120_000L))
        assertTrue(ProgressStore.loadCompleted(progressStore).contains("f0"))
    }

    @Test
    fun sharedServicesPropagatesQuarkCookieUpdateThroughProviderChain() {
        var providerSeen = ""
        PlatformBridge.registerCredentialsProvider(object : com.tingbook.shared.remote.RemoteCredentialsProvider {
            override fun current(): com.tingbook.shared.model.RemoteCredentials =
                com.tingbook.shared.model.RemoteCredentials()
            override fun updateQuarkCookie(cookie: String) {
                providerSeen = cookie
            }
        })
        val s = services()
        s.onQuarkCookieUpdated("__puus=fresh")
        assertEquals("", providerSeen, "不得调用 P2 Provider.updateQuarkCookie 以避免递归")
        assertEquals("__puus=fresh", PlaybackCredentials.load(stores.getValue(PlaybackCredentials.STORE_NAME)).quarkCookie)
    }
}
