package com.tingbook.shared

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.platform.InMemoryFileGateway
import com.tingbook.shared.platform.InMemoryKeyValueStore
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.platform.currentTimeMillis
import com.tingbook.shared.playback.RemoteProfile
import com.tingbook.shared.remote.QuarkSource
import com.tingbook.shared.remote.RemoteCredentialsProvider
import com.tingbook.shared.storage.BookCache
import com.tingbook.shared.storage.BookSkipStore
import com.tingbook.shared.storage.BookSpeedStore
import com.tingbook.shared.storage.DownloadLinkCache
import com.tingbook.shared.storage.PlaybackCredentials
import com.tingbook.shared.storage.ProgressStore
import com.tingbook.shared.storage.SettingsKeys
import com.tingbook.shared.storage.SettingsStore
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** QA 独立边界测试：补齐 P3 契约中的损坏结构、TTL 临界、独立 key、commit 标志与双写无递归。 */
class P3QaBoundaryTest {

    private lateinit var stores: Map<String, RecordingKeyValueStore>

    @BeforeTest
    fun setUp() {
        stores = P3TestSupport.resetBridge()
    }

    @AfterTest
    fun tearDown() = P2MockSupport.reset()

    private fun gatewayWith(text: String): InMemoryFileGateway =
        InMemoryFileGateway().apply { writeText(BookCache.FILE_NAME, text) }

    // ---------- BookCache：截断/非对象/缺字段/非法 source/schema 边界 ----------

    @Test
    fun bookCacheTruncatedAndMalformedStructuresFallBackSafely() {
        val truncated = gatewayWith("""{"schema":5,"books":[""")
        assertEquals(BookCache.Snapshot(), BookCache.load(truncated))
        assertTrue(BookCache.isStale(truncated))

        val nonObjectBook = gatewayWith(P3RegressionFixtures.BOOK_CACHE_NON_OBJECT)
        assertEquals(BookCache.Snapshot(), BookCache.load(nonObjectBook))
        assertFalse(BookCache.isStale(nonObjectBook), "schema=5 且 JSON 合法时不应 stale")

        val nonArrayTrack = gatewayWith(
            """{"schema":5,"books":[],"tracks":{"good":[{"id":"t1","source":"BOGUS","durationMs":9}],"bad":123}}"""
        )
        val snapshot = BookCache.load(nonArrayTrack)
        assertEquals(1, snapshot.tracksMap.size)
        assertEquals(SourceType.LOCAL, snapshot.tracksMap.getValue("good")[0].source)
        assertEquals(9L, snapshot.tracksMap.getValue("good")[0].durationMs)

        val schema4 = gatewayWith(P3RegressionFixtures.BOOK_CACHE_V4_LEGACY)
        assertTrue(BookCache.isStale(schema4))
        assertTrue(schema4.exists(BookCache.FILE_NAME), "isStale 绝不删旧缓存")
        val legacy = BookCache.load(schema4)
        assertEquals(SourceType.LOCAL, legacy.books[0].source)
        assertEquals("", legacy.books[0].group)
        assertEquals("", legacy.books[0].shortTitle)
        assertEquals(0L, legacy.tracksMap.getValue("local:/a")[0].durationMs)
        assertEquals("", legacy.tracksMap.getValue("local:/a")[0].ext)

        val schema6 = gatewayWith("""{"schema":6,"books":[],"tracks":{}}""")
        assertFalse(BookCache.isStale(schema6), "schema > 5 不视为 stale")
    }

    // ---------- ProgressStore：三 key 互不覆盖与 saveTrack(0) ----------

