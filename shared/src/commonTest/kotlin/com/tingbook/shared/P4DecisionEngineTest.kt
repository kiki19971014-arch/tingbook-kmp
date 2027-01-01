package com.tingbook.shared

import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.playback.decision.PlaybackState
import com.tingbook.shared.playback.decision.SleepMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class P4DecisionEngineTest {

    @Test
    fun rulesConstantsAndPureHelpers() {
        assertEquals("https://tingbook.invalid/", PlaybackRules.INVALID_URL_PREFIX)
        assertEquals(2, PlaybackRules.WINDOW_BEFORE)
        assertEquals(10, PlaybackRules.WINDOW_AFTER)
        assertEquals(3_000L, PlaybackRules.PERSIST_THROTTLE_MS)
        assertEquals(2_000L, PlaybackRules.TRACK_DELTA_MS)
        assertEquals(1_500L, PlaybackRules.RESUME_SEEK_TOLERANCE_MS)
        assertEquals(0..12, PlaybackRules.windowRange(2, 12))
        assertEquals(8..20, PlaybackRules.windowRange(10, 20))
        assertEquals("f1", PlaybackRules.stripPlaceholder("https://tingbook.invalid/f1"))
        assertEquals("https://tingbook.invalid/f1", PlaybackRules.placeholderFor("f1"))
        assertTrue(PlaybackRules.isRemoteNetDisk(SourceType.QUARK))
        assertTrue(PlaybackRules.isRemoteNetDisk(SourceType.BAIDU))
        assertFalse(PlaybackRules.isRemoteNetDisk(SourceType.WEBDAV))
        assertEquals("百度网盘", PlaybackRules.netDiskLabel(SourceType.BAIDU))
        assertEquals("夸克", PlaybackRules.netDiskLabel(SourceType.QUARK))
        assertEquals(1f, PlaybackRules.sanitizeSpeed(Float.NaN))
        assertEquals(3f, PlaybackRules.sanitizeSpeed(9f))
        assertEquals(0.5f, PlaybackRules.sanitizeSpeed(0.1f))
        assertEquals(
            "夸克未识别到登录态(code 23018)，请重新登录夸克或点重试换链",
            PlaybackRules.resolveErrorMessage("", setOf("f1"), SourceType.QUARK)
        )
        assertTrue(PlaybackRules.resolveErrorMessage("网络超时", emptySet(), SourceType.BAIDU).contains("百度网盘"))
    }

    @Test
    fun clampIntroRespectsEnabledAndDuration() {
        val enabled = SkipSettings(true, 45, true, 30)
        assertEquals(45_000L, PlaybackRules.clampIntroPosition(1_000L, 600_000L, enabled))
        assertEquals(2_000L, PlaybackRules.clampIntroPosition(1_000L, 2_000L, enabled))
        assertEquals(100L, PlaybackRules.clampIntroPosition(100L, 0L, enabled))
        assertEquals(1_000L, PlaybackRules.clampIntroPosition(1_000L, 600_000L, P4RegressionFixtures.NO_SKIP))
        assertEquals(50_000L, PlaybackRules.clampIntroPosition(50_000L, 600_000L, enabled))
    }

    @Test
    fun reduceIsPureAndDoesNotMutateInputState() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val initial = PlaybackState(globalSkip = P4RegressionFixtures.DEFAULT_SKIP)
        val (next, commands) = PlaybackDecisionEngine.reduce(initial, PlaybackEvent.PlayBook(tracks, 1))
        assertEquals(PlaybackState(globalSkip = P4RegressionFixtures.DEFAULT_SKIP), initial)
        assertEquals(emptyList<Track>(), initial.playlist)
        assertEquals(tracks, next.playlist)
        assertEquals(1, next.currentIndex)
        assertEquals(1, next.playGeneration)
        assertEquals(1, next.trackGeneration)
        assertTrue(commands.any { it is PlaybackCommand.LoadPlaylist })
        assertTrue(commands.any { it is PlaybackCommand.ClearError })
    }

    @Test
    fun playBookModesResolveIndexAndResumeOnce() {
        val tracks = P4RegressionFixtures.localTracks(4)
        val base = PlaybackState(
            trackPositions = mapOf("t2" to 12_000L),
            trackStates = mapOf("t2" to com.tingbook.shared.model.TrackPlayState(12_000L, false)),
            progressMap = mapOf("book1" to com.tingbook.shared.model.ListenProgress("book1", "t2", 2, 12_000L, 99L)),
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        val engine = PlaybackDecisionEngine(base)

        engine.submit(PlaybackEvent.PlayBook(tracks, 0, startFromProgress = true))
        assertEquals(2, engine.state.currentIndex)
        assertEquals(12_000L, engine.state.pendingResumeMs)

        engine.submit(PlaybackEvent.PlayBook(tracks, 2, manualPick = true))
        assertEquals(12_000L, engine.state.pendingResumeMs)

        engine.submit(PlaybackEvent.PlayBook(tracks, 2, manualPick = false))
        assertEquals(0L, engine.state.pendingResumeMs)
        assertEquals("t2", engine.state.suppressResumeTrackId)
    }

    @Test
    fun remotePlayBookNeverEmitsLoadPlaylistAndRequestsWindow() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 20)
        val engine = PlaybackDecisionEngine(PlaybackState(globalSkip = P4RegressionFixtures.DEFAULT_SKIP))
        val cmds = engine.submit(PlaybackEvent.PlayBook(tracks, 5))
        assertTrue(cmds.none { it is PlaybackCommand.LoadPlaylist }, "占位 URL 绝不提交给引擎")
        val req = cmds.filterIsInstance<PlaybackCommand.RequestResolveWindow>().single()
        assertEquals(5, req.center)
        assertEquals(engine.state.playGeneration, req.playGeneration)
        assertEquals(engine.state.trackGeneration, req.trackGeneration)
        assertTrue(engine.state.loading)
        assertEquals(tracks, engine.state.lastQuarkTracks)
    }

    @Test
    fun completedTrackResumeIsZeroAndNoPending() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val state = P4RegressionFixtures.completedState(
            tracks, 0, mapOf("t1" to 590_000L, "t2" to 580_000L)
        )
        assertEquals(0L, PlaybackRules.resumeMsFor("t1", state))
        val cmds = PlaybackDecisionEngine(state).submit(PlaybackEvent.MediaItemTransition(1))
        assertTrue(cmds.none { it is PlaybackCommand.SeekTo })
        assertEquals(0L, com.tingbook.shared.playback.decision.PlaybackDecisionEngine(state)
            .let { it.submit(PlaybackEvent.MediaItemTransition(1)); it.state.pendingResumeMs })
    }

    @Test
    fun queueNavigationGenerationsAndPauseReasons() {
        val tracks = P4RegressionFixtures.localTracks(4)
        val engine = PlaybackDecisionEngine(
            PlaybackState(playlist = tracks, currentIndex = 1, currentTrack = tracks[1], isPlaying = true,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP)
        )
        val (s2, c2) = PlaybackDecisionEngine.reduce(engine.state, PlaybackEvent.Next)
        assertEquals(2, s2.currentIndex)
        assertEquals(0, s2.trackGeneration)
        assertEquals(1, c2.filterIsInstance<PlaybackCommand.SeekTo>().size)
        assertTrue(c2.filterIsInstance<PlaybackCommand.SeekTo>().all { it.keepPlaying })

        val (s3, _) = PlaybackDecisionEngine.reduce(s2, PlaybackEvent.Previous)
        assertEquals(1, s3.currentIndex)

        val (_, c4) = PlaybackDecisionEngine.reduce(s3, PlaybackEvent.SeekToIndex(3))
        assertEquals(3, c4.filterIsInstance<PlaybackCommand.SeekTo>().single().index)

        val (_, c5) = PlaybackDecisionEngine.reduce(s3, PlaybackEvent.PauseActive)
        assertEquals(PlaybackCommand.PauseReason.USER, c5.filterIsInstance<PlaybackCommand.Pause>().single().reason)

        val (_, c6) = PlaybackDecisionEngine.reduce(s3, PlaybackEvent.EngineError("boom"))
        assertEquals(PlaybackCommand.PauseReason.ENGINE, c6.filterIsInstance<PlaybackCommand.Pause>().single().reason)
        assertTrue(c6.any { it is PlaybackCommand.EmitError && it.message == "boom" })
        assertEquals(null, c6.firstNotNullOfOrNull { (it as? PlaybackCommand.ClearLinkCache)?.keys })
    }

    @Test
    fun sleepModeSettersAndCancel() {
        val engine = PlaybackDecisionEngine()
        engine.submit(PlaybackEvent.SetSleepEpisodes(99))
        assertEquals(SleepMode.EPISODES, engine.state.sleepMode)
        assertEquals(10, engine.state.sleepEpisodesLeft)
        engine.submit(PlaybackEvent.SetSleepMinutes(1, 1_000L))
        assertEquals(SleepMode.MINUTES, engine.state.sleepMode)
        assertEquals(5 * 60_000L + 1_000L, engine.state.sleepEndAtMs)
        assertEquals(5 * 60_000L, engine.state.sleepRemainingMs)
        engine.submit(PlaybackEvent.CancelSleep)
        assertEquals(SleepMode.OFF, engine.state.sleepMode)
        assertFalse(engine.state.resumeAfterPlaceholderResolve)
        assertEquals(0, engine.state.sleepEpisodesLeft)
    }

    @Test
    fun clearBookProgressDoesNotTouchPlaylist() {
        val tracks = P4RegressionFixtures.localTracks(2)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 0, currentTrack = tracks[0],
                progressMap = mapOf("book1" to com.tingbook.shared.model.ListenProgress("book1", "t0", 0, 100L, 1L)),
                trackPositions = mapOf("t0" to 100L),
                trackStates = mapOf("t0" to com.tingbook.shared.model.TrackPlayState(100L, true))
            )
        )
        val cmds = engine.submit(PlaybackEvent.ClearBookProgress("book1", listOf("t0")))
        assertEquals(tracks, engine.state.playlist)
        assertTrue(engine.state.progressMap.isEmpty())
        assertTrue(engine.state.trackPositions.isEmpty())
        assertNull(engine.state.trackStates["t0"])
        assertTrue(cmds.any { it is PlaybackCommand.ClearCompleted && it.trackIds == listOf("t0") })
    }
}
