package com.tingbook.shared

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.model.TrackPlayState
import com.tingbook.shared.playback.decision.EngineSink
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.playback.decision.PlaybackServices
import com.tingbook.shared.remote.ResolveResult

/** P4 回归夹具：章节列表、占位化、Fake EngineSink 与 Fake Services */
object P4RegressionFixtures {

    fun track(
        id: String = "t1",
        index: Int = 0,
        source: SourceType = SourceType.LOCAL,
        path: String = id,
        bookId: String = "book1",
        durationMs: Long = 600_000L
    ): Track = Track(
        id = id,
        title = "第${index + 1}集",
        bookId = bookId,
        bookTitle = "测试书",
        source = source,
        path = path,
        index = index,
        durationMs = durationMs
    )

    fun localTracks(count: Int, bookId: String = "book1"): List<Track> =
        (0 until count).map { index -> track("t$index", index, SourceType.LOCAL, "local/$index", bookId) }

    fun netDiskTracks(source: SourceType, count: Int, bookId: String = "book1"): List<Track> =
        (0 until count).map { index -> track("f$index", index, source, "f$index", bookId) }

    /** 生成已经占位化的远程网盘列表（仅窗口外或首轮未换链时存在） */
    fun placeholderTracks(
        source: SourceType,
        count: Int,
        resolvedCount: Int = 0,
        bookId: String = "book1"
    ): List<Track> =
        netDiskTracks(source, count, bookId).mapIndexed { index, t ->
            if (index < resolvedCount) t.copy(path = "https://dl.test/${t.path}")
            else t.copy(path = PlaybackRules.placeholderFor(t.path))
        }

    val DEFAULT_SKIP = SkipSettings(true, 45, true, 30)
    val NO_SKIP = SkipSettings(false, 45, false, 30)

    fun completedState(
        tracks: List<Track>,
        currentIndex: Int,
        completedPositions: Map<String, Long>
    ): com.tingbook.shared.playback.decision.PlaybackState {
        val positions = completedPositions.mapValues { it.value }
        val states = completedPositions.mapValues { (_, pos) -> TrackPlayState(pos, completed = true) }
        return com.tingbook.shared.playback.decision.PlaybackState(
            playlist = tracks,
            currentIndex = currentIndex,
            currentTrack = tracks.getOrNull(currentIndex),
            trackPositions = positions,
            trackStates = states,
            globalSkip = DEFAULT_SKIP
        )
    }
}

/** 记录所有引擎命令的 Fake EngineSink，零平台类型 */
class FakeEngineSink : EngineSink {
    val events = mutableListOf<String>()

    override fun loadPlaylist(command: PlaybackCommand.LoadPlaylist) {
        events += "load:${command.startIndex}:${command.resumeMs}:${command.keepPlaying}"
    }

    override fun seekTo(command: PlaybackCommand.SeekTo) {
        events += "seek:${command.index}:${command.positionMs}:${command.keepPlaying}"
    }

    override fun replaceItems(command: PlaybackCommand.ReplaceItems) {
        events += "replace:${command.indices.joinToString(",")}"
    }

    override fun pause(reason: PlaybackCommand.PauseReason) {
        events += "pause:$reason"
    }

    override fun play() {
        events += "play"
    }

    override fun setSpeed(speed: Float) {
        events += "speed:$speed"
    }

    override fun setAudioFocus(enabled: Boolean) {
        events += "focus:$enabled"
    }

    override fun clearError() {
        events += "clearError"
    }

    override fun onError(message: String) {
        events += "error:$message"
    }
}

/** 可控 Fake PlaybackServices：记录持久化与配置，换链逻辑由测试注入 */
class FakePlaybackServices(
    var resolveHandler: suspend (List<String>, SourceType, String) -> Result<ResolveResult> =
        { paths, _, _ -> Result.success(ResolveResult(paths.associateWith { "https://dl.test/$it" })) }
) : PlaybackServices {
    val positions = mutableMapOf<String, Long>()
    val bookProgress = mutableMapOf<String, ListenProgress>()
    val completed = mutableSetOf<String>()
    val clearedCompleted = mutableListOf<String>()
    val clearedLinkCache = mutableListOf<String>()
    val clearedBookProgress = mutableListOf<Pair<String, List<String>>>()
    val speeds = mutableMapOf<String, Float>()
    val globalSpeeds = mutableListOf<Float>()
    val audioFocus = mutableListOf<Boolean>()
    val globalSkipWrites = mutableListOf<SkipSettings>()
    val bookSkipWrites = mutableListOf<Pair<String, SkipSettings?>>()
    val quarkCookieUpdates = mutableListOf<String>()
    val diagnostics = mutableListOf<Pair<String, String>>()
    var trimCount = 0
    var skip: SkipSettings = P4RegressionFixtures.DEFAULT_SKIP
    var bookSkip: SkipSettings? = null
    var speed: Float = 1f
    var cookie: String = "cookie=valid"

    override suspend fun resolve(paths: List<String>, source: SourceType, cookie: String): Result<ResolveResult> =
        resolveHandler(paths, source, cookie)

    override fun persistTrackPosition(trackId: String, positionMs: Long) {
        positions[trackId] = positionMs
    }

    override fun persistBookProgress(progress: ListenProgress) {
        bookProgress[progress.bookId] = progress
    }

    override fun markCompleted(trackId: String) {
        completed += trackId
    }

    override fun clearCompleted(trackIds: List<String>) {
        clearedCompleted += trackIds
    }

    override fun clearBookProgress(bookId: String, trackIds: List<String>) {
        clearedBookProgress += bookId to trackIds
    }

    override fun clearLinkCache(keys: List<String>) {
        clearedLinkCache += keys
    }

    override fun trimCacheOnEpisodeCompleted() {
        trimCount++
    }

    override fun logDiagnostics(tag: String, message: String) {
        diagnostics += tag to message
    }

    override fun globalSkip(): SkipSettings = skip
    override fun bookSkip(bookId: String): SkipSettings? = bookSkip
    override fun speedFor(bookId: String): Float = speed
    override fun cookieFor(source: SourceType?): String = cookie
    override fun onQuarkCookieUpdated(cookie: String) {
        quarkCookieUpdates += cookie
    }

    override fun persistBookSpeed(bookId: String, speed: Float) {
        speeds[bookId] = speed
    }

    override fun persistGlobalSpeed(speed: Float) {
        globalSpeeds += speed
    }

    override fun persistAudioFocus(enabled: Boolean) {
        audioFocus += enabled
    }

    override fun persistGlobalSkip(settings: SkipSettings) {
        globalSkipWrites += settings
    }

    override fun persistBookSkipOverride(bookId: String, settings: SkipSettings?) {
        bookSkipWrites += bookId to settings
    }
}
