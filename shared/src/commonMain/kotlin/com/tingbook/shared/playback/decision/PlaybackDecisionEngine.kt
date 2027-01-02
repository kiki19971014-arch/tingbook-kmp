package com.tingbook.shared.playback.decision

import com.tingbook.shared.domain.SkipRules
import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.Track
import com.tingbook.shared.model.TrackPlayState
import com.tingbook.shared.storage.DownloadLinkCache
import kotlin.math.abs

/**
 * 播放决策纯归约引擎：(State, Event) → (State, List<Command>)。
 * 零 I/O、零协程、零平台类型、零系统时钟；时间一律由事件 nowMs 传入。
 * 所有副作用的意图以 [PlaybackCommand] 表达，由 PlaybackCoordinator 执行。
 */
class PlaybackDecisionEngine(initialState: PlaybackState = PlaybackState()) {

    val state: PlaybackState get() = current
    private var current: PlaybackState = initialState

    fun submit(event: PlaybackEvent): List<PlaybackCommand> {
        val (next, commands) = reduce(current, event)
        current = next
        return commands
    }

    companion object {

        /** 纯归约入口，可对任意状态/事件独立单测 */
        fun reduce(
            state: PlaybackState,
            event: PlaybackEvent
        ): Pair<PlaybackState, List<PlaybackCommand>> {
            val ctx = Ctx(state)
            when (event) {
                is PlaybackEvent.PlayBook -> ctx.playBook(
                    event.tracks, event.startIndex, event.startFromProgress, event.manualPick,
                    persistPrevious = true
                )
                is PlaybackEvent.RestartBook -> {
                    ctx.clearBookData(event.tracks.firstOrNull()?.bookId.orEmpty(), event.tracks.map { it.id })
                    ctx.playBook(event.tracks, 0, startFromProgress = false, manualPick = false, persistPrevious = false)
                }
                is PlaybackEvent.ClearBookProgress -> ctx.clearBookData(event.bookId, event.trackIds)

                is PlaybackEvent.EnginePlayingChanged -> {
                    ctx.state = ctx.state.copy(isPlaying = event.isPlaying)
                    if (!event.isPlaying) ctx.persistAt(ctx.state.currentIndex, ctx.state.positionMs, 0L, force = true)
                }
                is PlaybackEvent.EngineReady -> {
                    ctx.state = ctx.state.copy(positionMs = event.positionMs, durationMs = event.durationMs.coerceAtLeast(0L))
                    ctx.applyPendingResume(event.positionMs, ctx.state.durationMs)
                }
                is PlaybackEvent.PositionTick -> ctx.positionTick(event)

                is PlaybackEvent.MediaItemTransition -> ctx.mediaItemTransition(event.newIndex)
                is PlaybackEvent.AutoAdvanced -> {
                    ctx.persistAt(event.oldIndex, event.oldPositionMs, 0L, force = true)
                    val t = ctx.state.playlist.getOrNull(event.oldIndex)
                    if (t != null) ctx.markCompleted(t.id)
                    ctx.state = ctx.state.copy(introSkipped = false, outroTriggered = false)
                }
                is PlaybackEvent.ManualSwitch -> {
                    ctx.persistAt(event.oldIndex, event.oldPositionMs, 0L, force = true)
                }
                is PlaybackEvent.EngineCompleted -> {
                    ctx.persistAt(event.index, ctx.state.positionMs, 0L, force = true)
                    val t = ctx.state.playlist.getOrNull(event.index)
                    if (t != null) ctx.markCompleted(t.id)
                    ctx.state = ctx.state.copy(outroTriggered = false)
                    if (ctx.state.sleepMode == SleepMode.CURRENT_EPISODE) ctx.consumeSleepStopOnSwitch()
                }
                is PlaybackEvent.EngineError -> ctx.engineError(event)

                PlaybackEvent.Next -> ctx.switchByDelta(+1, markOnOutro = true)
                PlaybackEvent.Previous -> ctx.switchByDelta(-1, markOnOutro = false)
                is PlaybackEvent.SeekTo -> {
                    val ms = event.ms.coerceAtLeast(0L)
                    ctx.emit(PlaybackCommand.SeekTo(null, ms, ctx.state.isPlaying))
                    ctx.state = ctx.state.copy(positionMs = ms, pendingResumeMs = 0L, error = null)
                }
                PlaybackEvent.ReplayCurrent -> {
                    ctx.emit(PlaybackCommand.SeekTo(null, 0L, ctx.state.isPlaying))
                    ctx.state = ctx.state.copy(
                        positionMs = 0L, pendingResumeMs = 0L,
                        introSkipped = false, outroTriggered = false, error = null
                    )
                }
                is PlaybackEvent.SeekToIndex -> ctx.seekToIndex(event.index)
                PlaybackEvent.TogglePlay -> {
                    if (ctx.state.isPlaying) {
                        ctx.emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.USER))
                        ctx.state = ctx.state.copy(isPlaying = false)
                        ctx.persistAt(ctx.state.currentIndex, ctx.state.positionMs, 0L, force = true)
                    } else {
                        ctx.emit(PlaybackCommand.Play)
                        ctx.state = ctx.state.copy(isPlaying = true, error = null)
                    }
                }
                PlaybackEvent.PauseActive -> {
                    ctx.emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.USER))
                    ctx.state = ctx.state.copy(isPlaying = false)
                    ctx.persistAt(ctx.state.currentIndex, ctx.state.positionMs, 0L, force = true)
                }
                PlaybackEvent.ClearError -> {
                    ctx.state = ctx.state.copy(error = null)
                    ctx.emit(PlaybackCommand.ClearError)
                }
                PlaybackEvent.FlushProgress -> {
                    ctx.persistAt(ctx.state.currentIndex, ctx.state.positionMs, 0L, force = true)
                }
                PlaybackEvent.RetryResolve -> ctx.retryResolve()

                is PlaybackEvent.SetSpeed -> {
                    val s = PlaybackRules.sanitizeSpeed(event.speed)
                    ctx.state = ctx.state.copy(speed = s)
                    ctx.emit(PlaybackCommand.SetSpeed(s))
                }
                is PlaybackEvent.SetAudioFocus -> {
                    ctx.state = ctx.state.copy(audioFocusEnabled = event.enabled)
                    ctx.emit(PlaybackCommand.SetAudioFocus(event.enabled))
                }
                is PlaybackEvent.UpdateGlobalSkip -> {
                    ctx.state = ctx.state.copy(globalSkip = event.settings)
                }
                is PlaybackEvent.UpdateBookSkipOverride -> {
                    ctx.state = ctx.state.copy(bookSkipOverride = event.settings)
                }
                PlaybackEvent.SkipIntro -> {
                    val ms = ctx.skip().introSeconds * 1000L
                    ctx.emit(PlaybackCommand.SeekTo(null, ms, ctx.state.isPlaying))
                    ctx.state = ctx.state.copy(positionMs = ms, pendingResumeMs = 0L, introSkipped = true)
                }
                PlaybackEvent.SkipOutro -> {
                    val dur = ctx.state.durationMs
                    val ms = if (dur > 0L) (dur - ctx.skip().outroSeconds * 1000L).coerceAtLeast(0L) else 0L
                    if (dur > 0L) {
                        ctx.emit(PlaybackCommand.SeekTo(null, ms, ctx.state.isPlaying))
                        ctx.state = ctx.state.copy(positionMs = ms, pendingResumeMs = 0L)
                    } else {
                        ctx.switchByDelta(+1, markOnOutro = false)
                    }
                }

                is PlaybackEvent.SetSleepEpisodes -> {
                    ctx.state = ctx.state.copy(
                        sleepMode = SleepMode.EPISODES,
                        sleepEpisodesLeft = event.n.coerceIn(1, 10),
                        sleepEndAtMs = 0L,
                        sleepRemainingMs = 0L
                    )
                }
                is PlaybackEvent.SetSleepMinutes -> {
                    val minutes = event.minutes.coerceIn(5, 180)
                    val duration = minutes * 60_000L
                    ctx.state = ctx.state.copy(
                        sleepMode = SleepMode.MINUTES,
                        sleepEpisodesLeft = 0,
                        sleepEndAtMs = event.nowMs + duration,
                        sleepRemainingMs = duration
                    )
                }
                PlaybackEvent.SetSleepCurrentEpisode -> {
                    ctx.state = ctx.state.copy(
                        sleepMode = SleepMode.CURRENT_EPISODE,
                        sleepEpisodesLeft = 0,
                        sleepEndAtMs = 0L,
                        sleepRemainingMs = 0L
                    )
                }
                PlaybackEvent.CancelSleep -> ctx.cancelSleep()

                is PlaybackEvent.ResolveWindowStarted -> {
                    if (ctx.state.playGeneration == event.playGeneration) {
                        ctx.state = ctx.state.copy(resolvingWindow = true, loading = true)
                    }
                }
                is PlaybackEvent.ResolveWindowSucceeded -> ctx.resolveWindowSucceeded(event)
                is PlaybackEvent.ResolveWindowFailed -> ctx.resolveWindowFailed(event)
                is PlaybackEvent.ResolveJumpSucceeded -> ctx.resolveJumpSucceeded(event)
                is PlaybackEvent.ResolveJumpFailed -> ctx.resolveJumpFailed(event)
                is PlaybackEvent.ResolveFinished -> ctx.resolveFinished(event)
            }
            return ctx.state to ctx.commands
        }

        private fun generationValid(state: PlaybackState, playGen: Int, trackGen: Int): Boolean =
            state.playGeneration == playGen && state.trackGeneration == trackGen
    }

    /** 单次归约的可变工作区，确保不泄漏到引擎外部 */
    private class Ctx(var state: PlaybackState) {
        val commands = mutableListOf<PlaybackCommand>()

        fun emit(command: PlaybackCommand) {
            commands.add(command)
        }

        fun skip(): SkipSettings = PlaybackRules.effectiveSkip(state)

        fun cancelSleep() {
            state = state.copy(
                sleepMode = SleepMode.OFF,
                sleepEpisodesLeft = 0,
                sleepEndAtMs = 0L,
                sleepRemainingMs = 0L,
                resumeAfterPlaceholderResolve = false
            )
        }

        fun consumeSleepStopOnSwitch(): Boolean {
            if (!PlaybackRules.shouldStopAfterCurrentEpisode(state)) return false
            emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.SLEEP_STOP))
            cancelSleep()
            return true
        }

        fun onTrackChangedForSleep() {
            when (state.sleepMode) {
                SleepMode.CURRENT_EPISODE -> {
                    emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.SLEEP_STOP))
                    cancelSleep()
                }
                SleepMode.EPISODES -> {
                    val left = state.sleepEpisodesLeft - 1
                    state = state.copy(sleepEpisodesLeft = left)
                    if (left <= 0) {
                        emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.SLEEP_STOP))
                        cancelSleep()
                    }
                }
                else -> Unit
            }
        }

        fun tickSleep(nowMs: Long) {
            if (state.sleepMode != SleepMode.MINUTES) return
            val remain = (state.sleepEndAtMs - nowMs).coerceAtLeast(0L)
            if (remain <= 0L && state.sleepEndAtMs > 0L) {
                emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.SLEEP_STOP))
                cancelSleep()
            } else {
                state = state.copy(sleepRemainingMs = remain)
            }
        }

        fun markCompleted(trackId: String) {
            if (trackId.isBlank() || state.trackStates[trackId]?.completed == true) return
            val prev = state.trackStates[trackId] ?: TrackPlayState()
            state = state.copy(
                trackStates = state.trackStates + (trackId to prev.copy(completed = true))
            )
            emit(PlaybackCommand.MarkCompleted(trackId))
            emit(PlaybackCommand.TrimCacheOnEpisodeCompleted)
        }

        fun clearTrackState(trackId: String) {
            if (trackId.isBlank()) return
            state = state.copy(trackStates = state.trackStates - trackId)
            emit(PlaybackCommand.ClearCompleted(listOf(trackId)))
        }

        fun clearBookData(bookId: String, trackIds: List<String>) {
            if (bookId.isBlank()) return
            state = state.copy(
                progressMap = state.progressMap - bookId,
                trackPositions = state.trackPositions - trackIds.toSet(),
                trackStates = state.trackStates - trackIds.toSet()
            )
            if (trackIds.isNotEmpty()) emit(PlaybackCommand.ClearCompleted(trackIds))
        }

        fun applyPendingResume(positionMs: Long, durationMs: Long) {
            val target = state.pendingResumeMs
            if (target <= 0L || durationMs <= 0L) return
            if (abs(positionMs - target) > PlaybackRules.RESUME_SEEK_TOLERANCE_MS) {
                emit(PlaybackCommand.SeekTo(null, target, state.isPlaying))
            }
            state = state.copy(
                pendingResumeMs = 0L,
                introSkipped = target > skip().introSeconds * 1000L
            )
        }

        /** 按集与书级限频落盘；pendingResumeMs>0 一律不写 */
        fun persistAt(idx: Int, position: Long, nowMs: Long, force: Boolean) {
            if (state.pendingResumeMs > 0L) return
            val track = state.playlist.getOrNull(idx) ?: return
            val pos = position.coerceAtLeast(0L)
            val effectivePos = PlaybackRules.clampIntroPosition(pos, state.durationMs, skip())
            val stamp = if (nowMs > 0L) nowMs else state.lastPersistMs
            if (!force && stamp - state.lastPersistMs < PlaybackRules.PERSIST_THROTTLE_MS) return
            state = if (nowMs > 0L) state.copy(lastPersistMs = nowMs) else state

            val trackId = track.id
            val prev = state.trackPositions[trackId] ?: 0L
            if (trackId.isNotBlank() && (
                    force || effectivePos == 0L ||
                    abs(prev - effectivePos) >= PlaybackRules.TRACK_DELTA_MS
                )
            ) {
                state = state.copy(
                    trackPositions = state.trackPositions + (trackId to effectivePos),
                    trackStates = state.trackStates + (
                        trackId to (state.trackStates[trackId] ?: TrackPlayState()).copy(positionMs = effectivePos)
                    )
                )
                emit(PlaybackCommand.PersistTrackPosition(trackId, effectivePos))
            }

            val old = state.progressMap[track.bookId]
            val p = ListenProgress(
                bookId = track.bookId,
                trackId = trackId,
                trackIndex = idx,
                positionMs = effectivePos,
                updatedAt = stamp
            )
            if (!force && old != null && old.trackId == p.trackId &&
                abs(old.positionMs - p.positionMs) < PlaybackRules.TRACK_DELTA_MS
            ) return
            state = state.copy(progressMap = state.progressMap + (track.bookId to p))
            emit(PlaybackCommand.PersistBookProgress(p))
        }

        fun playBook(
            tracks: List<Track>,
            startIndex: Int,
            startFromProgress: Boolean,
            manualPick: Boolean,
            persistPrevious: Boolean
        ) {
            if (persistPrevious) persistAt(state.currentIndex, state.positionMs, 0L, force = true)
            val newPlayGen = state.playGeneration + 1
            val newTrackGen = state.trackGeneration + 1
            val bookId = tracks.firstOrNull()?.bookId.orEmpty()
            state = state.copy(
                playGeneration = newPlayGen,
                trackGeneration = newTrackGen,
                resolvingWindow = false,
                pendingResolveCenter = null,
                pendingJumpIndex = null,
                resumeAfterPlaceholderResolve = false,
                error = null,
                loading = false,
                introSkipped = false,
                outroTriggered = false,
                pendingResumeMs = 0L,
                suppressResumeTrackId = null,
                currentBookId = bookId,
                positionMs = 0L,
                durationMs = 0L,
                isPlaying = true
            )
            emit(PlaybackCommand.ClearError)

            val resolvedIndex: Int
            var resumeMs = 0L
            if (startFromProgress && tracks.isNotEmpty()) {
                val p = state.progressMap[tracks.first().bookId]
                if (p != null) {
                    resolvedIndex = p.trackIndex.coerceIn(0, tracks.lastIndex)
                    val targetTrack = tracks.getOrNull(resolvedIndex)
                    resumeMs = (targetTrack?.let { state.trackPositions[it.id] } ?: 0L)
                        .takeIf { it > 0L } ?: p.positionMs
                } else {
                    resolvedIndex = startIndex.coerceIn(0, tracks.lastIndex)
                }
            } else if (manualPick) {
                resolvedIndex = startIndex.coerceIn(0, tracks.lastIndex.coerceAtLeast(0))
                resumeMs = tracks.getOrNull(resolvedIndex)
                    ?.let { PlaybackRules.resumeMsFor(it.id, state) } ?: 0L
            } else {
                resolvedIndex = startIndex.coerceIn(0, tracks.lastIndex.coerceAtLeast(0))
            }

            val source = tracks.firstOrNull()?.source
            val remote = PlaybackRules.isRemoteNetDisk(source)
            state = state.copy(
                playlist = tracks,
                currentIndex = resolvedIndex,
                currentTrack = tracks.getOrNull(resolvedIndex),
                lastQuarkTracks = if (remote) tracks else state.lastQuarkTracks,
                lastQuarkIndex = if (remote) resolvedIndex else state.lastQuarkIndex,
                lastRemoteSource = if (remote) source ?: com.tingbook.shared.model.SourceType.QUARK else state.lastRemoteSource
            )

            if (remote) {
                state = state.copy(loading = true)
                emit(PlaybackCommand.RequestResolveWindow(resolvedIndex, newPlayGen, newTrackGen, initial = true))
            } else {
                val resume = resumeMs.coerceAtLeast(0L)
                state = state.copy(
                    pendingResumeMs = resume,
                    suppressResumeTrackId = if (resume <= 0L) tracks.getOrNull(resolvedIndex)?.id else null,
                    introSkipped = resume > skip().introSeconds * 1000L
                )
                emit(PlaybackCommand.LoadPlaylist(tracks, resolvedIndex, resume, state.isPlaying))
            }
        }

        fun positionTick(event: PlaybackEvent.PositionTick) {
            val pendingAtStart = state.pendingResumeMs > 0L
            state = state.copy(positionMs = event.positionMs, durationMs = event.durationMs.coerceAtLeast(0L))
            applyPendingResume(event.positionMs, state.durationMs)
            // 该 tick 开始时仍处于恢复保护期：仅纠正位置，不判 autoSkip、不落盘
            if (!pendingAtStart && state.pendingResumeMs <= 0L) {
                val skip = skip()
                if (state.durationMs > 0L && !state.introSkipped &&
                    SkipRules.shouldAutoSkipIntro(skip, event.positionMs) &&
                    skip.introSeconds > 0 && event.positionMs > 0L
                ) {
                    val target = minOf(skip.introSeconds * 1000L, state.durationMs)
                    emit(PlaybackCommand.SeekTo(null, target, state.isPlaying))
                    state = state.copy(positionMs = target, introSkipped = true)
                    tickSleep(event.nowMs)
                    return
                }
                if (state.durationMs > 0L && !state.outroTriggered &&
                    skip.outroSeconds > 0 && state.durationMs > skip.outroSeconds * 1000L &&
                    SkipRules.shouldAutoSkipOutro(skip, event.positionMs, state.durationMs)
                ) {
                    state = state.copy(outroTriggered = true)
                    if (consumeSleepStopOnSwitch()) {
                        // 睡眠守卫拦截：片尾未真正跳过，复位避免污染后续手动切集
                        state = state.copy(outroTriggered = false)
                        tickSleep(event.nowMs)
                        return
                    }
                    switchByDelta(+1, markOnOutro = true)
                }
                persistAt(state.currentIndex, state.positionMs, event.nowMs, force = false)
            }
            tickSleep(event.nowMs)
        }

        /** 占位守卫必须先于进度恢复执行；绝不把占位 URL 提交给引擎 */
        fun placeholderGuard(index: Int, wasPlaying: Boolean) {
            val sleepStops = PlaybackRules.sleepStopsOnSwitch(state)
            state = state.copy(
                currentIndex = index,
                currentTrack = state.playlist.getOrNull(index),
                positionMs = 0L,
                durationMs = 0L,
                introSkipped = false,
                outroTriggered = false,
                pendingResumeMs = 0L,
                suppressResumeTrackId = null,
                resumeAfterPlaceholderResolve = wasPlaying && !sleepStops
            )
            onTrackChangedForSleep()
            emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.PLACEHOLDER_GUARD))
            if (state.resolvingWindow) {
                state = state.copy(pendingJumpIndex = index)
            } else {
                emit(PlaybackCommand.RequestResolveAndJump(index, state.playGeneration, state.trackGeneration))
            }
        }

        fun goToIndex(index: Int, resumeMs: Long, keepPlaying: Boolean) {
            val target = state.playlist.getOrNull(index) ?: return
            val resume = resumeMs.coerceAtLeast(0L)
            state = state.copy(
                currentIndex = index,
                currentTrack = target,
                positionMs = 0L,
                pendingResumeMs = resume,
                suppressResumeTrackId = if (resume > 0L) null else target.id,
                introSkipped = resume > skip().introSeconds * 1000L,
                outroTriggered = false,
                error = null
            )
            emit(PlaybackCommand.SeekTo(index, resume, keepPlaying))
            if (PlaybackRules.isRemoteNetDisk(state.playlist.firstOrNull()?.source)) {
                if (state.resolvingWindow) state = state.copy(pendingResolveCenter = index)
                else emit(PlaybackCommand.RequestResolveWindow(index, state.playGeneration, state.trackGeneration))
            }
        }

        fun switchByDelta(delta: Int, markOnOutro: Boolean) {
            val wasPlaying = state.isPlaying
            if (markOnOutro && state.outroTriggered) {
                state.currentTrack?.id?.let { markCompleted(it) }
            }
            persistAt(state.currentIndex, state.positionMs, 0L, force = true)
            state = state.copy(introSkipped = false, outroTriggered = false)
            if (consumeSleepStopOnSwitch()) return
            val targetIdx = state.currentIndex + delta
            if (targetIdx !in state.playlist.indices) return
            val target = state.playlist[targetIdx]
            if (PlaybackRules.isPlaceholder(target) && PlaybackRules.isRemoteNetDisk(target.source)) {
                placeholderGuard(targetIdx, wasPlaying)
                return
            }
            val resume = PlaybackRules.resumeMsFor(target.id, state)
            goToIndex(targetIdx, resume, wasPlaying)
        }

        fun mediaItemTransition(newIndex: Int) {
            if (newIndex !in state.playlist.indices) return
            val newTGen = state.trackGeneration + 1
            val t = state.playlist[newIndex]
            val wasPlaying = state.isPlaying
            state = state.copy(trackGeneration = newTGen, positionMs = 0L, durationMs = 0L)

            // v5.25 T02：占位守卫先于进度恢复
            if (PlaybackRules.isPlaceholder(t) && PlaybackRules.isRemoteNetDisk(t.source)) {
                placeholderGuard(newIndex, wasPlaying)
                return
            }

            val suppress = t.id == state.suppressResumeTrackId
            state = state.copy(
                currentIndex = newIndex,
                currentTrack = t,
                introSkipped = false,
                outroTriggered = false,
                suppressResumeTrackId = null
            )
            if (!suppress) {
                val resume = PlaybackRules.resumeMsFor(t.id, state)
                if (resume > 0L) {
                    state = state.copy(
                        pendingResumeMs = resume,
                        introSkipped = resume > skip().introSeconds * 1000L
                    )
                } else {
                    state = state.copy(pendingResumeMs = 0L)
                }
            } else {
                state = state.copy(pendingResumeMs = 0L)
            }
            onTrackChangedForSleep()
            if (PlaybackRules.isRemoteNetDisk(state.playlist.firstOrNull()?.source)) {
                if (state.resolvingWindow) state = state.copy(pendingResolveCenter = newIndex)
                else emit(PlaybackCommand.RequestResolveWindow(newIndex, state.playGeneration, state.trackGeneration))
            }
        }

        fun seekToIndex(index: Int) {
            if (index !in state.playlist.indices) return
            val newTGen = state.trackGeneration + 1
            val wasPlaying = state.isPlaying
            persistAt(state.currentIndex, state.positionMs, 0L, force = true)
            if (index != state.currentIndex && consumeSleepStopOnSwitch()) return
            state = state.copy(
                trackGeneration = newTGen,
                introSkipped = false,
                outroTriggered = false,
                suppressResumeTrackId = null,
                pendingResumeMs = 0L
            )
            val target = state.playlist[index]
            if (PlaybackRules.isPlaceholder(target) && PlaybackRules.isRemoteNetDisk(target.source)) {
                placeholderGuard(index, wasPlaying)
                return
            }
            val resume = PlaybackRules.resumeMsFor(target.id, state)
            goToIndex(index, resume, wasPlaying)
        }

        fun engineError(event: PlaybackEvent.EngineError) {
            val reason = if (event.isPlaceholderNetworkFailure) {
                PlaybackCommand.PauseReason.RESOLVE_FAILED
            } else {
                PlaybackCommand.PauseReason.ENGINE
            }
            // 不做 onPlayerError 自动重试，不清理登录缓存
            emit(PlaybackCommand.Pause(reason))
            emit(PlaybackCommand.EmitError(event.message))
            state = state.copy(
                isPlaying = false,
                error = event.message,
                loading = false,
                resumeAfterPlaceholderResolve = false
            )
        }

        fun retryResolve() {
            val original = state.lastQuarkTracks
            if (original.isEmpty()) return
            val curIdx = state.currentTrack?.let { cur ->
                original.indexOfFirst { it.id == cur.id }.takeIf { it >= 0 }
            } ?: state.lastQuarkIndex
            val safeIdx = curIdx.coerceIn(0, original.lastIndex)
            val keys = PlaybackRules.windowRange(safeIdx, original.lastIndex)
                .map { DownloadLinkCache.keyFor(state.lastRemoteSource, original[it].path) }
            emit(PlaybackCommand.ClearError)
            emit(PlaybackCommand.ClearLinkCache(keys))
            val newPlayGen = state.playGeneration + 1
            val newTrackGen = state.trackGeneration + 1
            state = state.copy(
                playGeneration = newPlayGen,
                trackGeneration = newTrackGen,
                currentIndex = safeIdx,
                currentTrack = original.getOrNull(safeIdx),
                error = null,
                loading = true,
                resolvingWindow = false,
                pendingResolveCenter = null,
                pendingJumpIndex = null,
                resumeAfterPlaceholderResolve = false,
                pendingResumeMs = 0L
            )
            emit(PlaybackCommand.RequestResolveWindow(safeIdx, newPlayGen, newTrackGen, initial = true))
        }

        fun resolveWindowSucceeded(event: PlaybackEvent.ResolveWindowSucceeded) {
            if (!generationValid(state, event.playGeneration, event.trackGeneration)) return
            state = state.copy(
                playlist = event.resolvedTracks,
                resolvingWindow = false,
                loading = false,
                error = null
            )
            emit(PlaybackCommand.ClearError)
            val cur = state.currentPlaylistTrack
            if (cur == null || PlaybackRules.isPlaceholder(cur)) {
                emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.RESOLVE_FAILED))
                emit(PlaybackCommand.EmitError(
                    PlaybackRules.resolveErrorMessage("", emptySet(), cur?.source ?: state.lastRemoteSource)
                ))
                state = state.copy(error = PlaybackRules.resolveErrorMessage("", emptySet(), cur?.source ?: state.lastRemoteSource))
                return
            }
            val resume = PlaybackRules.resumeMsFor(cur.id, state)
            state = state.copy(
                currentTrack = cur,
                pendingResumeMs = resume,
                suppressResumeTrackId = if (resume > 0L) null else cur.id,
                introSkipped = resume > skip().introSeconds * 1000L
            )
            emit(PlaybackCommand.LoadPlaylist(event.resolvedTracks, state.currentIndex, resume, state.isPlaying))
        }

        fun resolveWindowFailed(event: PlaybackEvent.ResolveWindowFailed) {
            if (!generationValid(state, event.playGeneration, event.trackGeneration)) return
            state = state.copy(resolvingWindow = false, loading = false)
            val cur = state.currentPlaylistTrack
            if (PlaybackRules.isPlaceholder(cur)) {
                val msg = PlaybackRules.resolveErrorMessage(event.reason, event.limitedFids, cur?.source)
                emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.RESOLVE_FAILED))
                emit(PlaybackCommand.EmitError(msg))
                state = state.copy(error = msg, resumeAfterPlaceholderResolve = false)
            }
        }

        fun resolveJumpSucceeded(event: PlaybackEvent.ResolveJumpSucceeded) {
            if (!generationValid(state, event.playGeneration, event.trackGeneration)) return
            if (event.index !in event.resolvedTracks.indices) return
            state = state.copy(
                playlist = event.resolvedTracks,
                resolvingWindow = false,
                loading = false,
                error = null
            )
            emit(PlaybackCommand.ClearError)
            val target = event.resolvedTracks[event.index]
            if (PlaybackRules.isPlaceholder(target) || event.result.urls.isEmpty()) {
                val msg = PlaybackRules.resolveErrorMessage(
                    event.result.reason, event.result.limitedFids, target.source
                )
                emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.RESOLVE_FAILED))
                emit(PlaybackCommand.EmitError(msg))
                state = state.copy(error = msg, resumeAfterPlaceholderResolve = false)
                return
            }
            if (consumeSleepStopOnSwitch()) {
                state = state.copy(resumeAfterPlaceholderResolve = false)
                return
            }
            val resume = PlaybackRules.resumeMsFor(target.id, state)
            val shouldResumePlay = state.resumeAfterPlaceholderResolve
            val validIndices = event.resolvedIndices.filter { it in event.resolvedTracks.indices }
            val items = validIndices.map { event.resolvedTracks[it] }
            state = state.copy(
                currentIndex = event.index,
                currentTrack = target,
                positionMs = 0L,
                pendingResumeMs = resume,
                suppressResumeTrackId = if (resume > 0L) null else target.id,
                introSkipped = resume > skip().introSeconds * 1000L,
                outroTriggered = false,
                resumeAfterPlaceholderResolve = false,
                isPlaying = if (shouldResumePlay) true else state.isPlaying
            )
            emit(PlaybackCommand.ReplaceItems(validIndices, items))
            emit(PlaybackCommand.SeekTo(event.index, resume, state.isPlaying))
            if (shouldResumePlay) emit(PlaybackCommand.Play)
        }

        fun resolveJumpFailed(event: PlaybackEvent.ResolveJumpFailed) {
            if (!generationValid(state, event.playGeneration, event.trackGeneration)) return
            state = state.copy(resolvingWindow = false, loading = false)
            val msg = PlaybackRules.resolveErrorMessage(
                event.reason, event.limitedFids, state.currentPlaylistTrack?.source ?: state.lastRemoteSource
            )
            emit(PlaybackCommand.Pause(PlaybackCommand.PauseReason.RESOLVE_FAILED))
            emit(PlaybackCommand.EmitError(msg))
            state = state.copy(error = msg, resumeAfterPlaceholderResolve = false)
        }

        /** 先清字段再 drain，跳转优先于窗口补链；仅本代次可释放串行化标志 */
        fun resolveFinished(event: PlaybackEvent.ResolveFinished) {
            if (state.playGeneration != event.playGeneration) return
            state = state.copy(resolvingWindow = false, loading = false)
            val jump = state.pendingJumpIndex
            val center = state.pendingResolveCenter
            if (jump != null) {
                state = state.copy(pendingJumpIndex = null)
                emit(PlaybackCommand.RequestResolveAndJump(jump, state.playGeneration, state.trackGeneration))
                return
            }
            if (center != null) {
                state = state.copy(pendingResolveCenter = null)
                emit(PlaybackCommand.RequestResolveWindow(center, state.playGeneration, state.trackGeneration))
            }
        }
    }
}
