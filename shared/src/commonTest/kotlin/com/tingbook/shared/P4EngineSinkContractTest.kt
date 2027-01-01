package com.tingbook.shared

import com.tingbook.shared.playback.decision.EngineSink
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** §6.3 / T04：EngineSink 契约、keepPlayState 与暂停原因 */
class P4EngineSinkContractTest {

    @Test
    fun engineSinkHasOnlyPurePlatformNeutralMethods() {
        val methods = EngineSink::class.java.declaredMethods.map { it.name }.toSet()
        assertEquals(
            setOf("loadPlaylist", "seekTo", "replaceItems", "pause", "play", "setSpeed", "setAudioFocus",
                "clearError", "onError"),
            methods
        )
        val paramTypes = EngineSink::class.java.declaredMethods.flatMap { it.parameterTypes.toList() }
        assertTrue(paramTypes.none { it.name.contains("media3") || it.name.contains("videolan") })
    }

    @Test
    fun keepPlayStateHoldsPlayingAndPausedAcrossSwitches() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val playing = PlaybackState(
            playlist = tracks, currentIndex = 0, currentTrack = tracks[0], isPlaying = true,
            globalSkip = P4RegressionFixtures.DEFAULT_SKIP
        )
        val (_, playingCmds) = PlaybackDecisionEngine.reduce(playing, PlaybackEvent.Next)
        assertTrue(playingCmds.filterIsInstance<PlaybackCommand.SeekTo>().all { it.keepPlaying })

        val paused = playing.copy(isPlaying = false)
        val (_, pausedCmds) = PlaybackDecisionEngine.reduce(paused, PlaybackEvent.Previous)
        assertTrue(pausedCmds.isEmpty() || pausedCmds.filterIsInstance<PlaybackCommand.SeekTo>().all { !it.keepPlaying })
    }

    @Test
    fun fakeSinkReceivesFullCommandSequence() {
        val sink = FakeEngineSink()
        val tracks = P4RegressionFixtures.localTracks(3)
        sink.loadPlaylist(PlaybackCommand.LoadPlaylist(tracks, 0, 0L, true))
        sink.play()
        sink.setSpeed(1.25f)
        sink.setAudioFocus(false)
        sink.seekTo(PlaybackCommand.SeekTo(1, 30_000L, true))
        sink.replaceItems(PlaybackCommand.ReplaceItems(listOf(2), listOf(tracks[2])))
        sink.pause(PlaybackCommand.PauseReason.PLACEHOLDER_GUARD)
        sink.onError("error")
        sink.clearError()
        assertEquals(9, sink.events.size)
        assertEquals("pause:PLACEHOLDER_GUARD", sink.events[6])
        assertEquals("error:error", sink.events[7])
        assertEquals("clearError", sink.events[8])
    }

    @Test
    fun allPauseReasonsAreCovered() {
        val reasons = PlaybackCommand.PauseReason.values().toSet()
        assertEquals(
            setOf(
                PlaybackCommand.PauseReason.PLACEHOLDER_GUARD,
                PlaybackCommand.PauseReason.SLEEP_STOP,
                PlaybackCommand.PauseReason.RESOLVE_FAILED,
                PlaybackCommand.PauseReason.USER,
                PlaybackCommand.PauseReason.ENGINE
            ),
            reasons
        )
    }
}
