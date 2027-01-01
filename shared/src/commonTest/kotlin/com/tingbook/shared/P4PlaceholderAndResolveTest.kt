package com.tingbook.shared

import com.tingbook.shared.model.SourceType
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.playback.decision.PlaybackState
import com.tingbook.shared.remote.ResolveResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** §4.3 关键链路二：占位守卫 + 待补队列 + 补链失败 + RetryResolve */
class P4PlaceholderAndResolveTest {

    @Test
    fun placeholderGuardPausesBeforeResumeAndRequestsJump() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 16)
        val state = PlaybackState(
            playlist = tracks, currentIndex = 4, currentTrack = tracks[4], isPlaying = true,
            trackPositions = mapOf("f5" to 88_000L),
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        val (next, cmds) = PlaybackDecisionEngine.reduce(state, PlaybackEvent.MediaItemTransition(5))
        assertEquals(5, next.currentIndex)
        assertEquals(0L, next.pendingResumeMs)
        assertTrue(next.resumeAfterPlaceholderResolve)
        assertEquals(PlaybackCommand.PauseReason.PLACEHOLDER_GUARD,
            cmds.filterIsInstance<PlaybackCommand.Pause>().single().reason)
        val req = cmds.filterIsInstance<PlaybackCommand.RequestResolveAndJump>().single()
        assertEquals(5, req.index)
        assertEquals(next.playGeneration, req.playGeneration)
        assertEquals(next.trackGeneration, req.trackGeneration)
    }

    @Test
    fun busyResolveRegistersPendingJumpAndResolveFinishedDrainsJumpFirst() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 20)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 0, currentTrack = tracks[0], isPlaying = true,
                resolvingWindow = true, globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )
        engine.submit(PlaybackEvent.SeekToIndex(7))
        assertEquals(7, engine.state.pendingJumpIndex)
        val cmds = engine.submit(PlaybackEvent.ResolveFinished(0, engine.state.trackGeneration))
        val jump = cmds.filterIsInstance<PlaybackCommand.RequestResolveAndJump>().single()
        assertEquals(7, jump.index)
        assertNull(engine.state.pendingJumpIndex, "drain 先清字段再重入")
        assertFalse(cmds.any { it is PlaybackCommand.RequestResolveWindow })
        assertFalse(engine.state.resolvingWindow)
    }

    @Test
    fun drainFallsBackToPendingResolveCenterWhenNoJump() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.BAIDU, 20)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 5, currentTrack = tracks[5],
                resolvingWindow = true, pendingResolveCenter = 9,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )
        val cmds = engine.submit(PlaybackEvent.ResolveFinished(0, 0))
        assertEquals(9, cmds.filterIsInstance<PlaybackCommand.RequestResolveWindow>().single().center)
        assertNull(engine.state.pendingResolveCenter)
    }

    @Test
    fun resolveFailurePausesAndEmitsLimitedFidsMessageWithoutLoginCacheClear() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 16)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 5, currentTrack = tracks[5],
                resolvingWindow = true, isPlaying = true, globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )
        val cmds = engine.submit(PlaybackEvent.ResolveJumpFailed(0, 0, "", setOf("f5")))
        assertEquals(PlaybackCommand.PauseReason.RESOLVE_FAILED,
            cmds.filterIsInstance<PlaybackCommand.Pause>().single().reason)
        assertTrue(cmds.filterIsInstance<PlaybackCommand.EmitError>().single().message.contains("23018"))
        assertTrue(cmds.none { it is PlaybackCommand.ClearLinkCache })
        assertTrue(cmds.none { it is PlaybackCommand.RequestResolveAndJump }, "不做自动重试")
    }

    @Test
    fun jumpSuccessAppliesPickResumeAndRestoresPlaybackWillingness() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 16)
        val state = PlaybackState(
            playlist = tracks, currentIndex = 0, currentTrack = tracks[0],
            trackPositions = mapOf("f5" to 66_000L),
            trackStates = mapOf("f5" to com.tingbook.shared.model.TrackPlayState(66_000L, false)),
            resolvingWindow = true, isPlaying = false, resumeAfterPlaceholderResolve = true,
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        val updated = tracks.toMutableList().also { it[5] = it[5].copy(path = "https://dl.test/f5") }
        val (next, cmds) = PlaybackDecisionEngine.reduce(
            state,
            PlaybackEvent.ResolveJumpSucceeded(
                0, 0, 5, updated, listOf(5), ResolveResult(mapOf("f5" to "https://dl.test/f5"))
            )
        )
        assertEquals(5, next.currentIndex)
        assertEquals(66_000L, next.pendingResumeMs)
        assertFalse(next.resumeAfterPlaceholderResolve)
        assertTrue(cmds.any { it is PlaybackCommand.ReplaceItems && it.indices == listOf(5) })
        val seek = cmds.filterIsInstance<PlaybackCommand.SeekTo>().single()
        assertEquals(5, seek.index)
        assertEquals(66_000L, seek.positionMs)
        assertTrue(cmds.contains(PlaybackCommand.Play))
    }

    @Test
    fun retryResolveClearsWindowCacheAndUsesCurrentTrackIndex() {
        val original = P4RegressionFixtures.netDiskTracks(SourceType.QUARK, 20)
        val placeholders = original.map { it.copy(path = PlaybackRules.placeholderFor(it.path)) }
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = placeholders, currentIndex = 7, currentTrack = placeholders[7],
                lastQuarkTracks = original, lastQuarkIndex = 0,
                lastRemoteSource = SourceType.QUARK, error = "旧错误",
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )
        val cmds = engine.submit(PlaybackEvent.RetryResolve)
        assertEquals(7, engine.state.currentIndex)
        assertNull(engine.state.error)
        assertTrue(cmds.any { it is PlaybackCommand.ClearError })
        val clear = cmds.filterIsInstance<PlaybackCommand.ClearLinkCache>().single()
        assertEquals(13, clear.keys.size) // windowRange(7,19) = 5..19
        assertTrue(clear.keys.contains("f7"))
        assertEquals(7, cmds.filterIsInstance<PlaybackCommand.RequestResolveWindow>().single().center)
        assertEquals(engine.state.playGeneration,
            cmds.filterIsInstance<PlaybackCommand.RequestResolveWindow>().single().playGeneration)
    }

    @Test
    fun staleGenerationResolveResultsAreIgnored() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 16)
        val engine = PlaybackDecisionEngine(
            PlaybackState(playlist = tracks, currentIndex = 5, currentTrack = tracks[5],
                playGeneration = 3, trackGeneration = 2, resolvingWindow = true)
        )
        val (s1, c1) = PlaybackDecisionEngine.reduce(
            engine.state, PlaybackEvent.ResolveWindowFailed(2, 2, "old", emptySet())
        )
        assertTrue(c1.isEmpty())
        assertTrue(s1.resolvingWindow)
        val (s2, c2) = PlaybackDecisionEngine.reduce(
            engine.state, PlaybackEvent.ResolveFinished(2, 2)
        )
        assertTrue(c2.isEmpty())
        assertTrue(s2.resolvingWindow)
    }
}
