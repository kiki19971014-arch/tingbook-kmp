package com.tingbook.shared.storage

import com.tingbook.shared.codec.JsonOpt
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.platform.currentTimeMillis
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** 网盘临时直链缓存（TTL 30min，百度 fsId 加 baidu: 前缀隔离），全部 commit=false */
object DownloadLinkCache {
    const val STORE_NAME = "quark_download_links"
    const val TTL_MS = 30 * 60 * 1000L
    private const val MAX_ENTRIES = 2000

    fun keyFor(source: SourceType, path: String): String =
        if (source == SourceType.BAIDU) "baidu:$path" else path

    private fun entry(store: KeyValueStore, fid: String): JsonObject? {
        val raw = store.getString(fid, "")
        if (raw.isBlank()) return null
        val o = JsonOpt.parseObject(raw) ?: return null
        if (JsonOpt.optLong(o, "expire", 0L) > currentTimeMillis()) return o
        runCatching { store.remove(fid, commit = false) }
        return null
    }

    fun get(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), fid: String): String? =
        entry(store, fid)?.let { JsonOpt.optString(it, "url").takeIf { url -> url.isNotBlank() } }

    /** 旧条目无 ua → null */
    fun getUa(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), fid: String): String? =
        entry(store, fid)?.let { JsonOpt.optString(it, "ua").takeIf { ua -> ua.isNotBlank() } }

    /** 旧条目无 cookie → null */
    fun getCookie(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), fid: String): String? =
        entry(store, fid)?.let { JsonOpt.optString(it, "cookie").takeIf { c -> c.isNotBlank() } }

    fun putAll(
        store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME),
        map: Map<String, String>,
        uaByFid: Map<String, String> = emptyMap(),
        cookieByFid: Map<String, String> = emptyMap()
    ) {
        if (map.isEmpty()) return
        val expire = currentTimeMillis() + TTL_MS
        runCatching {
            map.forEach { (fid, url) ->
                if (fid.isNotBlank() && url.isNotBlank()) {
                    val json = buildJsonObject {
                        put("url", url)
                        put("expire", expire)
                        put("ua", uaByFid[fid].orEmpty())
                        put("cookie", cookieByFid[fid].orEmpty())
                    }
                    store.putString(fid, JsonOpt.compactText(json), commit = false)
                }
            }
            if (store.allKeys().size > MAX_ENTRIES) {
                val now = currentTimeMillis()
                store.allKeys().forEach { key ->
                    runCatching {
                        val o = JsonOpt.parseObject(store.getString(key, "")) ?: return@runCatching
                        if (JsonOpt.optLong(o, "expire", 0L) <= now) store.remove(key, commit = false)
                    }
                }
            }
        }
    }

    fun remove(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), fids: Collection<String>) {
        if (fids.isEmpty()) return
        runCatching { fids.forEach { store.remove(it, commit = false) } }
    }
}
