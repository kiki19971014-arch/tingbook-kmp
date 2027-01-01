package com.tingbook.shared.storage

import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 仅对本书生效的跳过片头片尾设置；所有写入 commit=true（对齐原 .commit()） */
object BookSkipStore {
    const val STORE_NAME = "tingbook_book_skip"
    const val KEY = "book_skip_json"

    private fun readMap(store: KeyValueStore): JsonObject = runCatching {
        val raw = store.getString(KEY, "{}")
        if (raw.isBlank()) JsonOpt.EMPTY_OBJECT else JsonOpt.parseObject(raw) ?: JsonOpt.EMPTY_OBJECT
    }.getOrDefault(JsonOpt.EMPTY_OBJECT)

    private fun writeMap(store: KeyValueStore, root: JsonObject) {
        runCatching { store.putString(KEY, JsonOpt.compactText(root), commit = true) }
    }

    /** 返回 null 表示这本书没有专属设置，应使用全局设置 */
    fun load(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), bookId: String): SkipSettings? {
        if (bookId.isBlank()) return null
        val o = JsonOpt.optJSONObject(readMap(store), bookId) ?: return null
        return SkipSettings(
            introEnabled = JsonOpt.optBoolean(o, "introEnabled", true),
            introSeconds = JsonOpt.optInt(o, "introSeconds", 45),
            outroEnabled = JsonOpt.optBoolean(o, "outroEnabled", true),
            outroSeconds = JsonOpt.optInt(o, "outroSeconds", 30)
        )
    }

    fun save(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), bookId: String, s: SkipSettings) {
        if (bookId.isBlank()) return
        val root = readMap(store).toMutableMap()
        root[bookId] = buildJsonObject {
            put("introEnabled", s.introEnabled)
            put("introSeconds", s.introSeconds)
            put("outroEnabled", s.outroEnabled)
            put("outroSeconds", s.outroSeconds)
        }
        writeMap(store, JsonObject(root))
    }

    fun clear(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), bookId: String) {
        if (bookId.isBlank()) return
        val root = readMap(store).toMutableMap()
        root.remove(bookId)
        writeMap(store, JsonObject(root))
    }
}
