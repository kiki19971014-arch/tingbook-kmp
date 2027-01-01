package com.tingbook.shared

import com.tingbook.shared.model.SourceType
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.playback.decision.PlaybackState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** T05 / QA 边界：空列表、越界 index、重复 PlayBook、乱序 ResolveFinished、损坏缓存 */
class P4QaBoundaryTest {

    @Test
    fun emptyPlaylistAndOutOfBoundsEventsAreSafe() {
        val engine = PlaybackDecisionEngine()
        val safeEvents: List<PlaybackEvent> = listOf(
            PlaybackEvent.Next, PlaybackEvent.Previous, PlaybackEvent.ReplayCurrent,
            PlaybackEvent.SeekToIndex(0), PlaybackEvent.SeekTo(5_000L),
            PlaybackEvent.MediaItemTransition(0), PlaybackEvent.AutoAdvanced(0, 1_000L),
            PlaybackEvent.ManualSwitch(0, 1_000L), PlaybackEvent.EngineCompleted(0),
            PlaybackEvent.FlushProgress, PlaybackEvent.RetryResolve,
            PlaybackEvent.PositionTick(1_000L, 0L, 1_000L)
        )
        safeEvents.forEach { event ->
            val cmds = engine.submit(event)
            assertTrue(cmds.none { it is PlaybackCommand.MarkCompleted }, "空列表不标完成: $event")
            assertTrue(cmds.none { it is PlaybackCommand.PersistTrackPosition }, "空列表不写进度: $event")
        }
        assertEquals(-1, engine.state.currentIndex)
    }

    @Test
    fun repeatedPlayBookAlwaysIncrementsGenerationsAndClearsQueue() {
        val tracks = P4RegressionFixtures.localTracks(2)
        val engine = PlaybackDecisionEngine(
            PlaybackState(resolvingWindow = true, pendingJumpIndex = 3, pendingResolveCenter = 2,
                resumeAfterPlaceholderResolve = true, error = "old")
        )
        repeat(3) { engine.submit(PlaybackEvent.PlayBook(tracks, 0)) }
        assertEquals(3, engine.state.playGeneration)
        assertEquals(3, engine.state.trackGeneration)
        assertFalse(engine.state.resolvingWindow)
        assertEquals(null, engine.state.pendingJumpIndex)
        assertEquals(null, engine.state.pendingResolveCenter)
        assertFalse(engine.state.resumeAfterPlaceholderResolve)
        assertEquals(null, engine.state.error)
    }

    @Test
    fun outOfOrderResolveFinishedCannotDrainNewGeneration() {
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 16)
        val engine = PlaybackDecisionEngine(
            PlaybackState(playlist = tracks, currentIndex = 0, currentTrack = tracks[0],
                resolvingWindow = true, pendingJumpIndex = 5)
        )
        engine.submit(PlaybackEvent.PlayBook(tracks, 0)) // playGeneration -> 2
        val cmds = engine.submit(PlaybackEvent.ResolveFinished(1, 0))
        assertTrue(cmds.isEmpty())
        assertFalse(engine.state.resolvingWindow)
        assertEquals(null, engine.state.pendingJumpIndex, "切书已清空旧队列")
    }

    @Test
    fun corruptProgressAndWindowRangeEdgeCases() {
        assertEquals(0..-1, PlaybackRules.windowRange(0, -1))
        assertEquals(0..0, PlaybackRules.windowRange(-5, 0))
        assertEquals(0..10, PlaybackRules.windowRange(0, 100))
        assertEquals(118..100, PlaybackRules.windowRange(120, 100))
        val tracks = P4RegressionFixtures.localTracks(2)
        val state = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 0, currentTrack = tracks[0],
                durationMs = -1L, globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )
        val cmds = state.submit(PlaybackEvent.PositionTick(10L, -1L, 10_000L))
        assertTrue(cmds.none { it is PlaybackCommand.SeekTo }, "未知时长不钳制、不自动跳过")
    }

    @Test
    fun negativeAndExtremeValuesAreClamped() {
        val engine = PlaybackDecisionEngine(PlaybackState(globalSkip = P4RegressionFixtures.DEFAULT_SKIP))
        engine.submit(PlaybackEvent.SeekTo(-500L))
        assertEquals(0L, engine.state.positionMs)
        engine.submit(PlaybackEvent.SetSleepEpisodes(-3))
        assertEquals(1, engine.state.sleepEpisodesLeft)
        engine.submit(PlaybackEvent.SetSleepMinutes(999, 0L))
        assertEquals(180 * 60_000L, engine.state.sleepRemainingMs)
        engine.submit(PlaybackEvent.SetSpeed(0f))
        assertEquals(1f, engine.state.speed)
    }
}
