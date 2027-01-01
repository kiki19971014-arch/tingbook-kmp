package com.tingbook.shared

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.TrackPlayState
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.playback.decision.PlaybackState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** §4.2 关键链路一：v5.25 自动切到已听完集不连跳 + 续播唯一入口 */
class P4AutoAdvanceAndResumeTest {

    @Test
    fun autoAdvanceMarksOldCompletedThenTransitionReplaysFromZero() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val state = PlaybackState(
            playlist = tracks, currentIndex = 0, currentTrack = tracks[0], isPlaying = true,
            positionMs = 598_000L, durationMs = 600_000L,
            trackPositions = mapOf("t0" to 598_000L, "t1" to 590_000L),
            trackStates = mapOf("t1" to TrackPlayState(590_000L, completed = true)),
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        val engine = PlaybackDecisionEngine(state)

        // AutoAdvanced：仅持久旧位置 + 标旧集已完成 + 缓存止损钩子
        val advanceCmds = engine.submit(PlaybackEvent.AutoAdvanced(0, 598_000L))
        assertTrue(advanceCmds.any { it is PlaybackCommand.PersistTrackPosition && it.positionMs == 598_000L })
        assertTrue(advanceCmds.any { it is PlaybackCommand.PersistBookProgress })
        assertTrue(advanceCmds.any { it is PlaybackCommand.MarkCompleted && it.trackId == "t0" })
        assertTrue(advanceCmds.any { it is PlaybackCommand.TrimCacheOnEpisodeCompleted })
        assertEquals(0, engine.state.currentIndex)

        // MediaItemTransition 无 reason：completed=true → resume=0，pendingResumeMs 保持 0
        val transCmds = engine.submit(PlaybackEvent.MediaItemTransition(1))
        assertEquals(1, engine.state.currentIndex)
        assertEquals("t1", engine.state.currentTrack?.id)
        assertEquals(0L, engine.state.pendingResumeMs)
        assertFalse(transCmds.any { it is PlaybackCommand.SeekTo })

        // PositionTick 在片头区间：autoSkip 跳片头而非片尾连跳
        val tickCmds = engine.submit(PlaybackEvent.PositionTick(1_000L, 600_000L, 10_000L))
        val seek = tickCmds.filterIsInstance<PlaybackCommand.SeekTo>().firstOrNull()
        assertEquals(45_000L, seek?.positionMs)
        assertEquals(1, engine.state.currentIndex)
    }

    @Test
    fun pendingResumeBlocksPersistUntilToleranceApplied() {
        val tracks = P4RegressionFixtures.localTracks(2)
        val state = PlaybackState(
            playlist = tracks, currentIndex = 0, currentTrack = tracks[0],
            pendingResumeMs = 120_000L, isPlaying = true,
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        val engine = PlaybackDecisionEngine(state)
        val cmds = engine.submit(PlaybackEvent.PositionTick(0L, 600_000L, 20_000L))
        assertTrue(cmds.none { it is PlaybackCommand.PersistTrackPosition })
        assertTrue(cmds.none { it is PlaybackCommand.PersistBookProgress })
        assertTrue(cmds.any { it is PlaybackCommand.SeekTo && it.positionMs == 120_000L })
        assertEquals(0L, engine.state.pendingResumeMs)
        assertTrue(engine.state.introSkipped)
    }

    @Test
    fun applyPendingResumeWithinToleranceDoesNotSeek() {
        val tracks = P4RegressionFixtures.localTracks(2)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 0, currentTrack = tracks[0],
                pendingResumeMs = 120_000L, globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )
        val cmds = engine.submit(PlaybackEvent.EngineReady(120_500L, 600_000L))
        assertTrue(cmds.none { it is PlaybackCommand.SeekTo })
        assertEquals(0L, engine.state.pendingResumeMs)
    }

    @Test
    fun manualPickVsStartFromProgressAndCompletedReplay() {
        val tracks = P4RegressionFixtures.localTracks(2)
        val state = PlaybackState(
            trackPositions = mapOf("t1" to 200_000L),
            trackStates = mapOf("t1" to TrackPlayState(200_000L, completed = false)),
            progressMap = mapOf("book1" to ListenProgress("book1", "t1", 1, 200_000L, 1L)),
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        val (manual, manualCmds) = PlaybackDecisionEngine.reduce(
            state, PlaybackEvent.PlayBook(tracks, 1, manualPick = true)
        )
        assertEquals(200_000L, manual.pendingResumeMs)
        assertTrue(manualCmds.filterIsInstance<PlaybackCommand.LoadPlaylist>().single().resumeMs == 200_000L)

        val completed = state.copy(trackStates = mapOf("t1" to TrackPlayState(200_000L, completed = true)))
        val (replay, _) = PlaybackDecisionEngine.reduce(
            completed, PlaybackEvent.PlayBook(tracks, 1, manualPick = true)
        )
        assertEquals(0L, replay.pendingResumeMs)
        assertEquals("t1", replay.suppressResumeTrackId)
    }

    @Test
    fun manualSwitchAndNextWithoutOutroNeverMarkCompleted() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 0, currentTrack = tracks[0],
                positionMs = 100_000L, isPlaying = true, globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )
        val cmds = engine.submit(PlaybackEvent.ManualSwitch(0, 100_000L)) +
            engine.submit(PlaybackEvent.Next)
        assertTrue(cmds.none { it is PlaybackCommand.MarkCompleted })
        assertTrue(cmds.any { it is PlaybackCommand.PersistTrackPosition && it.positionMs == 100_000L })
        assertEquals(1, engine.state.currentIndex)

        // 片尾自动跳过（outroTriggered=true）→ 标完成并切下一集
        val outroCmds = engine.submit(PlaybackEvent.PositionTick(575_000L, 600_000L, 30_000L))
        assertTrue(outroCmds.any { it is PlaybackCommand.MarkCompleted && it.trackId == "t1" })
        assertFalse(engine.state.outroTriggered)
        assertEquals(2, engine.state.currentIndex)
    }

    @Test
    fun engineCompletedMarksLastTrackAndThreeSecondsThrottle() {
        val tracks = P4RegressionFixtures.localTracks(2)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 1, currentTrack = tracks[1],
                positionMs = 590_000L, durationMs = 600_000L,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP
            )
        )
        val cmds = engine.submit(PlaybackEvent.EngineCompleted(1))
        assertTrue(cmds.any { it is PlaybackCommand.MarkCompleted && it.trackId == "t1" })
        assertTrue(engine.state.trackStates.getValue("t1").completed)

        val tickA = engine.submit(PlaybackEvent.PositionTick(300_000L, 600_000L, 100_000L))
        assertTrue(tickA.any { it is PlaybackCommand.PersistTrackPosition })
        val tickB = engine.submit(PlaybackEvent.PositionTick(302_000L, 600_000L, 101_000L))
        assertTrue(tickB.none { it is PlaybackCommand.PersistTrackPosition }, "3s 限频")
        assertTrue(PlaybackRules.resumeMsFor("t1", engine.state) == 0L)
    }
}
