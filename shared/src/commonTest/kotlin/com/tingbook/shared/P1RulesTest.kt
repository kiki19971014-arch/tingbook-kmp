package com.tingbook.shared

import com.tingbook.shared.domain.BookGroup
import com.tingbook.shared.domain.BookTitle
import com.tingbook.shared.domain.CoverMatcher
import com.tingbook.shared.domain.LibraryItem
import com.tingbook.shared.domain.UNGROUPED_GROUP
import com.tingbook.shared.domain.buildFlatLibraryItems
import com.tingbook.shared.domain.buildFolderItems
import com.tingbook.shared.domain.buildLibraryItems
import com.tingbook.shared.domain.pickResumeMs
import com.tingbook.shared.domain.SkipRules
import com.tingbook.shared.domain.sortLibraryItems
import com.tingbook.shared.model.Book
import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.TrackPlayState
import com.tingbook.shared.platform.currentTimeMillis
import com.tingbook.shared.playback.VlcOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class P1RulesTest {

    // ---------- 平台时钟 & Book.addedAt ----------

    @Test
    fun bookAddedAtDefaultsToPlatformClock() {
        val before = currentTimeMillis()
        val book = Book(id = "local:/a", title = "三体", source = SourceType.LOCAL, path = "/a", trackCount = 3)
        val after = currentTimeMillis()
        assertTrue(book.addedAt in before..after, "addedAt=${book.addedAt} should be within [$before, $after]")
    }

    // ---------- BookTitle ----------

    @Test
    fun bookTitleIsGenericRoot() {
        assertTrue(BookTitle.isGenericRoot(""))
        assertTrue(BookTitle.isGenericRoot(" 听书 "))
        assertTrue(BookTitle.isGenericRoot("TingBook"))
        assertTrue(BookTitle.isGenericRoot("默认书单"))
        assertTrue(BookTitle.isGenericRoot("DOWNLOADS"))
        assertFalse(BookTitle.isGenericRoot("三体"))
        assertFalse(BookTitle.isGenericRoot("科幻"))
    }

    @Test
    fun bookTitleBuildsFromNearestNonBlankParent() {
        assertEquals("三体", BookTitle.build(emptyList(), "三体"))
        assertEquals("三体", BookTitle.build(listOf("听书", "  "), "三体"))
        assertEquals("三体·第一季", BookTitle.build(listOf("听书", "三体"), "第一季"))
        assertEquals("三体", BookTitle.build(listOf("三体"), "三体"))
        // name 已包含父名时不重复拼接
        assertEquals("三体·第一季", BookTitle.build(listOf("三体"), "三体·第一季"))
        assertEquals("三体·SAN-TI", BookTitle.build(listOf("三体"), "SAN-TI"))
    }

    // ---------- CoverMatcher ----------

    @Test
    fun coverMatcherRecognizesImageExtensions() {
        assertTrue(CoverMatcher.isImage("cover.JPG"))
        assertTrue(CoverMatcher.isImage("封面.webp"))
        assertTrue(CoverMatcher.isImage("a.b.png"))
        assertFalse(CoverMatcher.isImage("track01.mp3"))
        assertFalse(CoverMatcher.isImage("cover.txt"))
        assertFalse(CoverMatcher.isImage("noextension"))
    }

    @Test
    fun coverMatcherPriorityExactTitleThenPreferredThenAlphabetical() {
        // 书名精确匹配 (score=0) 优先于 cover 等通用名 (score>=10)
        assertEquals("三体.jpg", CoverMatcher.pick(listOf("cover.jpg", "三体.jpg"), "三体"))
        // titles 越靠前优先级越高（score = 标题下标），不受文件列表顺序影响
        assertEquals("第一季.jpg", CoverMatcher.pick(listOf("三体.jpg", "第一季.jpg"), "第一季", "三体"))
        // PREFERRED 顺序：cover < folder < front < 封面
        assertEquals("cover.jpg", CoverMatcher.pick(listOf("封面.png", "folder.jpg", "cover.jpg"), "三体"))
        assertEquals("front.webp", CoverMatcher.pick(listOf("zzz.jpg", "front.webp"), "三体"))
        // 非图片被忽略，同级按文件名字母序
        assertEquals("a.jpg", CoverMatcher.pick(listOf("01.mp3", "b.jpg", "a.jpg"), "三体"))
        assertNull(CoverMatcher.pick(listOf("01.mp3", "readme.txt"), "三体"))
        assertNull(CoverMatcher.pick(emptyList()))
    }

    // ---------- LibraryGroups ----------

    private fun sampleBooks(): List<Book> = listOf(
        Book("local:1", "三体 I", SourceType.LOCAL, "/a/1", 3, group = "科幻/三体"),
        Book("local:2", "三体 II", SourceType.LOCAL, "/a/2", 2, group = "科幻/三体"),
        Book("local:3", "大秦帝国", SourceType.LOCAL, "/b/3", 5, group = "历史/大秦"),
        Book("local:4", "科幻总集", SourceType.LOCAL, "/c/4", 1, group = "科幻"),
        Book("webdav:5", "网盘散书", SourceType.WEBDAV, "/d/5", 4, group = "")
    )

    private fun sampleProgress(): Map<String, ListenProgress> = mapOf(
        "local:1" to ListenProgress("local:1", positionMs = 1000, updatedAt = 100),
        "local:2" to ListenProgress("local:2", positionMs = 500, updatedAt = 300),
        "local:3" to ListenProgress("local:3", trackIndex = 2, updatedAt = 200),
        "local:4" to ListenProgress("local:4", positionMs = 800, updatedAt = 400)
    )

    @Test
    fun buildLibraryItemsBuildsDirectoryTreeAndSortsByRecentProgress() {
        val (topItems, groups) = buildLibraryItems(sampleBooks(), sampleProgress())

        // 顶层节点按 (来源, 一级分组) 建树，按 updatedAt 降序：科幻(400) > 历史(200) > 未分组(0)
        assertEquals(3, topItems.size)
        val sciFiRoot = (topItems[0] as LibraryItem.Folder).group
        val historyRoot = (topItems[1] as LibraryItem.Folder).group
        val webdavRoot = (topItems[2] as LibraryItem.Folder).group
        assertEquals("group:LOCAL:科幻", sciFiRoot.id)
        assertEquals("group:LOCAL:历史", historyRoot.id)
        assertEquals("group:WEBDAV:$UNGROUPED_GROUP", webdavRoot.id)
        assertEquals(400L, sciFiRoot.updatedAt)
        assertEquals(200L, historyRoot.updatedAt)
        assertEquals(0L, webdavRoot.updatedAt)
        assertEquals(3, sciFiRoot.bookCount)
        assertEquals(6, sciFiRoot.trackCount)
        assertEquals("local:4", sciFiRoot.recentBook?.id)
        assertEquals(1, historyRoot.bookCount)
        assertEquals(5, historyRoot.trackCount)
        assertEquals("local:3", historyRoot.recentBook?.id)

        assertEquals(listOf("三体"), sciFiRoot.children.map { it.title })
        assertEquals(listOf("大秦"), historyRoot.children.map { it.title })
        assertEquals(listOf("group:LOCAL:历史", "group:LOCAL:历史/大秦", "group:LOCAL:科幻",
            "group:LOCAL:科幻/三体", "group:WEBDAV:$UNGROUPED_GROUP"), groups.keys.toList().sorted())

        // 叶节点内 directBooks 按进度 updatedAt 降序，recentBook 为最近有效进度
        val santti = groups.getValue("group:LOCAL:科幻/三体")
        assertEquals(listOf("local:2", "local:1"), santti.books.map { it.id })
        assertEquals("local:2", santti.recentBook?.id)
        assertEquals(300L, santti.recentProgress?.updatedAt)
        assertEquals(5, santti.trackCount)
        assertEquals(listOf("科幻", "三体"), santti.path)
        assertEquals(listOf("local:3"), groups.getValue("group:LOCAL:历史/大秦").books.map { it.id })

        // 未分组的 WebDAV 书
        assertEquals(listOf("webdav:5"), webdavRoot.books.map { it.id })
        assertEquals("网盘散书", webdavRoot.books.first().title)
        assertTrue(webdavRoot.books.first().addedAt > 0L)
    }

    @Test
    fun buildFolderItemsFlatItemsAndSorting() {
        val books = sampleBooks()
        val progress = sampleProgress()
        val (_, groups) = buildLibraryItems(books, progress)
        val sciFi = groups.getValue("group:LOCAL:科幻")

        // 文件夹与直属书籍按 updatedAt 混合排序：科幻总集(400) > 三体子目录(300)
        val items = buildFolderItems(sciFi, progress)
        assertEquals(2, items.size)
        assertTrue(items[0] is LibraryItem.BookItem && (items[0] as LibraryItem.BookItem).book.id == "local:4")
        assertTrue(items[1] is LibraryItem.Folder && (items[1] as LibraryItem.Folder).group.title == "三体")
        // 子目录内部：先子文件夹，后直属书籍，且各自按进度排序
        val santtiItems = buildFolderItems(groups.getValue("group:LOCAL:科幻/三体"), progress)
        assertEquals(listOf("local:2", "local:1"), santtiItems.map { (it as LibraryItem.BookItem).book.id })

        // 平铺列表按进度时间降序，无进度排最后
        val flat = buildFlatLibraryItems(books, progress)
        assertEquals(listOf("local:4", "local:2", "local:3", "local:1", "webdav:5"),
            flat.map { (it as LibraryItem.BookItem).book.id })

        val customGroups = mapOf("g1" to BookGroup("g1", "旧", emptyList(), emptyList(), emptyList(), null, null, 0))
        val sorted = sortLibraryItems(
            listOf(
                LibraryItem.Folder(customGroups.getValue("g1")),
                LibraryItem.BookItem(books.first())
            ),
            progress,
            customGroups + ("g1" to customGroups.getValue("g1").copy(recentProgress = ListenProgress("x", updatedAt = 999)))
        )
        assertTrue(sorted.first() is LibraryItem.Folder)
    }

    // ---------- TrackPlayState.hasUsableProgress ----------

    @Test
    fun trackPlayStateHasUsableProgress() {
        assertFalse(TrackPlayState().hasUsableProgress)
        assertTrue(TrackPlayState(positionMs = 1L).hasUsableProgress)
        assertTrue(TrackPlayState(positionMs = 12345L).hasUsableProgress)
        assertFalse(TrackPlayState(positionMs = 12345L, completed = true).hasUsableProgress)
        assertFalse(TrackPlayState(positionMs = 0L, completed = true).hasUsableProgress)
    }

    // ---------- pickResumeMs ----------

    @Test
    fun pickResumeMsCompletedReplaysFromStart() {
        assertEquals(0L, pickResumeMs(
            "t1",
            mapOf("t1" to 45_000L),
            mapOf("t1" to TrackPlayState(positionMs = 45_000L, completed = true))
        ))
    }

    @Test
    fun pickResumeMsTrackPositionsIsAuthoritativeIncludingZero() {
        assertEquals(12_345L, pickResumeMs(
            "t1",
            mapOf("t1" to 12_345L),
            mapOf("t1" to TrackPlayState(positionMs = 99_999L))
        ))
        // 0 表示明确回到开头，不能被 UI 镜像覆盖
        assertEquals(0L, pickResumeMs(
            "t1",
            mapOf("t1" to 0L),
            mapOf("t1" to TrackPlayState(positionMs = 88_888L))
        ))
        // 负值无效，回退到 UI 镜像
        assertEquals(7_777L, pickResumeMs(
            "t1",
            mapOf("t1" to -1L),
            mapOf("t1" to TrackPlayState(positionMs = 7_777L))
        ))
    }

    @Test
    fun pickResumeMsFallsBackToTrackStatesThenZero() {
        assertEquals(32_100L, pickResumeMs(
            "t1",
            emptyMap(),
            mapOf("t1" to TrackPlayState(positionMs = 32_100L))
        ))
        assertEquals(0L, pickResumeMs("t1", emptyMap(), emptyMap()))
        assertEquals(0L, pickResumeMs(
            "t1",
            emptyMap(),
            mapOf("t1" to TrackPlayState(positionMs = 0L, completed = false))
        ))
        assertEquals(0L, pickResumeMs(
            "t1",
            emptyMap(),
            mapOf("t2" to TrackPlayState(positionMs = 50_000L))
        ))
    }

    // ---------- SkipRules ----------

    @Test
    fun skipRulesEffectiveSettings() {
        val global = SkipSettings(introEnabled = true, introSeconds = 45, outroEnabled = true, outroSeconds = 30)
        val override = SkipSettings(introEnabled = false, introSeconds = 10, outroEnabled = false, outroSeconds = 5)
        assertEquals(global, SkipRules.effective(global, null))
        assertEquals(override, SkipRules.effective(global, override))
    }

    @Test
    fun skipRulesIntroAndOutroCalculations() {
        val settings = SkipSettings(introEnabled = true, introSeconds = 45, outroEnabled = true, outroSeconds = 30)
        val skip = SkipRules

        assertEquals(45_000L, skip.introSeekMs(settings))
        assertNull(skip.introSeekMs(settings.copy(introEnabled = false)))
        assertEquals(90_000L, skip.outroSeekMs(settings, 120_000L))
        assertEquals(0L, skip.outroSeekMs(settings, 20_000L))
        assertNull(skip.outroSeekMs(settings, 0L))
        assertNull(skip.outroSeekMs(settings.copy(outroEnabled = false), 120_000L))

        assertTrue(skip.shouldAutoSkipIntro(settings, 0L))
        assertTrue(skip.shouldAutoSkipIntro(settings, 44_999L))
        assertFalse(skip.shouldAutoSkipIntro(settings, 45_000L))
        assertFalse(skip.shouldAutoSkipIntro(settings, -1L))
        assertFalse(skip.shouldAutoSkipIntro(settings.copy(introEnabled = false), 0L))

        assertTrue(skip.shouldAutoSkipOutro(settings, 90_000L, 120_000L))
        assertTrue(skip.shouldAutoSkipOutro(settings, 119_000L, 120_000L))
        assertFalse(skip.shouldAutoSkipOutro(settings, 89_999L, 120_000L))
        assertFalse(skip.shouldAutoSkipOutro(settings, 0L, 0L))
        assertFalse(skip.shouldAutoSkipOutro(settings.copy(outroEnabled = false), 95_000L, 120_000L))
    }

    // ---------- VlcOptions ----------

    @Test
    fun vlcOptionsFactories() {
        assertEquals(listOf("--no-video", "--audio-time-stretch", "--no-media-library"), VlcOptions.libVlcOptions())
        assertEquals(
            listOf(VlcOptions.libVlcOptions(), listOf("--no-video"), emptyList()),
            VlcOptions.libVlcOptionsCandidates()
        )
        assertEquals(
            listOf(
                ":http-user-agent=Mozilla/5.0",
                ":http-referrer=https://example.com",
                ":http-cookies=sid=1",
                ":http-forward-cookies",
                ":network-caching=1500"
            ),
            VlcOptions.mediaOptionsForNetwork("Mozilla/5.0", "https://example.com", "sid=1")
        )
        assertEquals(
            listOf(":http-forward-cookies", ":network-caching=1500"),
            VlcOptions.mediaOptionsForNetwork(" ", "", "")
        )
        assertTrue(VlcOptions.mediaOptionsForLocal().isEmpty())
    }
}
