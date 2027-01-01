package com.tingbook.shared.storage

import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 播放倍速记忆；所有写入 commit=true（对齐原 .commit()） */
object BookSpeedStore {
    const val STORE_NAME = "tingbook_book_speed"
    const val KEY = "book_speed_json"
    const val GLOBAL_KEY = "__global__"
    const val MIN = 0.5f
    const val MAX = 3.0f

    private fun readMap(store: KeyValueStore): JsonObject = runCatching {
        val raw = store.getString(KEY, "{}")
        if (raw.isBlank()) JsonOpt.EMPTY_OBJECT else JsonOpt.parseObject(raw) ?: JsonOpt.EMPTY_OBJECT
    }.getOrDefault(JsonOpt.EMPTY_OBJECT)

    private fun writeMap(store: KeyValueStore, root: JsonObject) {
        runCatching { store.putString(KEY, JsonOpt.compactText(root), commit = true) }
    }

    private fun optDouble(obj: JsonObject, key: String, default: Double): Double =
        (obj[key] as? JsonPrimitive)?.content?.toDoubleOrNull() ?: default

    private fun sanitize(speed: Float): Float =
        if (speed.isFinite() && speed > 0f) speed.coerceIn(MIN, MAX) else 1f

    /** 这本书的专属倍速；null 表示没设置过，应使用全局默认 */
    fun load(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), bookId: String): Float? {
        if (bookId.isBlank()) return null
        val o = JsonOpt.optJSONObject(readMap(store), bookId) ?: return null
        if (!JsonOpt.has(o, "speed")) return null
        return sanitize(optDouble(o, "speed", 1.0).toFloat())
    }

    fun save(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), bookId: String, speed: Float) {
        if (bookId.isBlank()) return
        val root = readMap(store).toMutableMap()
        root[bookId] = buildJsonObject { put("speed", sanitize(speed).toDouble()) }
        writeMap(store, JsonObject(root))
    }

    fun clear(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), bookId: String) {
        if (bookId.isBlank()) return
        val root = readMap(store).toMutableMap()
        root.remove(bookId)
        writeMap(store, JsonObject(root))
    }

    /** 全局默认倍速：没设过专属倍速的书沿用这个值 */
    fun loadGlobal(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME)): Float =
        sanitize(optDouble(readMap(store), GLOBAL_KEY, 1.0).toFloat())

    fun saveGlobal(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), speed: Float) {
        val root = readMap(store).toMutableMap()
        root[GLOBAL_KEY] = JsonPrimitive(sanitize(speed).toDouble())
        writeMap(store, JsonObject(root))
    }

    /** 某本书最终生效的倍速：专属优先，否则全局默认 */
    fun effective(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), bookId: String): Float =
        load(store, bookId) ?: loadGlobal(store)
}
