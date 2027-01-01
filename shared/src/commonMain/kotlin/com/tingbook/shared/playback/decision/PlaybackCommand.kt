package com.tingbook.shared.playback.decision

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.Track

/** 纯副作用描述：由 PlaybackCoordinator 分派给 EngineSink / PlaybackServices */
sealed interface PlaybackCommand {
    enum class PauseReason { PLACEHOLDER_GUARD, SLEEP_STOP, RESOLVE_FAILED, USER, ENGINE }

    data class LoadPlaylist(
        val tracks: List<Track>,
        val startIndex: Int,
        val resumeMs: Long,
        val keepPlaying: Boolean
    ) : PlaybackCommand

    data class SeekTo(val index: Int?, val positionMs: Long, val keepPlaying: Boolean) : PlaybackCommand
    data class ReplaceItems(val indices: List<Int>, val tracks: List<Track>) : PlaybackCommand
    data class Pause(val reason: PauseReason) : PlaybackCommand
    data object Play : PlaybackCommand
    data class SetSpeed(val speed: Float) : PlaybackCommand
    data class SetAudioFocus(val enabled: Boolean) : PlaybackCommand
    data class EmitError(val message: String) : PlaybackCommand
    data object ClearError : PlaybackCommand

    data class PersistTrackPosition(val trackId: String, val positionMs: Long) : PlaybackCommand
    data class PersistBookProgress(val progress: ListenProgress) : PlaybackCommand
    data class MarkCompleted(val trackId: String) : PlaybackCommand
    data class ClearCompleted(val trackIds: List<String>) : PlaybackCommand
    data class ClearLinkCache(val keys: List<String>) : PlaybackCommand
    data object TrimCacheOnEpisodeCompleted : PlaybackCommand
    data class LogDiagnostics(val tag: String, val message: String) : PlaybackCommand

    data class RequestResolveWindow(
        val center: Int,
        val playGeneration: Int,
        val trackGeneration: Int,
        /** 首轮 PlayBook 的窗口全量解析；false 时仅解析窗口内占位项 */
        val initial: Boolean = false
    ) : PlaybackCommand

    data class RequestResolveAndJump(
        val index: Int,
        val playGeneration: Int,
        val trackGeneration: Int
    ) : PlaybackCommand
}
