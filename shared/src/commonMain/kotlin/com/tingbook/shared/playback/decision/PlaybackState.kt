package com.tingbook.shared.playback.decision

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.model.TrackPlayState

/** 定时关闭模式（平移自 PlayerController.SleepMode） */
enum class SleepMode { OFF, EPISODES, MINUTES, CURRENT_EPISODE }

/**
 * 播放决策状态：纯数据，不含任何平台/引擎引用。
 * 时间来源一律由事件 nowMs 传入，progress/timer 非确定性留在协调器与宿主。
 */
data class PlaybackState(
    val playlist: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val currentTrack: Track? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    /** trackId -> positionMs（权威按集进度） */
    val trackPositions: Map<String, Long> = emptyMap(),
    /** UI 镜像：completed 优先于 trackPositions 决定续播 */
    val trackStates: Map<String, TrackPlayState> = emptyMap(),
    val progressMap: Map<String, ListenProgress> = emptyMap(),
    val lastPersistMs: Long = 0L,
    val introSkipped: Boolean = false,
    val outroTriggered: Boolean = false,
    /** >0 期间禁止写进度（等待引擎 seek 到恢复点） */
    val pendingResumeMs: Long = 0L,
    val suppressResumeTrackId: String? = null,
    val error: String? = null,
    val loading: Boolean = false,
    val speed: Float = 1f,
    val globalSkip: SkipSettings = SkipSettings(),
    val bookSkipOverride: SkipSettings? = null,
    val currentBookId: String = "",
    val audioFocusEnabled: Boolean = true,

    // —— 远程网盘占位与补链队列（v5.25） ——
    /** 原始 path 列表，供 RetryResolve 使用（不带 https://tingbook.invalid/ 前缀） */
    val lastQuarkTracks: List<Track> = emptyList(),
    val lastQuarkIndex: Int = 0,
    val lastRemoteSource: SourceType = SourceType.QUARK,
    val resolvingWindow: Boolean = false,
    val pendingResolveCenter: Int? = null,
    val pendingJumpIndex: Int? = null,
    val resumeAfterPlaceholderResolve: Boolean = false,

    // —— 定时关闭 ——
    val sleepMode: SleepMode = SleepMode.OFF,
    val sleepEpisodesLeft: Int = 0,
    val sleepEndAtMs: Long = 0L,
    val sleepRemainingMs: Long = 0L,

    // —— 异步任务代次守卫（v5.50，不持久化） ——
    val playGeneration: Int = 0,
    val trackGeneration: Int = 0
) {
    val currentPlaylistTrack: Track? get() = playlist.getOrNull(currentIndex)
}
