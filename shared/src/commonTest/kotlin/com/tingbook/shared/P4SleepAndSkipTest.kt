package com.tingbook.shared

import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.playback.decision.PlaybackState
import com.tingbook.shared.playback.decision.SleepMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** T04：睡眠三模式、片头片尾跳过守卫与倍速钳制 */
class P4SleepAndSkipTest {

    @Test
    fun currentEpisodeSleepGuardResetsOutroTriggered() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 0, currentTrack = tracks[0], isPlaying = true,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP,
                sleepMode = SleepMode.CURRENT_EPISODE
            )
        )
        val cmds = engine.submit(PlaybackEvent.PositionTick(575_000L, 600_000L, 100_000L))
        assertTrue(cmds.any { it is PlaybackCommand.Pause && it.reason == PlaybackCommand.PauseReason.SLEEP_STOP })
        assertFalse(engine.state.outroTriggered, "睡眠守卫拦截时 outroTriggered 必须复位")
        assertEquals(SleepMode.OFF, engine.state.sleepMode)
        assertEquals(0, engine.state.currentIndex)
        assertTrue(cmds.none { it is PlaybackCommand.SeekTo })
    }

    @Test
    fun episodeSleepDecrementsAndStopsExactlyOnce() {
        val tracks = P4RegressionFixtures.localTracks(5)
        val engine = PlaybackDecisionEngine(
            PlaybackState(
                playlist = tracks, currentIndex = 0, currentTrack = tracks[0], isPlaying = true,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP,
                sleepMode = SleepMode.EPISODES, sleepEpisodesLeft = 2
            )
        )
        engine.submit(PlaybackEvent.Next)
        val c1 = engine.submit(PlaybackEvent.MediaItemTransition(1))
        assertEquals(1, engine.state.sleepEpisodesLeft)
        assertTrue(c1.none { it is PlaybackCommand.Pause })

        engine.submit(PlaybackEvent.Next)
        val c2 = engine.submit(PlaybackEvent.MediaItemTransition(2))
        assertEquals(0, engine.state.sleepEpisodesLeft)
        assertEquals(SleepMode.OFF, engine.state.sleepMode)
        assertTrue(c2.any { it is PlaybackCommand.Pause && it.reason == PlaybackCommand.PauseReason.SLEEP_STOP })
        assertTrue(PlaybackRules.sleepStopsOnSwitch(
            engine.state.copy(sleepMode = SleepMode.EPISODES, sleepEpisodesLeft = 1)
        ))
    }

    @Test
    fun minutesSleepTicksDownAndCancels() {
        val engine = PlaybackDecisionEngine(
            PlaybackState(sleepMode = SleepMode.MINUTES, sleepEndAtMs = 305_000L, sleepRemainingMs = 300_000L)
        )
        val c1 = engine.submit(PlaybackEvent.PositionTick(1_000L, 600_000L, 100_000L))
        assertEquals(205_000L, engine.state.sleepRemainingMs)
        assertTrue(c1.none { it is PlaybackCommand.Pause })
        val c2 = engine.submit(PlaybackEvent.PositionTick(2_000L, 600_000L, 310_000L))
        assertEquals(SleepMode.OFF, engine.state.sleepMode)
        assertTrue(c2.any { it is PlaybackCommand.Pause && it.reason == PlaybackCommand.PauseReason.SLEEP_STOP })
    }

    @Test
    fun cancelSleepInvalidatesPlaceholderResumeWillingness() {
        val engine = PlaybackDecisionEngine(
            PlaybackState(resumeAfterPlaceholderResolve = true, sleepMode = SleepMode.CURRENT_EPISODE)
        )
        engine.submit(PlaybackEvent.CancelSleep)
        assertFalse(engine.state.resumeAfterPlaceholderResolve)
        assertEquals(SleepMode.OFF, engine.state.sleepMode)
    }

    @Test
    fun introAutoSkipReturnsBeforeOutroCheckAndRespectsSettings() {
        val tracks = P4RegressionFixtures.localTracks(2)
        val state = PlaybackState(
            playlist = tracks, currentIndex = 0, currentTrack = tracks[0], isPlaying = true,
            globalSkip = SkipSettings(true, 45, true, 30)
        )
        val engine = PlaybackDecisionEngine(state)
        val c1 = engine.submit(PlaybackEvent.PositionTick(1_000L, 600_000L, 10_000L))
        val seeks = c1.filterIsInstance<PlaybackCommand.SeekTo>()
        assertEquals(1, seeks.size)
        assertEquals(45_000L, seeks.single().positionMs)
        assertTrue(engine.state.introSkipped)
        assertFalse(engine.state.outroTriggered)

        val noSkip = PlaybackDecisionEngine(state.copy(globalSkip = P4RegressionFixtures.NO_SKIP))
        val c2 = noSkip.submit(PlaybackEvent.PositionTick(1_000L, 600_000L, 10_000L))
        assertTrue(c2.none { it is PlaybackCommand.SeekTo })
    }

    @Test
    fun speedSanitizationAndManualSkipCommands() {
        val engine = PlaybackDecisionEngine(
            PlaybackState(durationMs = 600_000L, globalSkip = P4RegressionFixtures.DEFAULT_SKIP)
        )
        engine.submit(PlaybackEvent.SetSpeed(Float.POSITIVE_INFINITY))
        assertEquals(1f, engine.state.speed)
        engine.submit(PlaybackEvent.SetSpeed(2.5f))
        assertEquals(2.5f, engine.state.speed)
        val intro = engine.submit(PlaybackEvent.SkipIntro)
        assertTrue(intro.any { it is PlaybackCommand.SeekTo && it.positionMs == 45_000L })
        val outro = engine.submit(PlaybackEvent.SkipOutro)
        assertTrue(outro.any { it is PlaybackCommand.SeekTo && it.positionMs == 570_000L })
    }
}
