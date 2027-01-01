package com.tingbook.shared.playback.decision

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.remote.ResolveResult

/** 异步换链入口（由 PlaybackCoordinator 在 scope 中挂起调用） */
interface LinkResolver {
    suspend fun resolve(paths: List<String>, source: SourceType, cookie: String): Result<ResolveResult>
}

/**
 * 协调器依赖的跨平台服务集合；额外的配置持久化方法带默认空实现以保持接口向后兼容，
 * SharedPlaybackServices 以 P3 存储落地。
 */
interface PlaybackServices : LinkResolver {
    fun persistTrackPosition(trackId: String, positionMs: Long)
    fun persistBookProgress(progress: ListenProgress)
    fun markCompleted(trackId: String)
    fun clearCompleted(trackIds: List<String>)
    fun clearLinkCache(keys: List<String>)
    fun trimCacheOnEpisodeCompleted()
    fun logDiagnostics(tag: String, message: String)
    fun globalSkip(): SkipSettings
    fun bookSkip(bookId: String): SkipSettings?
    fun speedFor(bookId: String): Float
    fun cookieFor(source: SourceType?): String
    fun onQuarkCookieUpdated(cookie: String)

    /** Q4：300MB 缓存止损由宿主实现，commonMain 仅表达钩子（iOS 可为 no-op） */
    fun clearBookProgress(bookId: String, trackIds: List<String>) = Unit
    fun persistBookSpeed(bookId: String, speed: Float) = Unit
    fun persistGlobalSpeed(speed: Float) = Unit
    fun persistAudioFocus(enabled: Boolean) = Unit
    fun persistGlobalSkip(settings: SkipSettings) = Unit
    fun persistBookSkipOverride(bookId: String, settings: SkipSettings?) = Unit
}
