package com.tingbook.shared.playback.decision

import com.tingbook.shared.domain.SkipRules
import com.tingbook.shared.domain.pickResumeMs
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track

/** 播放纯规则集合：逐字对应 Android PlayerController / AppState 现网常量与判定 */
object PlaybackRules {
    const val INVALID_URL_PREFIX = "https://tingbook.invalid/"
    const val WINDOW_BEFORE = 2
    /** v5.25：6 → 10 */
    const val WINDOW_AFTER = 10
    const val PERSIST_THROTTLE_MS = 3_000L
    const val TRACK_DELTA_MS = 2_000L
    const val RESUME_SEEK_TOLERANCE_MS = 1_500L

    fun effectiveSkip(state: PlaybackState): SkipSettings =
        SkipRules.effective(state.globalSkip, state.bookSkipOverride)

    /** 所有续播入口的唯一位置来源：completed → 0 且不写 pendingResumeMs */
    fun resumeMsFor(trackId: String, state: PlaybackState): Long =
        pickResumeMs(trackId, state.trackPositions, state.trackStates)

    fun isPlaceholder(track: Track?): Boolean =
        track != null && track.path.startsWith(INVALID_URL_PREFIX)

    fun isRemoteNetDisk(source: SourceType?): Boolean =
        source == SourceType.QUARK || source == SourceType.BAIDU

    fun netDiskLabel(source: SourceType?): String =
        if (source == SourceType.BAIDU) "百度网盘" else "夸克"

    fun windowRange(center: Int, lastIndex: Int): IntRange =
        (center - WINDOW_BEFORE).coerceAtLeast(0)..(center + WINDOW_AFTER).coerceAtMost(lastIndex)

    fun stripPlaceholder(path: String): String = path.removePrefix(INVALID_URL_PREFIX)

    fun placeholderFor(path: String): String = INVALID_URL_PREFIX + path

    fun sanitizeSpeed(speed: Float): Float =
        if (speed.isFinite() && speed > 0f) speed.coerceIn(0.5f, 3.0f) else 1f

    /**
     * 片头钳制：尊重 introEnabled 且 duration>0；上限不能越过本集时长。
     * v5.49：关掉跳过片头时仍会把进度钉在片头末尾的问题由此修复。
     */
    fun clampIntroPosition(pos: Long, durationMs: Long, skip: SkipSettings): Long {
        if (!skip.introEnabled || skip.introSeconds <= 0 || durationMs <= 0L) return pos
        val introLimit = minOf(skip.introSeconds * 1000L, durationMs)
        return if (introLimit > 0L && pos > 0L && pos < introLimit) introLimit else pos
    }

    fun resolveErrorMessage(reason: String, limitedFids: Set<String>, source: SourceType?): String {
        if (source == SourceType.QUARK && limitedFids.isNotEmpty()) {
            return "夸克未识别到登录态(code 23018)，请重新登录夸克或点重试换链"
        }
        val detail = reason.takeIf { it.isNotBlank() }?.let { "（$it）" }.orEmpty()
        return "当前集无法获取播放地址$detail，请重新登录${netDiskLabel(source)}或点重试换链"
    }

    fun shouldStopAfterCurrentEpisode(state: PlaybackState): Boolean =
        state.sleepMode == SleepMode.CURRENT_EPISODE

    fun sleepStopsOnSwitch(state: PlaybackState): Boolean =
        shouldStopAfterCurrentEpisode(state) ||
            (state.sleepMode == SleepMode.EPISODES && state.sleepEpisodesLeft <= 1)
}
