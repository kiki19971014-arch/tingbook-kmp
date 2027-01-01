package com.tingbook.shared.playback.decision

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.remote.BaiduSource
import com.tingbook.shared.remote.QuarkSource
import com.tingbook.shared.remote.ResolveResult
import com.tingbook.shared.storage.BookSkipStore
import com.tingbook.shared.storage.BookSpeedStore
import com.tingbook.shared.storage.DownloadLinkCache
import com.tingbook.shared.storage.PlaybackCredentials
import com.tingbook.shared.storage.ProgressStore
import com.tingbook.shared.storage.SettingsKeys

/**
 * P2/P3 默认落地：平移 PlayerController.resolvePaths:1198-1264 的缓存与换链语义，
 * 持久化经 P3 ProgressStore / BookSkipStore / BookSpeedStore / DownloadLinkCache /
 * PlaybackCredentials，凭据经 PlatformBridge 动态读取。
 */
class SharedPlaybackServices(
    private val progressStore: KeyValueStore = PlatformBridge.keyValueStore(ProgressStore.STORE_NAME),
    private val skipStore: KeyValueStore = PlatformBridge.keyValueStore(BookSkipStore.STORE_NAME),
    private val speedStore: KeyValueStore = PlatformBridge.keyValueStore(BookSpeedStore.STORE_NAME),
    private val linkStore: KeyValueStore = PlatformBridge.keyValueStore(DownloadLinkCache.STORE_NAME),
    private val credentialStore: KeyValueStore = PlatformBridge.keyValueStore(PlaybackCredentials.STORE_NAME)
) : PlaybackServices {

    private val settingsStore: KeyValueStore
        get() = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)

    override suspend fun resolve(
        paths: List<String>,
        source: SourceType,
        cookie: String
    ): Result<ResolveResult> {
        if (paths.isEmpty() || cookie.isBlank()) {
            return Result.failure(IllegalStateException("登录状态为空"))
        }
        val urls = mutableMapOf<String, String>()
        val uaByFid = mutableMapOf<String, String>()
        val cookieByFid = mutableMapOf<String, String>()
        val pending = mutableListOf<String>()

        paths.forEach { path ->
            val key = DownloadLinkCache.keyFor(source, path)
            val cached = runCatching { DownloadLinkCache.get(linkStore, key) }.getOrNull()
            val cachedUa = runCatching { DownloadLinkCache.getUa(linkStore, key) }.getOrNull()
            val cachedCookie = runCatching { DownloadLinkCache.getCookie(linkStore, key) }.getOrNull()
            // v5.26/27：夸克缓存命中但缺取链 UA/Cookie 快照一律判不可靠，删缓存重换；
            // 百度 UA 固定、签名随 dlink，仅空 url 进 pending。
            val unreliable = source == SourceType.QUARK &&
                (cachedUa.isNullOrBlank() || cachedCookie.isNullOrBlank())
            if (cached.isNullOrBlank() || unreliable) {
                if (unreliable) {
                    runCatching { DownloadLinkCache.remove(linkStore, listOf(key)) }
                }
                pending.add(path)
            } else {
                urls[path] = cached
                cachedUa?.let { uaByFid[path] = it }
                cachedCookie?.let { cookieByFid[path] = it }
            }
        }
        if (pending.isEmpty()) {
            return Result.success(ResolveResult(urls, emptySet(), "", uaByFid, cookieByFid))
        }

        val rr: ResolveResult = when (source) {
            SourceType.BAIDU -> {
                val result = runCatching { BaiduSource(cookie).downloadUrls(pending) }
                    .getOrNull()?.getOrNull() ?: ResolveResult(reason = "网络请求失败")
                logDiagnostics("百度换链", "请求${pending.size} 成功${result.urls.size} reason=${result.reason}")
                result
            }
            else -> {
                val result = runCatching {
                    QuarkSource(cookie) { updated -> onQuarkCookieUpdated(updated) }
                        .downloadUrls(pending)
                }.getOrNull()?.getOrNull() ?: ResolveResult(reason = "网络请求失败")
                logDiagnostics("夸克换链", "请求${pending.size} 成功${result.urls.size} reason=${result.reason}")
                result
            }
        }
        if (rr.urls.isNotEmpty()) {
            urls.putAll(rr.urls)
            uaByFid.putAll(rr.uaByFid)
            cookieByFid.putAll(rr.cookieByFid)
            runCatching {
                DownloadLinkCache.putAll(
                    linkStore,
                    rr.urls.mapKeys { (k, _) -> DownloadLinkCache.keyFor(source, k) },
                    rr.uaByFid.mapKeys { (k, _) -> DownloadLinkCache.keyFor(source, k) },
                    rr.cookieByFid.mapKeys { (k, _) -> DownloadLinkCache.keyFor(source, k) }
                )
            }
        }
        return Result.success(ResolveResult(urls, rr.limitedFids, rr.reason, uaByFid, cookieByFid))
    }

    override fun persistTrackPosition(trackId: String, positionMs: Long) {
        runCatching { ProgressStore.saveTrack(progressStore, trackId, positionMs) }
    }

    override fun persistBookProgress(progress: ListenProgress) {
        runCatching { ProgressStore.save(progressStore, progress) }
    }

    override fun markCompleted(trackId: String) {
        runCatching { ProgressStore.saveCompleted(progressStore, trackId) }
    }

    override fun clearCompleted(trackIds: List<String>) {
        runCatching { ProgressStore.clearCompleted(progressStore, trackIds) }
    }

    override fun clearBookProgress(bookId: String, trackIds: List<String>) {
        runCatching {
            ProgressStore.clear(progressStore, bookId)
            if (trackIds.isNotEmpty()) ProgressStore.clearTracks(progressStore, trackIds)
        }
    }

    override fun clearLinkCache(keys: List<String>) {
        if (keys.isEmpty()) return
        runCatching { DownloadLinkCache.remove(linkStore, keys) }
    }

    /** 300MB 缓存止损在宿主引擎层实现（AudioCacheCleaner / iOS 沙盒策略），此处保持钩子 */
    override fun trimCacheOnEpisodeCompleted() = Unit

    override fun logDiagnostics(tag: String, message: String) {
        runCatching { PlatformBridge.logPlaybackDiagnostics(tag, message) }
    }

    override fun globalSkip(): SkipSettings = runCatching {
        SkipSettings(
            introEnabled = settingsStore.getBoolean(SettingsKeys.INTRO_ENABLED, SettingsKeys.DEFAULT_INTRO_ENABLED),
            introSeconds = settingsStore.getInt(SettingsKeys.INTRO_SECONDS, SettingsKeys.DEFAULT_INTRO_SECONDS),
            outroEnabled = settingsStore.getBoolean(SettingsKeys.OUTRO_ENABLED, SettingsKeys.DEFAULT_OUTRO_ENABLED),
            outroSeconds = settingsStore.getInt(SettingsKeys.OUTRO_SECONDS, SettingsKeys.DEFAULT_OUTRO_SECONDS)
        )
    }.getOrDefault(SkipSettings())

    override fun persistGlobalSkip(settings: SkipSettings) {
        runCatching {
            settingsStore.putBoolean(SettingsKeys.INTRO_ENABLED, settings.introEnabled)
            settingsStore.putInt(SettingsKeys.INTRO_SECONDS, settings.introSeconds)
            settingsStore.putBoolean(SettingsKeys.OUTRO_ENABLED, settings.outroEnabled)
            settingsStore.putInt(SettingsKeys.OUTRO_SECONDS, settings.outroSeconds)
        }
    }

    override fun bookSkip(bookId: String): SkipSettings? =
        runCatching { BookSkipStore.load(skipStore, bookId) }.getOrNull()

    override fun persistBookSkipOverride(bookId: String, settings: SkipSettings?) {
        if (bookId.isBlank()) return
        runCatching {
            if (settings == null) BookSkipStore.clear(skipStore, bookId)
            else BookSkipStore.save(skipStore, bookId, settings)
        }
    }

    override fun speedFor(bookId: String): Float =
        runCatching { BookSpeedStore.effective(speedStore, bookId) }.getOrDefault(1f)

    override fun persistBookSpeed(bookId: String, speed: Float) {
        runCatching {
            if (bookId.isBlank()) BookSpeedStore.saveGlobal(speedStore, speed)
            else BookSpeedStore.save(speedStore, bookId, speed)
        }
    }

    override fun persistGlobalSpeed(speed: Float) {
        runCatching { BookSpeedStore.saveGlobal(speedStore, speed) }
    }

    /** 镜像优先；空白时回退 P2 Provider，避免进程重建后内存态为空 */
    override fun cookieFor(source: SourceType?): String {
        val mirrored = runCatching { PlaybackCredentials.load(credentialStore) }.getOrDefault(PlaybackCredentials.Cred())
        val fromMirror = when (source) {
            SourceType.BAIDU -> mirrored.baiduCookie
            SourceType.QUARK -> mirrored.quarkCookie
            else -> ""
        }
        if (fromMirror.isNotBlank()) return fromMirror
        val provider = runCatching { PlatformBridge.credentialsProvider().current() }.getOrNull()
        return when (source) {
            SourceType.BAIDU -> provider?.baiduCookie.orEmpty()
            SourceType.QUARK -> provider?.quarkCookie.orEmpty()
            else -> ""
        }
    }

    override fun onQuarkCookieUpdated(cookie: String) {
        // 仅镜像 commit + 宿主补写；不调用 P2 Provider.updateQuarkCookie，避免与回调递归
        runCatching { PlaybackCredentials.updateQuarkCookie(credentialStore, cookie) }
    }

    override fun persistAudioFocus(enabled: Boolean) {
        runCatching { settingsStore.putBoolean(SettingsKeys.AUDIO_FOCUS, enabled) }
    }
}
