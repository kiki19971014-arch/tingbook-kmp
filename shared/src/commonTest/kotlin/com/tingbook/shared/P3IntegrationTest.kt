package com.tingbook.shared

import com.tingbook.shared.model.Book
import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.platform.InMemoryFileGateway
import com.tingbook.shared.platform.InMemoryKeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.playback.RemoteProfile
import com.tingbook.shared.remote.RemoteCredentialsProvider
import com.tingbook.shared.storage.BookCache
import com.tingbook.shared.storage.BookSkipStore
import com.tingbook.shared.storage.BookSpeedStore
import com.tingbook.shared.storage.DownloadLinkCache
import com.tingbook.shared.storage.PlaybackCredentials
import com.tingbook.shared.storage.ProgressStore
import com.tingbook.shared.storage.SettingsKeys
import com.tingbook.shared.storage.SettingsStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class P3IntegrationTest {

    private lateinit var stores: Map<String, RecordingKeyValueStore>

    @BeforeTest
    fun setUp() {
        stores = P3TestSupport.resetBridge()
    }

    @Test
    fun allStoresUseRegisteredPlatformBridgeNamespaces() = runTestCompatible {
        val settings = SettingsStore()
        settings.saveWebDav(WebDavConfig("https://dav.test", "u", "p", "/dav"))
        assertEquals("https://dav.test", stores.getValue(SettingsKeys.STORE_NAME).getString(SettingsKeys.SERVER_URL))

        val progressStore = stores.getValue(ProgressStore.STORE_NAME)
        val before = com.tingbook.shared.platform.currentTimeMillis()
        ProgressStore.save(progressStore, ListenProgress("b1", "t1", 1, 1000L))
        val after = com.tingbook.shared.platform.currentTimeMillis()
        val saved = ProgressStore.loadAll().getValue("b1")
        assertEquals("t1", saved.trackId)
        assertTrue(saved.updatedAt in before..after)

        val skipStore = stores.getValue(BookSkipStore.STORE_NAME)
        BookSkipStore.save(skipStore, "b1", SkipSettings(false, 10, false, 5))
        assertEquals(SkipSettings(false, 10, false, 5), BookSkipStore.load(skipStore, "b1"))

        val speedStore = stores.getValue(BookSpeedStore.STORE_NAME)
        BookSpeedStore.save(speedStore, "b1", 1.75f)
        assertEquals(1.75f, BookSpeedStore.effective(speedStore, "b1"))

        val linkStore = stores.getValue(DownloadLinkCache.STORE_NAME)
        DownloadLinkCache.putAll(linkStore, mapOf("f1" to "https://dl/1"), mapOf("f1" to "UA"))
        assertEquals("https://dl/1", DownloadLinkCache.get(linkStore, "f1"))

        val credentialStore = stores.getValue(PlaybackCredentials.STORE_NAME)
        PlaybackCredentials.save(credentialStore, PlaybackCredentials.Cred("q", "u", "p", "b"))
        assertEquals("q", PlaybackCredentials.load(credentialStore).quarkCookie)
    }

    @Test
    fun coldStartChainWithPuDoubleWriteAndDynamicRemoteCredentials() = runTestCompatible {
        val fileGateway = PlatformBridge.fileGateway()
        fileGateway.writeText(BookCache.FILE_NAME, P3RegressionFixtures.BOOK_CACHE_V4_LEGACY)
        // schema=4 旧缓存仍可显示，但触发重扫
        val legacy = BookCache.load()
        assertEquals("旧书", legacy.books[0].title)
        assertTrue(BookCache.isStale())

        val book = Book("q:b1", "三体", SourceType.QUARK, "b1", 1, 100L)
        val track = Track("q:b1/t1", "第1集", "q:b1", "三体", SourceType.QUARK, "t1", 0, 512L)
        BookCache.save(fileGateway, listOf(book), mapOf("q:b1" to listOf(track)))
        assertFalse(BookCache.isStale())
        assertEquals(1, BookCache.load().tracksMap.getValue("q:b1").size)

        val progressStore = stores.getValue(ProgressStore.STORE_NAME)
        progressStore.putString(ProgressStore.KEY, P3RegressionFixtures.PROGRESS_JSON)
        progressStore.putString(ProgressStore.TRACK_KEY, P3RegressionFixtures.TRACK_POSITIONS_JSON)
        assertEquals(45000L, ProgressStore.loadTracks(progressStore).getValue("t1"))
        assertEquals("t1", ProgressStore.loadAll(progressStore).getValue("book1").trackId)

        val linkStore = stores.getValue(DownloadLinkCache.STORE_NAME)
        linkStore.putString("t1", P3RegressionFixtures.downloadLinkEntry(
            com.tingbook.shared.platform.currentTimeMillis() + DownloadLinkCache.TTL_MS,
            cookie = null
        ))
        assertEquals("https://dl.quark.cn/signed", DownloadLinkCache.get(linkStore, "t1"))
        assertNull(DownloadLinkCache.getCookie(linkStore, "t1"), "旧条目无 cookie → null 触发回退")

        // 注册与 AndroidBridge.bindHost 等价的动态 Provider
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials =
                PlaybackCredentials.toRemoteCredentials(PlaybackCredentials.load())
            override fun updateQuarkCookie(cookie: String) = Unit
        })
        val credStore = stores.getValue(PlaybackCredentials.STORE_NAME)
        val settings = SettingsStore()
        var dataStoreSyncCount = 0
        PlaybackCredentials.updateQuarkCookie(credStore, "__puus=new") {
            dataStoreSyncCount++
            // 同步模拟宿主把新 Cookie 补写进 DataStore-backed store
            stores.getValue(SettingsKeys.STORE_NAME).putString(SettingsKeys.QUARK_COOKIE, it)
        }
        assertEquals(1, dataStoreSyncCount)
        assertEquals("__puus=new", stores.getValue(SettingsKeys.STORE_NAME).getString(SettingsKeys.QUARK_COOKIE))
        assertEquals("__puus=new", settings.quarkCookie.first())
        assertEquals("__puus=new", RemoteProfile.headers(SourceType.QUARK)["Cookie"])
    }

    @Test
    fun platformBridgeRegistrationAndFallbackSemantics() {
        val anonymous = PlatformBridge.keyValueStore("unregistered_ns")
        assertSame(anonymous, PlatformBridge.keyValueStore("unregistered_ns"))
        assertEquals("unregistered_ns", anonymous.name)
        anonymous.putString("k", "v")
        assertEquals("v", PlatformBridge.keyValueStore("unregistered_ns").getString("k"))

        val custom = InMemoryKeyValueStore("unregistered_ns")
        PlatformBridge.registerKeyValueStore("unregistered_ns", custom)
        assertSame(custom, PlatformBridge.keyValueStore("unregistered_ns"))
        assertEquals("", custom.getString("k"))

        assertSame(PlatformBridge.fileGateway(), PlatformBridge.fileGateway())
        val replacement = InMemoryFileGateway()
        PlatformBridge.registerFileGateway(replacement)
        assertSame(replacement, PlatformBridge.fileGateway())
    }

    @Test
    fun settingsReactiveFlowUsesRegisteredStoreObserve() = runTestCompatible {
        val store = stores.getValue(SettingsKeys.STORE_NAME)
        val s = SettingsStore(store)
        val values = mutableListOf<String>()
        kotlinx.coroutines.coroutineScope {
            val job = launch {
                s.colorPalette.collect { values.add(it) }
            }
            kotlinx.coroutines.delay(50)
            s.saveColorPalette("forest")
            kotlinx.coroutines.delay(50)
            s.saveColorPalette("ocean")
            kotlinx.coroutines.delay(50)
            job.cancel()
        }
        assertEquals(listOf("classic", "forest", "ocean"), values)
    }
}
