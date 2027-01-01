package com.tingbook.shared.storage

import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.WebDavAuth
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge

/**
 * 播放凭证的同步镜像（4 键全部 commit=true）。
 * 仅管镜像 + onDataStoreSync 回调，不引入 androidx.datastore，
 * 也不调用 P2 Provider.updateQuarkCookie，避免与 QuarkSource.onCookieUpdated 回调递归。
 */
object PlaybackCredentials {
    const val STORE_NAME = "tingbook_playback_credentials"
    const val K_COOKIE = "quark_cookie"
    const val K_USER = "webdav_user"
    const val K_PASS = "webdav_pass"
    const val K_BAIDU_COOKIE = "baidu_cookie"

    data class Cred(
        val quarkCookie: String = "",
        val webDavUser: String = "",
        val webDavPass: String = "",
        val baiduCookie: String = ""
    )

    fun load(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME)): Cred = Cred(
        quarkCookie = runCatching { store.getString(K_COOKIE) }.getOrDefault(""),
        webDavUser = runCatching { store.getString(K_USER) }.getOrDefault(""),
        webDavPass = runCatching { store.getString(K_PASS) }.getOrDefault(""),
        baiduCookie = runCatching { store.getString(K_BAIDU_COOKIE) }.getOrDefault("")
    )

    /** commit=true，保证后续启动立刻读到 */
    fun save(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), cred: Cred) {
        runCatching {
            store.putString(K_COOKIE, cred.quarkCookie, commit = true)
            store.putString(K_USER, cred.webDavUser, commit = true)
            store.putString(K_PASS, cred.webDavPass, commit = true)
            store.putString(K_BAIDU_COOKIE, cred.baiduCookie, commit = true)
        }
    }

    fun saveQuarkCookie(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), cookie: String) {
        save(store, load(store).copy(quarkCookie = cookie))
    }

    fun saveBaiduCookie(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME), cookie: String) {
        save(store, load(store).copy(baiduCookie = cookie))
    }

    /** 双写语义：镜像 commit + 回调宿主补写 DataStore */
    fun updateQuarkCookie(
        store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME),
        cookie: String,
        onDataStoreSync: (String) -> Unit = {}
    ) {
        saveQuarkCookie(store, cookie)
        runCatching { onDataStoreSync(cookie) }
    }

    /** 镜像优先；镜像为空时由 fallback（宿主阻塞读 DataStore）补齐并写镜像 */
    fun restore(
        store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME),
        fallback: () -> Cred = { Cred() }
    ): Cred {
        val cached = load(store)
        val cred = if (
            cached.quarkCookie.isNotBlank() || cached.webDavUser.isNotBlank() ||
            cached.baiduCookie.isNotBlank()
        ) {
            cached
        } else {
            runCatching { fallback() }.getOrDefault(cached)
        }
        save(store, cred)
        return cred
    }

    /** 纯映射：镜像 Cred → P2 RemoteCredentials，供 AndroidBridge.bindHost 动态读取 */
    fun toRemoteCredentials(cred: Cred): RemoteCredentials = RemoteCredentials(
        quarkCookie = cred.quarkCookie,
        baiduCookie = cred.baiduCookie,
        webDavAuth = cred.webDavUser.takeIf { it.isNotBlank() }
            ?.let { WebDavAuth(it, cred.webDavPass) }
    )
}
