package com.tingbook.shared.storage

import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.platform.currentTimeMillis
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 收听进度：三 key（progress_json / track_positions_json / completed_tracks_json），全部 commit=false */
object ProgressStore {
    const val STORE_NAME = "tingbook_progress"
    const val KEY = "progress_json"
    const val TRACK_KEY = "track_positions_json"
    const val COMPLETED_KEY = "completed_tracks_json"

    private fun readObject(store: KeyValueStore, key: String): JsonObject = runCatching {
        val raw = store.getString(key, "{}")
        if (raw.isBlank()) JsonOpt.EMPTY_OBJECT
        else JsonOpt.parseObject(raw) ?: JsonOpt.EMPTY_OBJECT
    }.getOrDefault(JsonOpt.EMPTY_OBJECT)

    private fun writeObject(store: KeyValueStore, key: String, obj: JsonObject) {
        runCatching { store.putString(key, JsonOpt.compactText(obj), commit = false) }
    }

    fun loadCompleted(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME)): Set<String> = try {
        val raw = store.getString(COMPLETED_KEY, "")
        if (raw.isBlank()) emptySet()
        else {
            val root = JsonOpt.parseObject(raw) ?: return emptySet()
            root.entries.filter { (_, v) -> isTruePrimitive(v) }.map { it.key }.toSet()
        }
    } catch (_: Exception) {
        emptySet()
    }

    private fun isTruePrimitive(element: kotlinx.serialization.json.JsonElement): Boolean =
        element is kotlinx.serialization.json.JsonPrimitive &&
            element.content.equals("true", ignoreCase = true)

    fun saveCompleted(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), trackId: String) {
        if (trackId.isBlank()) return
        runCatching {
            val root = readObject(store, COMPLETED_KEY).toMutableMap()
            root[trackId] = kotlinx.serialization.json.JsonPrimitive(true)
            writeObject(store, COMPLETED_KEY, JsonObject(root))
        }
    }

    fun clearCompleted(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        runCatching {
            val root = readObject(store, COMPLETED_KEY).toMutableMap()
            trackIds.forEach { root.remove(it) }
            writeObject(store, COMPLETED_KEY, JsonObject(root))
        }
    }

    /** 读取每集进度表；只返回 v > 0 的条目 */
    fun loadTracks(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME)): Map<String, Long> = try {
        val root = readObject(store, TRACK_KEY)
        val map = mutableMapOf<String, Long>()
        for ((k, element) in root) {
            val v = (element as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() ?: continue
            if (v > 0) map[k] = v
        }
        map
    } catch (_: Exception) {
        emptyMap()
    }

    /** positionMs==0 删除 key；<0 或空白 key 直接返回 */
    fun saveTrack(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), trackId: String, positionMs: Long) {
        if (trackId.isBlank() || positionMs < 0L) return
        runCatching {
            val root = readObject(store, TRACK_KEY).toMutableMap()
            if (positionMs == 0L) {
                root.remove(trackId)
            } else {
                root[trackId] = kotlinx.serialization.json.JsonPrimitive(positionMs)
            }
            writeObject(store, TRACK_KEY, JsonObject(root))
        }
    }

    fun clearTracks(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        runCatching {
            val root = readObject(store, TRACK_KEY).toMutableMap()
            trackIds.forEach { root.remove(it) }
            writeObject(store, TRACK_KEY, JsonObject(root))
        }
    }

    fun loadAll(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME)): Map<String, ListenProgress> = try {
        val root = readObject(store, KEY)
        val map = mutableMapOf<String, ListenProgress>()
        for ((key, element) in root) {
            val o = element as? JsonObject ?: continue
            map[key] = ListenProgress(
                bookId = key,
                trackId = JsonOpt.optString(o, "trackId"),
                trackIndex = JsonOpt.optInt(o, "trackIndex"),
                positionMs = JsonOpt.optLong(o, "positionMs"),
                updatedAt = JsonOpt.optLong(o, "updatedAt")
            )
        }
        map
    } catch (_: Exception) {
        emptyMap()
    }

    /** 覆盖 updatedAt = currentTimeMillis()，忽略入参 updatedAt */
    fun save(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), progress: ListenProgress) {
        runCatching {
            val root = readObject(store, KEY).toMutableMap()
            root[progress.bookId] = buildJsonObject {
                put("trackId", progress.trackId)
                put("trackIndex", progress.trackIndex)
                put("positionMs", progress.positionMs)
                put("updatedAt", currentTimeMillis())
            }
            writeObject(store, KEY, JsonObject(root))
        }
    }

    fun clear(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), bookId: String) {
        runCatching {
            val root = readObject(store, KEY).toMutableMap()
            root.remove(bookId)
            writeObject(store, KEY, JsonObject(root))
        }
    }
}
