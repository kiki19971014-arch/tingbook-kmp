package com.tingbook.shared

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.storage.BookSkipStore
import com.tingbook.shared.storage.BookSpeedStore
import com.tingbook.shared.storage.ProgressStore
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class P3ProgressAndOverridesTest {

    private lateinit var stores: Map<String, RecordingKeyValueStore>

    @BeforeTest
    fun setUp() {
        stores = P3TestSupport.resetBridge()
    }

    @Test
    fun progressStoreNamesAndCompletedKey() {
        val store = stores.getValue(ProgressStore.STORE_NAME)
        assertEquals("tingbook_progress", ProgressStore.STORE_NAME)
        assertEquals("progress_json", ProgressStore.KEY)
        assertEquals("track_positions_json", ProgressStore.TRACK_KEY)
        assertEquals("completed_tracks_json", ProgressStore.COMPLETED_KEY)

        store.putString(ProgressStore.COMPLETED_KEY, P3RegressionFixtures.COMPLETED_TRACKS_JSON)
        assertEquals(setOf("t1", "t3"), ProgressStore.loadCompleted(store))
        ProgressStore.saveCompleted(store, " ")
        assertEquals(setOf("t1", "t3"), ProgressStore.loadCompleted(store))
        ProgressStore.saveCompleted(store, "t2")
        assertEquals(setOf("t1", "t2", "t3"), ProgressStore.loadCompleted(store))
        ProgressStore.clearCompleted(store, listOf("t1", "t3"))
        assertEquals(setOf("t2"), ProgressStore.loadCompleted(store))
        assertTrue(store.writes.all { !it.second }, "ProgressStore 全部写入 commit=false")
    }

    @Test
    fun progressStoreTrackPositionsZeroDeletesAndFiltersNonPositive() {
        val store = stores.getValue(ProgressStore.STORE_NAME)
        store.putString(ProgressStore.TRACK_KEY, P3RegressionFixtures.TRACK_POSITIONS_JSON)
        assertEquals(mapOf("t1" to 45000L, "t4" to 123L), ProgressStore.loadTracks(store))

        ProgressStore.saveTrack(store, "t1", 0L)
        assertFalse(store.raw(ProgressStore.TRACK_KEY).orEmpty().contains("\"t1\""))
        ProgressStore.saveTrack(store, " ", 500L)
        ProgressStore.saveTrack(store, "t5", -1L)
        assertFalse(store.contains("t5"))
        ProgressStore.saveTrack(store, "t5", 900L)
        assertEquals(mapOf("t4" to 123L, "t5" to 900L), ProgressStore.loadTracks(store))
        ProgressStore.clearTracks(store, listOf("t4", "t5"))
        assertEquals(emptyMap(), ProgressStore.loadTracks(store))
    }

    @Test
    fun progressStoreSaveOverridesUpdatedAtAndClearOnlyTarget() {
        val store = stores.getValue(ProgressStore.STORE_NAME)
        store.putString(ProgressStore.KEY, P3RegressionFixtures.PROGRESS_JSON)
        val existing = ProgressStore.loadAll(store).getValue("book1")
        assertEquals("t1", existing.trackId)
        assertEquals(3, existing.trackIndex)
        assertEquals(45000L, existing.positionMs)
        assertEquals(111L, existing.updatedAt)

        val before = com.tingbook.shared.platform.currentTimeMillis()
        ProgressStore.save(store, ListenProgress("book1", "t9", 9, 888L, updatedAt = 1L))
        val after = com.tingbook.shared.platform.currentTimeMillis()
        val saved = ProgressStore.loadAll(store).getValue("book1")
        assertEquals("t9", saved.trackId)
        assertTrue(saved.updatedAt in before..after, "updatedAt 必须是当前时钟")
        ProgressStore.save(store, ListenProgress("book2", "t2", 1, 100L))
        assertEquals(2, ProgressStore.loadAll(store).size)
        ProgressStore.clear(store, "book1")
        assertEquals(setOf("book2"), ProgressStore.loadAll(store).keys)
        assertTrue(store.writes.all { !it.second })
    }

    @Test
    fun corruptedJsonInProgressStoreReturnsEmpty() {
        val store = stores.getValue(ProgressStore.STORE_NAME)
        store.putString(ProgressStore.KEY, "{broken")
        store.putString(ProgressStore.TRACK_KEY, "[]")
        store.putString(ProgressStore.COMPLETED_KEY, "bad")
        assertEquals(emptyMap(), ProgressStore.loadAll(store))
        assertEquals(emptyMap(), ProgressStore.loadTracks(store))
        assertEquals(emptySet(), ProgressStore.loadCompleted(store))
    }

    @Test
    fun bookSkipStoreDefaultsBlankAndCommitTrue() {
        val store = stores.getValue(BookSkipStore.STORE_NAME)
        assertEquals("tingbook_book_skip", BookSkipStore.STORE_NAME)
        assertEquals("book_skip_json", BookSkipStore.KEY)
        assertNull(BookSkipStore.load(store, " "))
        assertNull(BookSkipStore.load(store, "missing"))

        store.putString(BookSkipStore.KEY, P3RegressionFixtures.BOOK_SKIP_JSON)
        store.writes.clear() // 以下仅校验 BookSkipStore 自身写入的 commit 语义
        assertEquals(SkipSettings(false, 15, true, 12), BookSkipStore.load(store, "book1"))
        BookSkipStore.save(store, "book2", SkipSettings(false, 1, false, 2))
        assertEquals(SkipSettings(false, 1, false, 2), BookSkipStore.load(store, "book2"))
        BookSkipStore.clear(store, "book1")
        assertNull(BookSkipStore.load(store, "book1"))
        BookSkipStore.save(store, " ", SkipSettings())
        BookSkipStore.clear(store, " ")
        assertTrue(store.writes.isNotEmpty() && store.writes.all { it.second }, "BookSkipStore 全部写入 commit=true")
        assertEquals(PlatformBridge.keyValueStore(BookSkipStore.STORE_NAME).name, BookSkipStore.STORE_NAME)
    }

    @Test
    fun bookSpeedStoreSanitizeAndGlobalFallbackWithCommitTrue() {
        val store = stores.getValue(BookSpeedStore.STORE_NAME)
        assertEquals("tingbook_book_speed", BookSpeedStore.STORE_NAME)
        assertEquals("book_speed_json", BookSpeedStore.KEY)
        assertEquals("__global__", BookSpeedStore.GLOBAL_KEY)
        assertEquals(0.5f, BookSpeedStore.MIN)
        assertEquals(3.0f, BookSpeedStore.MAX)

        store.putString(BookSpeedStore.KEY, P3RegressionFixtures.BOOK_SPEED_JSON)
        store.writes.clear() // 以下仅校验 BookSpeedStore 自身写入的 commit 语义
        assertEquals(1.5f, BookSpeedStore.load(store, "book1"))
        assertNull(BookSpeedStore.load(store, "book2"), "缺 speed 键返回 null")
        assertNull(BookSpeedStore.load(store, " "))
        assertEquals(1.25f, BookSpeedStore.loadGlobal(store))
        assertEquals(1.5f, BookSpeedStore.effective(store, "book1"))
        assertEquals(1.25f, BookSpeedStore.effective(store, "book2"))
        assertEquals(1.25f, BookSpeedStore.effective(store, "other"))

        BookSpeedStore.save(store, "invalid", 0.4f)
        assertEquals(0.5f, BookSpeedStore.load(store, "invalid"))
        BookSpeedStore.save(store, "invalid", 5f)
        assertEquals(3.0f, BookSpeedStore.load(store, "invalid"))
        BookSpeedStore.save(store, "invalid", Float.NaN)
        assertEquals(1f, BookSpeedStore.load(store, "invalid"))
        BookSpeedStore.save(store, "invalid", Float.POSITIVE_INFINITY)
        assertEquals(1f, BookSpeedStore.load(store, "invalid"))
        assertEquals(1f, BookSpeedStore.effective(store, "invalid"), "NaN/Infinity 归 1f")

        BookSpeedStore.saveGlobal(store, -2f)
        assertEquals(1f, BookSpeedStore.loadGlobal(store))
        BookSpeedStore.clear(store, "invalid")
        assertNull(BookSpeedStore.load(store, "invalid"))
        assertTrue(store.writes.isNotEmpty() && store.writes.all { it.second }, "BookSpeedStore 全部写入 commit=true")
    }

    @Test
    fun overridesSurviveCorruptJson() {
        val skip = stores.getValue(BookSkipStore.STORE_NAME)
        val speed = stores.getValue(BookSpeedStore.STORE_NAME)
        skip.putString(BookSkipStore.KEY, "{bad")
        speed.putString(BookSpeedStore.KEY, "[]")
        assertNull(BookSkipStore.load(skip, "book1"))
        assertNull(BookSpeedStore.load(speed, "book1"))
        assertEquals(1f, BookSpeedStore.loadGlobal(speed))
    }
}
