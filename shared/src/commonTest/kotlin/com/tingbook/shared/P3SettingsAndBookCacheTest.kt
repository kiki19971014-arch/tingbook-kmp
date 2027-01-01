package com.tingbook.shared

import com.tingbook.shared.model.Book
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.platform.InMemoryFileGateway
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.storage.BookCache
import com.tingbook.shared.storage.SettingsKeys
import com.tingbook.shared.storage.SettingsStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class P3SettingsAndBookCacheTest {

    private lateinit var stores: Map<String, RecordingKeyValueStore>

    @BeforeTest
    fun setUp() {
        stores = P3TestSupport.resetBridge()
    }

    @Test
    fun settingsKeysAndDefaultsMatchAndroid() {
        assertEquals("tingbook_settings", SettingsKeys.STORE_NAME)
        assertEquals("server_url", SettingsKeys.SERVER_URL)
        assertEquals("username", SettingsKeys.USERNAME)
        assertEquals("password", SettingsKeys.PASSWORD)
        assertEquals("root_path", SettingsKeys.ROOT_PATH)
        assertEquals("local_root", SettingsKeys.LOCAL_ROOT)
        assertEquals("intro_enabled", SettingsKeys.INTRO_ENABLED)
        assertEquals("intro_seconds", SettingsKeys.INTRO_SECONDS)
        assertEquals("outro_enabled", SettingsKeys.OUTRO_ENABLED)
        assertEquals("outro_seconds", SettingsKeys.OUTRO_SECONDS)
        assertEquals("quark_cookie", SettingsKeys.QUARK_COOKIE)
        assertEquals("quark_fid", SettingsKeys.QUARK_FID)
        assertEquals("quark_fid_name", SettingsKeys.QUARK_FID_NAME)
        assertEquals("baidu_cookie", SettingsKeys.BAIDU_COOKIE)
        assertEquals("baidu_path", SettingsKeys.BAIDU_PATH)
        assertEquals("baidu_path_name", SettingsKeys.BAIDU_PATH_NAME)
        assertEquals("theme_mode", SettingsKeys.THEME_MODE)
        assertEquals("color_palette", SettingsKeys.COLOR_PALETTE)
        assertEquals("audio_focus", SettingsKeys.AUDIO_FOCUS)
        assertEquals("duration_prefetch_on_wifi", SettingsKeys.DURATION_PREFETCH_ON_WIFI)

        assertEquals("system", SettingsKeys.DEFAULT_THEME_MODE)
        assertEquals("classic", SettingsKeys.DEFAULT_COLOR_PALETTE)
        assertEquals(true, SettingsKeys.DEFAULT_INTRO_ENABLED)
        assertEquals(45, SettingsKeys.DEFAULT_INTRO_SECONDS)
        assertEquals(true, SettingsKeys.DEFAULT_OUTRO_ENABLED)
        assertEquals(30, SettingsKeys.DEFAULT_OUTRO_SECONDS)
        assertEquals(true, SettingsKeys.DEFAULT_AUDIO_FOCUS)
        assertEquals(true, SettingsKeys.DEFAULT_DURATION_PREFETCH_ON_WIFI)
    }

    @Test
    fun settingsStoreDefaultsAndRoundTripWithCommitFalse() = runTestCompatible {
        val store = stores.getValue(SettingsKeys.STORE_NAME)
        val s = SettingsStore(store)
        assertEquals(WebDavConfig(), s.webDavConfig.first())
        assertEquals("", s.localRoot.first())
        assertEquals(SkipSettings(), s.skipSettings.first())
        assertEquals("system", s.themeMode.first())
        assertEquals("classic", s.colorPalette.first())
        assertEquals(true, s.audioFocus.first())
        assertEquals(true, s.durationPrefetchOnWifi.first())

        s.saveWebDav(WebDavConfig("https://dav.test", "u", "p", "/dav"))
        s.saveLocalRoot("/sdcard/TingBook")
        s.saveSkip(SkipSettings(false, 12, false, 9))
        s.saveThemeMode("dark")
        s.saveColorPalette("forest")
        s.saveAudioFocus(false)
        s.saveDurationPrefetchOnWifi(false)
        s.saveQuark("q=cookie")
        s.saveQuarkDir("fid1", "第一季")
        s.saveBaidu("BDUSS=x")
        s.saveBaiduDir("/听书", "三体")

        assertEquals(WebDavConfig("https://dav.test", "u", "p", "/dav"), s.webDavConfig.first())
        assertEquals("/sdcard/TingBook", s.localRoot.first())
        assertEquals(SkipSettings(false, 12, false, 9), s.skipSettings.first())
        assertEquals("dark", s.themeMode.first())
        assertEquals("forest", s.colorPalette.first())
        assertEquals(false, s.audioFocus.first())
        assertEquals(false, s.durationPrefetchOnWifi.first())
        assertEquals("q=cookie", s.quarkCookie.first())
        assertEquals("fid1", s.quarkFid.first())
        assertEquals("第一季", s.quarkFidName.first())
        assertEquals("BDUSS=x", s.baiduCookie.first())
        assertEquals("/听书", s.baiduPath.first())
        assertEquals("三体", s.baiduPathName.first())
        assertTrue(store.writes.all { !it.second }, "SettingsStore 全部写入必须 commit=false")

        s.clearQuark()
        assertFalse(store.contains(SettingsKeys.QUARK_COOKIE))
        assertFalse(store.contains(SettingsKeys.QUARK_FID))
        assertFalse(store.contains(SettingsKeys.QUARK_FID_NAME))
        assertTrue(store.writes.filter { it.first.startsWith("remove:") }.all { !it.second })

        s.clearBaidu()
        assertFalse(store.contains(SettingsKeys.BAIDU_COOKIE))
        assertFalse(store.contains(SettingsKeys.BAIDU_PATH))
        assertFalse(store.contains(SettingsKeys.BAIDU_PATH_NAME))
    }

    @Test
    fun settingsStoreObserveEmitsOnStoreChanges() = runTestCompatible {
        val store = stores.getValue(SettingsKeys.STORE_NAME)
        val s = SettingsStore(store)
        var emissions = 0
        var last = ""
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        val job = scope.launch {
            s.themeMode.collect { emissions++; last = it; started.complete(Unit) }
        }
        started.await()
        s.saveThemeMode("dark")
        s.saveThemeMode("light")
        kotlinx.coroutines.delay(50)
        job.cancel()
        assertEquals("light", last)
        assertTrue(emissions >= 3, "observe() 应响应每次 emit，实际=$emissions")
    }

    @Test
    fun bookCacheV5LoadsAllFieldsAndIgnoresPlayCredentials() {
        val gateway = InMemoryFileGateway().apply { writeText(BookCache.FILE_NAME, P3RegressionFixtures.BOOK_CACHE_V5) }
        val snapshot = BookCache.load(gateway)
        assertEquals(1, snapshot.books.size)
        assertEquals(
            Book("quark:f01", "三体·第一季", SourceType.QUARK, "f01", 1, 1700000000000L,
                "c01", "三体/第一季", "第一季"),
            snapshot.books[0]
        )
        val track = snapshot.tracksMap.getValue("quark:f01")[0]
        assertEquals(123456L, track.durationMs)
        assertEquals("mp3", track.ext)
        assertEquals("", track.playUa)
        assertEquals("", track.playCookie)
        assertFalse(BookCache.isStale(gateway))
        assertTrue(gateway.exists(BookCache.FILE_NAME))
    }

    @Test
    fun bookCacheV4LegacyFieldsFallBackAndIsStaleTrue() {
        val gateway = InMemoryFileGateway().apply {
            writeText(BookCache.FILE_NAME, P3RegressionFixtures.BOOK_CACHE_V4_LEGACY)
        }
        val snapshot = BookCache.load(gateway)
        assertEquals(1, snapshot.books.size)
        assertEquals(SourceType.LOCAL, snapshot.books[0].source)
        assertEquals("", snapshot.books[0].group)
        assertEquals("", snapshot.books[0].shortTitle)
        val track = snapshot.tracksMap.getValue("local:/a")[0]
        assertEquals(0L, track.durationMs)
        assertEquals("", track.ext)
        assertTrue(BookCache.isStale(gateway), "schema=4 必须 stale")
        assertTrue(gateway.exists(BookCache.FILE_NAME), "isStale 绝不删旧缓存")
    }

    @Test
    fun bookCacheCorruptOrNonObjectReturnsEmptySnapshot() {
        val corrupt = InMemoryFileGateway().apply { writeText(BookCache.FILE_NAME, P3RegressionFixtures.BOOK_CACHE_CORRUPT) }
        assertEquals(BookCache.Snapshot(), BookCache.load(corrupt))
        assertTrue(BookCache.isStale(corrupt))

        val nonObject = InMemoryFileGateway().apply { writeText(BookCache.FILE_NAME, P3RegressionFixtures.BOOK_CACHE_NON_OBJECT) }
        assertEquals(BookCache.Snapshot(), BookCache.load(nonObject))

        assertTrue(BookCache.isStale(InMemoryFileGateway()))
    }

    @Test
    fun bookCacheSaveWritesExactFieldOrderAndSwallowsFailure() {
        val gateway = InMemoryFileGateway()
        val book = Book("quark:f01", "三体·第一季", SourceType.QUARK, "f01", 1, 1700000000000L,
            "c01", "三体/第一季", "第一季")
        val track = Track("quark:f01/a1", "第1集", "quark:f01", "三体·第一季", SourceType.QUARK,
            "a1", 0, 2048L, durationMs = 123456L, playUa = "UA", playCookie = "COOKIE", ext = "mp3")
        BookCache.save(gateway, listOf(book), mapOf("quark:f01" to listOf(track)))
        val expected = """{"schema":5,"books":[{"id":"quark:f01","title":"三体·第一季","source":"QUARK",""" +
            """"path":"f01","trackCount":1,"addedAt":1700000000000,"cover":"c01","group":"三体/第一季",""" +
            """"shortTitle":"第一季"}],"tracks":{"quark:f01":[{"id":"quark:f01/a1","title":"第1集",""" +
            """"bookId":"quark:f01","bookTitle":"三体·第一季","source":"QUARK","path":"a1","index":0,""" +
            """"size":2048,"durationMs":123456,"ext":"mp3"}]}}"""
        assertEquals(expected, gateway.readText(BookCache.FILE_NAME))
        assertEquals(BookCache.Snapshot(listOf(book), mapOf("quark:f01" to listOf(track.copy(playUa = "", playCookie = "")))),
            BookCache.load(gateway))
        assertFalse(BookCache.isStale(gateway))

        // 写入失败返回 false 不抛异常
        val failing = FailingFileGateway()
        BookCache.save(failing, listOf(book), emptyMap())
        assertFalse(failing.exists(BookCache.FILE_NAME))
        assertEquals(5, BookCache.SCHEMA_VERSION)
        assertEquals("book_snapshot.json", BookCache.FILE_NAME)
        assertTrue(PlatformBridge.fileGateway() is InMemoryFileGateway)
    }
}
