package com.tingbook.shared.storage

import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 设置存储：所有 Flow 由 `store.observe().map { ... }` 构造。
 * 默认 `observe()` 为 `flowOf(Unit)`；宿主为 "tingbook_settings" 注入 DataStore-backed
 * KeyValueStore 后自动获得 DataStore 级响应式语义，读取旧 `tingbook_settings.preferences_pb`。
 */
class SettingsStore(
    private val store: KeyValueStore = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
) {
    val webDavConfig: Flow<WebDavConfig> = store.observe().map {
        WebDavConfig(
            serverUrl = store.getString(SettingsKeys.SERVER_URL),
            username = store.getString(SettingsKeys.USERNAME),
            password = store.getString(SettingsKeys.PASSWORD),
            rootPath = store.getString(SettingsKeys.ROOT_PATH)
        )
    }

    val localRoot: Flow<String> = store.observe().map {
        store.getString(SettingsKeys.LOCAL_ROOT)
    }

    val skipSettings: Flow<SkipSettings> = store.observe().map {
        SkipSettings(
            introEnabled = store.getBoolean(SettingsKeys.INTRO_ENABLED, SettingsKeys.DEFAULT_INTRO_ENABLED),
            introSeconds = store.getInt(SettingsKeys.INTRO_SECONDS, SettingsKeys.DEFAULT_INTRO_SECONDS),
            outroEnabled = store.getBoolean(SettingsKeys.OUTRO_ENABLED, SettingsKeys.DEFAULT_OUTRO_ENABLED),
            outroSeconds = store.getInt(SettingsKeys.OUTRO_SECONDS, SettingsKeys.DEFAULT_OUTRO_SECONDS)
        )
    }

    val themeMode: Flow<String> = store.observe().map {
        store.getString(SettingsKeys.THEME_MODE, SettingsKeys.DEFAULT_THEME_MODE)
    }

    val colorPalette: Flow<String> = store.observe().map {
        store.getString(SettingsKeys.COLOR_PALETTE, SettingsKeys.DEFAULT_COLOR_PALETTE)
    }

    val audioFocus: Flow<Boolean> = store.observe().map {
        store.getBoolean(SettingsKeys.AUDIO_FOCUS, SettingsKeys.DEFAULT_AUDIO_FOCUS)
    }

    val durationPrefetchOnWifi: Flow<Boolean> = store.observe().map {
        store.getBoolean(
            SettingsKeys.DURATION_PREFETCH_ON_WIFI,
            SettingsKeys.DEFAULT_DURATION_PREFETCH_ON_WIFI
        )
    }

    val quarkCookie: Flow<String> = store.observe().map { store.getString(SettingsKeys.QUARK_COOKIE) }
    val quarkFid: Flow<String> = store.observe().map { store.getString(SettingsKeys.QUARK_FID) }
    val quarkFidName: Flow<String> = store.observe().map { store.getString(SettingsKeys.QUARK_FID_NAME) }
    val baiduCookie: Flow<String> = store.observe().map { store.getString(SettingsKeys.BAIDU_COOKIE) }
    val baiduPath: Flow<String> = store.observe().map { store.getString(SettingsKeys.BAIDU_PATH) }
    val baiduPathName: Flow<String> = store.observe().map { store.getString(SettingsKeys.BAIDU_PATH_NAME) }

    suspend fun saveWebDav(config: WebDavConfig) {
        store.putString(SettingsKeys.SERVER_URL, config.serverUrl)
        store.putString(SettingsKeys.USERNAME, config.username)
        store.putString(SettingsKeys.PASSWORD, config.password)
        store.putString(SettingsKeys.ROOT_PATH, config.rootPath)
    }

    suspend fun saveLocalRoot(path: String) {
        store.putString(SettingsKeys.LOCAL_ROOT, path)
    }

    suspend fun saveSkip(s: SkipSettings) {
        store.putBoolean(SettingsKeys.INTRO_ENABLED, s.introEnabled)
        store.putInt(SettingsKeys.INTRO_SECONDS, s.introSeconds)
        store.putBoolean(SettingsKeys.OUTRO_ENABLED, s.outroEnabled)
        store.putInt(SettingsKeys.OUTRO_SECONDS, s.outroSeconds)
    }

    suspend fun saveThemeMode(mode: String) {
        store.putString(SettingsKeys.THEME_MODE, mode)
    }

    suspend fun saveColorPalette(id: String) {
        store.putString(SettingsKeys.COLOR_PALETTE, id)
    }

    suspend fun saveAudioFocus(enabled: Boolean) {
        store.putBoolean(SettingsKeys.AUDIO_FOCUS, enabled)
    }

    suspend fun saveDurationPrefetchOnWifi(enabled: Boolean) {
        store.putBoolean(SettingsKeys.DURATION_PREFETCH_ON_WIFI, enabled)
    }

    suspend fun saveQuark(cookie: String) {
        store.putString(SettingsKeys.QUARK_COOKIE, cookie)
    }

    suspend fun saveQuarkDir(fid: String, name: String) {
        store.putString(SettingsKeys.QUARK_FID, fid)
        store.putString(SettingsKeys.QUARK_FID_NAME, name)
    }

    suspend fun clearQuark() {
        store.remove(SettingsKeys.QUARK_COOKIE)
        store.remove(SettingsKeys.QUARK_FID)
        store.remove(SettingsKeys.QUARK_FID_NAME)
    }

    suspend fun saveBaidu(cookie: String) {
        store.putString(SettingsKeys.BAIDU_COOKIE, cookie)
    }

    suspend fun saveBaiduDir(path: String, name: String) {
        store.putString(SettingsKeys.BAIDU_PATH, path)
        store.putString(SettingsKeys.BAIDU_PATH_NAME, name)
    }

    suspend fun clearBaidu() {
        store.remove(SettingsKeys.BAIDU_COOKIE)
        store.remove(SettingsKeys.BAIDU_PATH)
        store.remove(SettingsKeys.BAIDU_PATH_NAME)
    }
}
