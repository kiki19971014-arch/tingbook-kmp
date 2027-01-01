package com.tingbook.shared.playback.decision

import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.Track
import com.tingbook.shared.remote.ResolveResult

/**
 * 播放事件契约：不含任何 Media3 / VLCKit 类型，尤其不含 transition reason
 * （Media3/VLC 两套常量都含 0，v5.25 切集跳过根因即由此而起）。
 */
sealed interface PlaybackEvent {
    data class PlayBook(
        val tracks: List<Track>,
        val startIndex: Int = 0,
        val startFromProgress: Boolean = false,
        /** 仅手动点选章节入口为 true */
        val manualPick: Boolean = false
    ) : PlaybackEvent

    data class EnginePlayingChanged(val isPlaying: Boolean) : PlaybackEvent
    data class EngineReady(val positionMs: Long, val durationMs: Long) : PlaybackEvent
    /** 400ms 轮询：统一驱动 autoSkip、进度限频落盘与 sleep 倒计时 */
    data class PositionTick(val positionMs: Long, val durationMs: Long, val nowMs: Long) : PlaybackEvent
    /** 目标集变化；无 transition reason */
    data class MediaItemTransition(val newIndex: Int) : PlaybackEvent
    /** 自然播完切下一集（仅 AUTO_TRANSITION）→ 标旧集已完成 */
    data class AutoAdvanced(val oldIndex: Int, val oldPositionMs: Long) : PlaybackEvent
    /** 手动切集导致的 discontinuity → 仅存档旧集位置，不标完成 */
    data class ManualSwitch(val oldIndex: Int, val oldPositionMs: Long) : PlaybackEvent
    /** 最后一集 STATE_ENDED / VLC EndReached */
    data class EngineCompleted(val index: Int) : PlaybackEvent
    data class EngineError(val message: String, val isPlaceholderNetworkFailure: Boolean = false) : PlaybackEvent

    data object Next : PlaybackEvent
    data object Previous : PlaybackEvent
    data class SeekTo(val ms: Long) : PlaybackEvent
    data object ReplayCurrent : PlaybackEvent
    data class SeekToIndex(val index: Int) : PlaybackEvent
    data object TogglePlay : PlaybackEvent
    data object PauseActive : PlaybackEvent
    data object ClearError : PlaybackEvent
    data object FlushProgress : PlaybackEvent
    data object RetryResolve : PlaybackEvent
    data class RestartBook(val tracks: List<Track>) : PlaybackEvent
    data class ClearBookProgress(val bookId: String, val trackIds: List<String> = emptyList()) : PlaybackEvent

    data class SetSpeed(val speed: Float) : PlaybackEvent
    data class SetAudioFocus(val enabled: Boolean) : PlaybackEvent
    data class UpdateGlobalSkip(val settings: SkipSettings) : PlaybackEvent
    data class UpdateBookSkipOverride(val settings: SkipSettings?) : PlaybackEvent
    data object SkipIntro : PlaybackEvent
    data object SkipOutro : PlaybackEvent

    data class SetSleepEpisodes(val n: Int) : PlaybackEvent
    data class SetSleepMinutes(val minutes: Int, val nowMs: Long) : PlaybackEvent
    data object SetSleepCurrentEpisode : PlaybackEvent
    data object CancelSleep : PlaybackEvent

    // —— 异步补链结果（由 Coordinator 携带代次回灌） ——
    data class ResolveWindowStarted(
        val center: Int,
        val playGeneration: Int,
        val trackGeneration: Int
    ) : PlaybackEvent

    data class ResolveWindowSucceeded(
        val playGeneration: Int,
        val trackGeneration: Int,
        val resolvedTracks: List<Track>,
        val resolvedIndices: List<Int>
    ) : PlaybackEvent

    data class ResolveWindowFailed(
        val playGeneration: Int,
        val trackGeneration: Int,
        val reason: String,
        val limitedFids: Set<String>
    ) : PlaybackEvent

    data class ResolveJumpSucceeded(
        val playGeneration: Int,
        val trackGeneration: Int,
        val index: Int,
        val resolvedTracks: List<Track>,
        val resolvedIndices: List<Int>,
        val result: ResolveResult
    ) : PlaybackEvent

    data class ResolveJumpFailed(
        val playGeneration: Int,
        val trackGeneration: Int,
        val reason: String,
        val limitedFids: Set<String>
    ) : PlaybackEvent

    /** 一轮补链结束；state 先清 resolvingWindow 再 drain（防递归） */
    data class ResolveFinished(val playGeneration: Int, val trackGeneration: Int) : PlaybackEvent
}
