package com.tingbook.shared

import com.tingbook.shared.model.Book
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.platform.FileGateway
import com.tingbook.shared.storage.BookCache
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** JVM 临时目录真实文件落地验证（仅 jvmTest 使用 java.io，commonMain 保持零平台依赖） */
class P3JvmFileGatewayTest {

    private class TempDirFileGateway(private val root: File) : FileGateway {
        private fun resolve(fileName: String): File? {
            if (fileName.isBlank() || fileName.contains('/') || fileName.contains('\\')) return null
            return File(root, fileName)
        }

        override fun exists(fileName: String): Boolean = resolve(fileName)?.exists() ?: false
        override fun readText(fileName: String): String? =
            resolve(fileName)?.takeIf { it.exists() }?.readText()
        override fun writeText(fileName: String, text: String): Boolean = try {
            val f = resolve(fileName) ?: return false
            f.writeText(text)
            true
        } catch (_: Exception) {
            false
        }
        override fun delete(fileName: String): Boolean = resolve(fileName)?.delete() ?: false
    }

    private fun tempGateway(): Pair<File, TempDirFileGateway> {
        val dir = Files.createTempDirectory("p3-book-cache-").toFile()
        return dir to TempDirFileGateway(dir)
    }

    @Test
    fun jvmFileGatewayRoundTripAndDelete() {
        val (dir, gw) = tempGateway()
        try {
            assertFalse(gw.exists(BookCache.FILE_NAME))
            assertNull(gw.readText(BookCache.FILE_NAME))
            assertFalse(gw.delete(BookCache.FILE_NAME))
            assertTrue(gw.writeText(BookCache.FILE_NAME, "hello"))
            assertTrue(gw.exists(BookCache.FILE_NAME))
            assertEquals("hello", gw.readText(BookCache.FILE_NAME))
            assertTrue(gw.writeText(BookCache.FILE_NAME, "overwritten"))
            assertEquals("overwritten", gw.readText(BookCache.FILE_NAME))
            assertFalse(gw.writeText("../escape.json", "bad"))
            assertFalse(File(dir.parentFile, "escape.json").exists())
            assertTrue(gw.delete(BookCache.FILE_NAME))
            assertFalse(gw.exists(BookCache.FILE_NAME))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun bookCachePersistsToRealDiskWithExactJson() {
        val (dir, gw) = tempGateway()
        try {
            assertTrue(BookCache.isStale(gw))
            val book = Book("local:/a", "三体", SourceType.LOCAL, "/a", 1, 1700000000000L,
                "cover.jpg", "科幻", "三体")
            val track = Track("local:/a/1.mp3", "第1集", "local:/a", "三体", SourceType.LOCAL,
                "/a/1.mp3", 0, 4096L, durationMs = 60000L, ext = "mp3")
            BookCache.save(gw, listOf(book), mapOf("local:/a" to listOf(track)))
            val json = File(dir, BookCache.FILE_NAME).readText()
            assertTrue(json.startsWith("""{"schema":5,"books":["""))
            assertFalse(json.contains("playUa"))
            assertFalse(BookCache.isStale(gw))
            assertEquals(BookCache.Snapshot(listOf(book), mapOf("local:/a" to listOf(track))), BookCache.load(gw))

            // 旧 schema=4 触 stale 但不删文件
            gw.writeText(BookCache.FILE_NAME, P3RegressionFixtures.BOOK_CACHE_V4_LEGACY)
            assertTrue(BookCache.isStale(gw))
            assertEquals("旧书", BookCache.load(gw).books[0].title)
            assertTrue(File(dir, BookCache.FILE_NAME).exists())

            // 损坏 JSON 返回空快照
            gw.writeText(BookCache.FILE_NAME, P3RegressionFixtures.BOOK_CACHE_CORRUPT)
            assertEquals(BookCache.Snapshot(), BookCache.load(gw))
            assertTrue(BookCache.isStale(gw))
        } finally {
            dir.deleteRecursively()
        }
    }
}
