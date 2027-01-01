package com.tingbook.shared

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.TrackPlayState
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackCoordinator
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.playback.decision.PlaybackServices
import com.tingbook.shared.playback.decision.PlaybackState
import com.tingbook.shared.playback.decision.SleepMode
import com.tingbook.shared.remote.ResolveResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** P4 QA 独立补测：规则核对表 1–8 的边界与向后兼容 */
class P4QaExtraTest {

    @Test
    fun autoAdvanceToCompletedTrackDoesNotResumeOrAutoSkip() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val engine = PlaybackDecisionEngine(
            P4RegressionFixtures.completedState(tracks, 0, mapOf("t1" to 590_000L))
        )

        val commands = engine.submit(PlaybackEvent.MediaItemTransition(1))

        assertEquals(0L, engine.state.pendingResumeMs, "completed 恒返回 0 且不写 pendingResumeMs")
        assertTrue(commands.none { it is PlaybackCommand.SeekTo })
        val tick = engine.submit(PlaybackEvent.PositionTick(0L, 600_000L, 3_000L))
        assertTrue(tick.none { it is PlaybackCommand.SeekTo }, "已听完集从头播，不触发片尾 autoSkip next")
        assertFalse(engine.state.outroTriggered)
        assertTrue(engine.state.trackStates.getValue("t1").completed)
    }

    @Test
    fun placeholderGuardPauseThenDrainJumpPriority() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 14)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks,
                currentIndex = 0,
                currentTrack = tracks[0],
                resolvingWindow = true,
                pendingResolveCenter = 3,
                isPlaying = true,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )

        val guard = engine.submit(PlaybackEvent.MediaItemTransition(5))
        assertEquals(PlaybackCommand.Pause(PlaybackCommand.PauseReason.PLACEHOLDER_GUARD), guard.first())
        assertTrue(guard.none { it is PlaybackCommand.RequestResolveAndJump }, "忙碌时不并发发补链")
        assertEquals(5, engine.state.pendingJumpIndex)
        assertTrue(engine.state.resumeAfterPlaceholderResolve)

        val drain = engine.submit(PlaybackEvent.ResolveFinished(0, 0))
        assertFalse(engine.state.resolvingWindow, "ResolveFinished 先清字段再 drain")
        assertNull(engine.state.pendingJumpIndex)
        assertEquals(3, engine.state.pendingResolveCenter, "跳转优先于窗口补链，中心仍排队")
        val jump = drain.filterIsInstance<PlaybackCommand.RequestResolveAndJump>().single()
        assertEquals(5, jump.index)
    }

    @Test
    fun placeholderJumpFailureOnlyPausesAndEmitsErrorWithoutRetryOrCacheClear() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 12)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks,
                currentIndex = 5,
                currentTrack = tracks[5],
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )

        val cmds = engine.submit(
            PlaybackEvent.ResolveJumpFailed(0, 0, "code 23018", setOf("f5"))
        )
        assertTrue(cmds.any { it is PlaybackCommand.Pause && it.reason == PlaybackCommand.PauseReason.RESOLVE_FAILED })
        assertTrue(cmds.any { it is PlaybackCommand.EmitError })
        assertTrue(cmds.none { it is PlaybackCommand.ClearLinkCache }, "补链失败不清登录缓存")
        assertTrue(cmds.none { it is PlaybackCommand.RequestResolveWindow }, "补链失败不自动重试")
        assertTrue(cmds.none { it is PlaybackCommand.RequestResolveAndJump })

        val engineCmds = engine.submit(PlaybackEvent.EngineError("Source error", true))
        assertTrue(engineCmds.any { it is PlaybackCommand.Pause && it.reason == PlaybackCommand.PauseReason.RESOLVE_FAILED })
        assertTrue(engineCmds.any { it is PlaybackCommand.EmitError })
        assertTrue(engineCmds.none { it is PlaybackCommand.ClearLinkCache })
        assertTrue(engineCmds.none { it is PlaybackCommand.RequestResolveWindow })
    }

    @Test
    fun staleGenerationFinishedDroppedAndPlayBookClearsPendingQueues() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 12)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks,
                playGeneration = 2,
                trackGeneration = 1,
                resolvingWindow = true,
                pendingResolveCenter = 4,
                pendingJumpIndex = 6,
                resumeAfterPlaceholderResolve = true,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )

        val stale = engine.submit(PlaybackEvent.ResolveFinished(1, 1))
        assertTrue(stale.isEmpty(), "旧代次 ResolveFinished 必须丢弃")
        assertTrue(engine.state.resolvingWindow)

        engine.submit(PlaybackEvent.PlayBook(tracks, 0))
        assertEquals(3, engine.state.playGeneration)
        assertNull(engine.state.pendingResolveCenter)
        assertNull(engine.state.pendingJumpIndex)
        assertFalse(engine.state.resumeAfterPlaceholderResolve)
        assertFalse(engine.state.resolvingWindow)
    }

    @Test
    fun sleepGuardBlocksOutroAndKeepsOutroTriggeredFalse() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks,
                currentIndex = 0,
                currentTrack = tracks[0],
                sleepMode = SleepMode.CURRENT_EPISODE,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )

        val cmds = engine.submit(PlaybackEvent.PositionTick(590_000L, 600_000L, 3_000L))
        assertTrue(cmds.any { it is PlaybackCommand.Pause && it.reason == PlaybackCommand.PauseReason.SLEEP_STOP })
        assertFalse(engine.state.outroTriggered, "睡眠守卫拦截时 outroTriggered 必须复位")
        assertEquals(SleepMode.OFF, engine.state.sleepMode)
        assertEquals(0, engine.state.currentIndex)

        val ep1 = PlaybackState(
            playlist = tracks,
            currentIndex = 0,
            currentTrack = tracks[0],
            sleepMode = SleepMode.EPISODES,
            sleepEpisodesLeft = 1,
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        assertTrue(PlaybackRules.sleepStopsOnSwitch(ep1), "EPISODES 剩 1 集时占位守卫不应恢复播放")
        assertFalse(PlaybackRules.sleepStopsOnSwitch(ep1.copy(sleepEpisodesLeft = 2)))
    }

    @Test
    fun progressThrottleClampAndCompletedIsolation() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val initial = PlaybackState(
            playlist = tracks,
            currentIndex = 0,
            currentTrack = tracks[0],
            trackStates = mapOf("t0" to TrackPlayState(120_000L, completed = true)),
            introSkipped = true,
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        val engine = PlaybackDecisionEngine(initial)
        val first = engine.submit(PlaybackEvent.PositionTick(10_000L, 600_000L, 3_000L))
        val written = first.filterIsInstance<PlaybackCommand.PersistTrackPosition>().single()
        assertEquals(45_000L, written.positionMs, "introEnabled 且 duration>0 时钳制到 min(introMs, duration)")
        assertTrue(engine.state.trackStates.getValue("t0").completed, "写进度不改 completed 标记")

        val throttled = engine.submit(PlaybackEvent.PositionTick(100_000L, 600_000L, 5_999L))
        assertTrue(throttled.none { it is PlaybackCommand.PersistTrackPosition }, "3s 内限频")

        val pendingProtected = PlaybackDecisionEngine.reduce(
            engine.state.copy(pendingResumeMs = 30_000L),
            PlaybackEvent.PositionTick(120_000L, 600_000L, 10_000L)
        )
        assertTrue(pendingProtected.second.none { it is PlaybackCommand.PersistTrackPosition },
            "pendingResumeMs>0 一律不落盘")
        assertTrue(pendingProtected.second.none { it is PlaybackCommand.PersistBookProgress })

        val noClampWhenIntroDisabled = PlaybackDecisionEngine.reduce(
            engine.state.copy(globalSkip = P4RegressionFixtures.NO_SKIP),
            PlaybackEvent.PositionTick(10_000L, 600_000L, 10_000L)
        )
        assertEquals(10_000L,
            noClampWhenIntroDisabled.second.filterIsInstance<PlaybackCommand.PersistTrackPosition>()
                .single().positionMs)
    }

    @Test
    fun additiveExtensionsAreBackwardCompatible() {
        val threeArg = PlaybackCommand.RequestResolveWindow(2, 3, 4)
        assertFalse(threeArg.initial)
        assertEquals(PlaybackCommand.RequestResolveWindow(2, 3, 4, false), threeArg)

        val anonymous = object : PlaybackServices {
            override suspend fun resolve(paths: List<String>, source: SourceType, cookie: String) =
                Result.success(ResolveResult(paths.associateWith { "https://dl.test/$it" }))
            override fun persistTrackPosition(trackId: String, positionMs: Long) = Unit
            override fun persistBookProgress(progress: ListenProgress) = Unit
            override fun markCompleted(trackId: String) = Unit
            override fun clearCompleted(trackIds: List<String>) = Unit
            override fun clearLinkCache(keys: List<String>) = Unit
            override fun trimCacheOnEpisodeCompleted() = Unit
            override fun logDiagnostics(tag: String, message: String) = Unit
            override fun globalSkip(): SkipSettings = P4RegressionFixtures.NO_SKIP
            override fun bookSkip(bookId: String): SkipSettings? = null
            override fun speedFor(bookId: String): Float = 1f
            override fun cookieFor(source: SourceType?): String = "cookie"
            override fun onQuarkCookieUpdated(cookie: String) = Unit
        }
        val coordinator = PlaybackCoordinator(FakeEngineSink(), anonymous, kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.Dispatchers.Default
        ))
        coordinator.onEvent(PlaybackEvent.UpdateGlobalSkip(P4RegressionFixtures.DEFAULT_SKIP))
        coordinator.onEvent(PlaybackEvent.SetSpeed(1.5f))
        coordinator.onEvent(PlaybackEvent.SetAudioFocus(false))
        coordinator.onEvent(PlaybackEvent.ClearBookProgress("book1"))
        assertEquals(P4RegressionFixtures.DEFAULT_SKIP, coordinator.state.globalSkip)
    }

    @Test
    fun retryResolveAfterDirectUrlFailureMustReResolveWindow() = kotlinx.coroutines.runBlocking {
        val placeholders = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 8)
        var resolveCalls = 0
        val services = FakePlaybackServices { paths, _, _ ->
            resolveCalls++
            Result.success(ResolveResult(paths.associateWith { "https://dl.test/$it" }))
        }
        val sink = FakeEngineSink()
        val coordinator = PlaybackCoordinator(sink, services, this)

        coordinator.onEvent(PlaybackEvent.PlayBook(placeholders, 0))
        kotlinx.coroutines.delay(20)
        assertTrue(resolveCalls >= 1)
        assertTrue(coordinator.state.playlist.all { !PlaybackRules.isPlaceholder(it) },
            "首轮窗口已全部解析为直链")
        val firstCallCount = resolveCalls

        coordinator.onEvent(PlaybackEvent.EngineError("直链已失效", true))
        val commands = coordinator.onEvent(PlaybackEvent.RetryResolve)
        kotlinx.coroutines.delay(20)
        val cacheClear = commands.filterIsInstance<PlaybackCommand.ClearLinkCache>().single()
        assertTrue(cacheClear.keys.isNotEmpty(), "重试应清窗口缓存")
        val req = commands.filterIsInstance<PlaybackCommand.RequestResolveWindow>().single()
        assertTrue(req.initial, "清缓存后须全量重解析窗口，不能仅解析占位项")
        assertEquals(firstCallCount + 1, resolveCalls, "清缓存后必须实际重新发起换链")
        assertTrue(sink.events.any { it.startsWith("load:") }, "全量重解析成功后须重新提交 LoadPlaylist")
        assertFalse(coordinator.state.loading, "重试成功后 loading 必须解除")
        assertFalse(coordinator.state.resolvingWindow, "重试成功后串行化标志必须复位")
        assertNull(coordinator.state.error, "重试成功后错误态必须清除")
        assertTrue(coordinator.state.playlist.all { !PlaybackRules.isPlaceholder(it) },
            "重试后窗口内不得残留占位 URL")
        assertEquals(cacheClear.keys, services.clearedLinkCache, "仅发起一次窗口缓存清理且 key 与命令一致")
    }
}
