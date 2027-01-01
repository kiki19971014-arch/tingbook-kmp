package com.tingbook.shared.storage

/** 与 Android DataStore `tingbook_settings.preferences_pb` 逐字一致的 19 个 key 与 8 个默认值 */
object SettingsKeys {
    const val STORE_NAME = "tingbook_settings"
    const val SERVER_URL = "server_url"
    const val USERNAME = "username"
    const val PASSWORD = "password"
    const val ROOT_PATH = "root_path"
    const val LOCAL_ROOT = "local_root"
    const val INTRO_ENABLED = "intro_enabled"
    const val INTRO_SECONDS = "intro_seconds"
    const val OUTRO_ENABLED = "outro_enabled"
    const val OUTRO_SECONDS = "outro_seconds"
    const val QUARK_COOKIE = "quark_cookie"
    const val QUARK_FID = "quark_fid"
    const val QUARK_FID_NAME = "quark_fid_name"
    const val BAIDU_COOKIE = "baidu_cookie"
    const val BAIDU_PATH = "baidu_path"
    const val BAIDU_PATH_NAME = "baidu_path_name"
    const val THEME_MODE = "theme_mode"
    const val COLOR_PALETTE = "color_palette"
    const val AUDIO_FOCUS = "audio_focus"
    const val DURATION_PREFETCH_ON_WIFI = "duration_prefetch_on_wifi"

    const val DEFAULT_THEME_MODE = "system"
    const val DEFAULT_COLOR_PALETTE = "classic"
    const val DEFAULT_INTRO_ENABLED = true
    const val DEFAULT_INTRO_SECONDS = 45
    const val DEFAULT_OUTRO_ENABLED = true
    const val DEFAULT_OUTRO_SECONDS = 30
    const val DEFAULT_AUDIO_FOCUS = true
    const val DEFAULT_DURATION_PREFETCH_ON_WIFI = true
}