    @Test
    fun progressThreeKeysAreIndependentAndZeroPositionDeletesOnlyTrackKey() {
        val store = stores.getValue(ProgressStore.STORE_NAME)
        ProgressStore.save(store, ListenProgress("book1", "t1", 0, 45000L, updatedAt = 1L))
        ProgressStore.saveTrack(store, "t1", 45000L)
        ProgressStore.saveCompleted(store, "t1")
        store.writes.clear()

        ProgressStore.saveTrack(store, "t1", 0L)
        assertFalse(ProgressStore.loadTracks(store).containsKey("t1"), "saveTrack(0) 后不再读到旧位置")
        assertFalse(store.raw(ProgressStore.TRACK_KEY).orEmpty().contains("\"t1\""))
        assertEquals(setOf("t1"), ProgressStore.loadCompleted(store), "completed 旁路不受影响")
        assertEquals(45000L, ProgressStore.loadAll(store).getValue("book1").positionMs, "progress_json 不受影响")
        assertTrue(store.writes.all { !it.second })

        ProgressStore.clearCompleted(store, listOf("t1"))
        assertEquals(emptySet(), ProgressStore.loadCompleted(store))
        assertEquals(emptyMap(), ProgressStore.loadTracks(store))
        assertEquals(setOf("book1"), ProgressStore.loadAll(store).keys)
    }

    // ---------- DownloadLinkCache：TTL 严格边界与 baidu: 前缀隔离 ----------

    @Test
    fun linkCacheExactTtlBoundaryAndBaiduPrefixIsolation() {
        val store = stores.getValue(DownloadLinkCache.STORE_NAME)
        val now = currentTimeMillis()
        store.putString("fresh", P3RegressionFixtures.downloadLinkEntry(now + DownloadLinkCache.TTL_MS + 60_000L))
        store.putString("exact", P3RegressionFixtures.downloadLinkEntry(now))
        store.putString("just_expired", P3RegressionFixtures.downloadLinkEntry(now - 1L))
        store.putString("broken", "{broken")

        assertEquals("https://dl.quark.cn/signed", DownloadLinkCache.get(store, "fresh"))
        assertNull(DownloadLinkCache.get(store, "exact"), "expire == now 视为过期（> 严格判定）")
        assertFalse(store.contains("exact"), "命中过期立即删除")
        assertNull(DownloadLinkCache.get(store, "just_expired"))
        assertFalse(store.contains("just_expired"))
        assertNull(DownloadLinkCache.get(store, "broken"))
        assertTrue(store.contains("broken"), "坏 JSON 不抛异常也不误删其它数据")

        val quarkKey = DownloadLinkCache.keyFor(SourceType.QUARK, "123")
        val baiduKey = DownloadLinkCache.keyFor(SourceType.BAIDU, "123")
        assertEquals("123", quarkKey)
        assertEquals("baidu:123", baiduKey)
        DownloadLinkCache.putAll(store, mapOf(quarkKey to "https://dl/quark", baiduKey to "https://dl/baidu"))
        assertEquals("https://dl/quark", DownloadLinkCache.get(store, quarkKey))
        assertEquals("https://dl/baidu", DownloadLinkCache.get(store, baiduKey))
        assertEquals("quark-cloud-drive/2.5.20", DownloadLinkCache.getUa(store, "fresh"))
        assertEquals("__puus=x", DownloadLinkCache.getCookie(store, "fresh"))
        assertTrue(store.writes.all { !it.second })
    }

    // ---------- commit 标志与 observe 首帧 ----------

