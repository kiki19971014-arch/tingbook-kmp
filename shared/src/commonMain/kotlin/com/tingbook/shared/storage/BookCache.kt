package com.tingbook.shared.storage

import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.model.Book
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.platform.FileGateway
import com.tingbook.shared.platform.PlatformBridge
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 书单快照缓存：把上一次成功扫描的结果写到 book_snapshot.json，冷启动先显示缓存 */
object BookCache {

    /** v3=就近分册；v4=散落音频归入书夹；v5=group 改为网盘完整路径 */
    const val SCHEMA_VERSION = 5
    const val FILE_NAME = "book_snapshot.json"

    data class Snapshot(
        val books: List<Book> = emptyList(),
        val tracksMap: Map<String, List<Track>> = emptyMap()
    )

    fun load(gateway: FileGateway = PlatformBridge.fileGateway()): Snapshot = try {
        val text = gateway.readText(FILE_NAME) ?: return Snapshot()
        val root = JsonOpt.parseObject(text) ?: return Snapshot()
        val books = mutableListOf<Book>()
        val bArr = JsonOpt.optJSONArray(root, "books") ?: JsonArray(emptyList())
        for (i in 0 until bArr.size) {
            val o = JsonOpt.elementAt(bArr, i) ?: return Snapshot()
            books.add(
                Book(
                    id = JsonOpt.optString(o, "id"),
                    title = JsonOpt.optString(o, "title"),
                    source = runCatching { SourceType.valueOf(JsonOpt.optString(o, "source")) }
                        .getOrDefault(SourceType.LOCAL),
                    path = JsonOpt.optString(o, "path"),
                    trackCount = JsonOpt.optInt(o, "trackCount"),
                    addedAt = JsonOpt.optLong(o, "addedAt"),
                    cover = JsonOpt.optString(o, "cover"),
                    group = JsonOpt.optString(o, "group"),
                    shortTitle = JsonOpt.optString(o, "shortTitle")
                )
            )
        }
        val tracksMap = mutableMapOf<String, List<Track>>()
        val tObj = JsonOpt.optJSONObject(root, "tracks") ?: JsonObject(emptyMap())
        for ((key, element) in tObj) {
            val arr = element as? JsonArray ?: continue
            val list = mutableListOf<Track>()
            for (j in 0 until arr.size) {
                val o = JsonOpt.elementAt(arr, j) ?: return Snapshot()
                list.add(
                    Track(
                        id = JsonOpt.optString(o, "id"),
                        title = JsonOpt.optString(o, "title"),
                        bookId = JsonOpt.optString(o, "bookId"),
                        bookTitle = JsonOpt.optString(o, "bookTitle"),
                        source = runCatching { SourceType.valueOf(JsonOpt.optString(o, "source")) }
                            .getOrDefault(SourceType.LOCAL),
                        path = JsonOpt.optString(o, "path"),
                        index = JsonOpt.optInt(o, "index"),
                        size = JsonOpt.optLong(o, "size"),
                        durationMs = JsonOpt.optLong(o, "durationMs", 0L),
                        ext = JsonOpt.optString(o, "ext")
                    )
                )
            }
            tracksMap[key] = list
        }
        Snapshot(books, tracksMap)
    } catch (_: Exception) {
        Snapshot()
    }

    /** 文件缺失 / 损坏 / schema < 5 → true；仅触发重扫，不删旧缓存 */
    fun isStale(gateway: FileGateway = PlatformBridge.fileGateway()): Boolean = try {
        val text = gateway.readText(FILE_NAME) ?: return true
        val root = JsonOpt.parseObject(text) ?: return true
        JsonOpt.optInt(root, "schema", 0) < SCHEMA_VERSION
    } catch (_: Exception) {
        true
    }

    /** 字段顺序与原 JSONObject 写入一致；写入失败吞异常，不影响主流程 */
    fun save(gateway: FileGateway, books: List<Book>, tracksMap: Map<String, List<Track>>) {
        runCatching {
            val root = buildJsonObject {
                put("schema", SCHEMA_VERSION)
                put("books", buildJsonArray {
                    books.forEach { b ->
                        add(buildJsonObject {
                            put("id", b.id)
                            put("title", b.title)
                            put("source", b.source.name)
                            put("path", b.path)
                            put("trackCount", b.trackCount)
                            put("addedAt", b.addedAt)
                            put("cover", b.cover)
                            put("group", b.group)
                            put("shortTitle", b.shortTitle)
                        })
                    }
                })
                put("tracks", buildJsonObject {
                    tracksMap.forEach { (bookId, tracks) ->
                        put(bookId, buildJsonArray {
                            tracks.forEach { t ->
                                add(buildJsonObject {
                                    put("id", t.id)
                                    put("title", t.title)
                                    put("bookId", t.bookId)
                                    put("bookTitle", t.bookTitle)
                                    put("source", t.source.name)
                                    put("path", t.path)
                                    put("index", t.index)
                                    put("size", t.size)
                                    put("durationMs", t.durationMs)
                                    put("ext", t.ext)
                                })
                            }
                        })
                    }
                })
            }
            gateway.writeText(FILE_NAME, JsonOpt.compactText(root))
        }
    }
}