    @Test
    fun commitFlagsMatchAndroidAndObserveFirstFrameIsImmediate() = runTestCompatible {
        val settings = stores.getValue(SettingsKeys.STORE_NAME)
        val progress = stores.getValue(ProgressStore.STORE_NAME)
        val skip = stores.getValue(BookSkipStore.STORE_NAME)
        val speed = stores.getValue(BookSpeedStore.STORE_NAME)
        val links = stores.getValue(DownloadLinkCache.STORE_NAME)
        val creds = stores.getValue(PlaybackCredentials.STORE_NAME)

        SettingsStore(settings).saveWebDav(WebDavConfig("https://dav.test", "u", "p", "/dav"))
        ProgressStore.save(progress, ListenProgress("b", "t", 0, 1L))
        ProgressStore.saveTrack(progress, "t", 1L)
        ProgressStore.saveCompleted(progress, "t")
        DownloadLinkCache.putAll(links, mapOf("f" to "https://dl/f"))
        BookSkipStore.save(skip, "b", SkipSettings())
        BookSpeedStore.save(speed, "b", 1.2f)
        PlaybackCredentials.save(creds, PlaybackCredentials.Cred("q", "u", "p", "b"))

        assertTrue(settings.writes.isNotEmpty() && settings.writes.all { !it.second })
        assertTrue(progress.writes.isNotEmpty() && progress.writes.all { !it.second })
        assertTrue(links.writes.isNotEmpty() && links.writes.all { !it.second })
        assertTrue(skip.writes.isNotEmpty() && skip.writes.all { it.second })
        assertTrue(speed.writes.isNotEmpty() && speed.writes.all { it.second })
        assertTrue(creds.writes.isNotEmpty() && creds.writes.all { it.second })

        // 默认 observe() = flowOf(Unit)：订阅即发首帧，读取当前值
        val plainStore = object : KeyValueStore by InMemoryKeyValueStore("plain") {}
        plainStore.putString(SettingsKeys.THEME_MODE, "light")
        assertEquals("light", SettingsStore(plainStore).themeMode.first())
        // 记录型 observe()：首帧 + 每次写入各一帧
        val s = SettingsStore(settings)
        val values = mutableListOf<String>()
        coroutineScope {
            val job = launch {
                s.themeMode.take(3).toList(values)
            }
            kotlinx.coroutines.delay(20)
            s.saveThemeMode("dark")
            kotlinx.coroutines.delay(20)
            s.saveThemeMode("light")
            job.join()
        }
        assertEquals(listOf("system", "dark", "light"), values)
    }

    // ---------- Quark __puus 滚动双写端到端无递归 ----------

    @Test
    fun quarkPuDoubleWriteSyncsMirrorAndDataStoreWithoutRecursion() = runTestCompatible {
        val fid = "a0000000000000000000000000000001"
        val credStore = stores.getValue(PlaybackCredentials.STORE_NAME)
        val settingsStore = stores.getValue(SettingsKeys.STORE_NAME)
        val initialCookie = P2RegressionFixtures.QUARK_COOKIE
        PlaybackCredentials.saveQuarkCookie(credStore, initialCookie)
        settingsStore.putString(SettingsKeys.QUARK_COOKIE, initialCookie, commit = false)

        var providerUpdates = 0
        var dataStoreSyncCount = 0
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials =
                PlaybackCredentials.toRemoteCredentials(PlaybackCredentials.load(credStore))
            override fun updateQuarkCookie(cookie: String) {
                providerUpdates++
            }
        })

        val source = QuarkSource(initialCookie) { updated ->
            PlaybackCredentials.updateQuarkCookie(credStore, updated) {
                dataStoreSyncCount++
                settingsStore.putString(SettingsKeys.QUARK_COOKIE, it, commit = false)
            }
        }
        P2MockSupport.install { request ->
            assertEquals(initialCookie, request.headers[HttpHeaders.Cookie].orEmpty())
            respond(
                """{"status":200,"data":[{"fid":"$fid","download_url":"https://dl.quark.cn/signed"}]}""",
                HttpStatusCode.OK,
                headersOf("Set-Cookie", "__puus=rolled-end-to-end; Path=/; HttpOnly")
            )
        }
        val result = source.downloadUrls(listOf(fid)).getOrThrow()
        assertEquals("https://dl.quark.cn/signed", result.urls[fid])
        assertEquals(initialCookie, result.cookieByFid[fid], "播放凭据仍用取链前快照")
        assertEquals(QuarkSource.CLIENT_UA, result.uaByFid[fid])
        assertEquals(1, dataStoreSyncCount, "__puus 变化仅双写一次")
        assertEquals(0, providerUpdates, "不得触发 P2 Provider.updateQuarkCookie 造成回调递归")
        val expectedRolledCookie = initialCookie.replace("__puus=old-signature", "__puus=rolled-end-to-end")
        assertEquals(expectedRolledCookie, PlaybackCredentials.load(credStore).quarkCookie)
        assertEquals(expectedRolledCookie, settingsStore.getString(SettingsKeys.QUARK_COOKIE))
        assertEquals(expectedRolledCookie, RemoteProfile.headers(SourceType.QUARK)["Cookie"])
    }
}
