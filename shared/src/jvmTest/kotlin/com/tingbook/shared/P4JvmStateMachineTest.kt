package com.tingbook.shared

import com.tingbook.shared.model.SourceType
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.playback.decision.PlaybackState
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertTrue

/** JVM 长序列随机事件压力：不崩且核心状态不变量恒成立 */
class P4JvmStateMachineTest {

    @Test
    fun longPseudoRandomEventSequencePreservesInvariants() {
        val random = Random(20250525L)
        val tracks = P4RegressionFixtures.localTracks(8)
        val engine = PlaybackDecisionEngine(
            PlaybackState(playlist = tracks, currentIndex = 0, currentTrack = tracks[0],
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP)
        )
        var now = 1_000L
        var prevPlayGen = engine.state.playGeneration
        var prevTrackGen = engine.state.trackGeneration

        repeat(2_000) { step ->
            val event: PlaybackEvent = when (random.nextInt(16)) {
                0 -> PlaybackEvent.Next
                1 -> PlaybackEvent.Previous
                2 -> PlaybackEvent.SeekToIndex(random.nextInt(-2, 10))
                3 -> PlaybackEvent.MediaItemTransition(random.nextInt(-1, 9))
                4 -> PlaybackEvent.AutoAdvanced(random.nextInt(0, 8), random.nextInt(0, 600_000).toLong())
                5 -> PlaybackEvent.ManualSwitch(random.nextInt(0, 8), random.nextInt(0, 600_000).toLong())
                6 -> PlaybackEvent.EngineCompleted(random.nextInt(0, 8))
                7 -> PlaybackEvent.EngineError("err-$step", random.nextBoolean())
                8 -> PlaybackEvent.SetSpeed(random.nextInt(0, 6).toFloat())
                9 -> PlaybackEvent.TogglePlay
                10 -> PlaybackEvent.ReplayCurrent
                11 -> PlaybackEvent.FlushProgress
                12 -> PlaybackEvent.SetSleepEpisodes(random.nextInt(0, 12))
                13 -> PlaybackEvent.SkipIntro
                14 -> PlaybackEvent.SkipOutro
                else -> {
                    now += 400L
                    PlaybackEvent.PositionTick(random.nextInt(0, 601_000).toLong(), 600_000L, now)
                }
            }
            val pendingBefore = engine.state.pendingResumeMs > 0L
            val cmds = engine.submit(event)
            val st = engine.state
            assertTrue(st.currentIndex == -1 || st.currentIndex in st.playlist.indices, "索引越界: $event")
            assertTrue(st.playGeneration >= prevPlayGen)
            assertTrue(st.trackGeneration >= prevTrackGen)
            prevPlayGen = st.playGeneration
            prevTrackGen = st.trackGeneration

            // pendingResumeMs>0 期间禁止写进度
            if (pendingBefore) {
                assertTrue(cmds.none { it is PlaybackCommand.PersistTrackPosition || it is PlaybackCommand.PersistBookProgress },
                    "pendingResumeMs>0 不得落盘: $event")
            }
            cmds.filterIsInstance<PlaybackCommand.LoadPlaylist>().forEach { load ->
                assertTrue(load.tracks.none { PlaybackRules.isPlaceholder(it) }, "占位地址不得提交引擎")
            }
        }
    }

    @Test
    fun remoteLongSequenceNeverSubmitsPlaceholderToEngine() {
        val random = Random(123456L)
        val original = P4RegressionFixtures.netDiskTracks(SourceType.QUARK, 20)
        val placeholders = original.map { it.copy(path = PlaybackRules.placeholderFor(it.path)) }
        val engine = PlaybackDecisionEngine(
            PlaybackState(playlist = placeholders, currentIndex = 0, currentTrack = placeholders[0],
                lastQuarkTracks = original, lastRemoteSource = SourceType.QUARK,
                globalSkip = P4RegressionFixtures.DEFAULT_SKIP)
        )
        repeat(500) { step ->
            val event: PlaybackEvent = when (random.nextInt(6)) {
                0 -> PlaybackEvent.MediaItemTransition(random.nextInt(0, 20))
                1 -> PlaybackEvent.SeekToIndex(random.nextInt(0, 20))
                2 -> PlaybackEvent.ResolveWindowStarted(0, engine.state.playGeneration, engine.state.trackGeneration)
                3 -> PlaybackEvent.ResolveFinished(0, engine.state.trackGeneration)
                4 -> PlaybackEvent.RetryResolve
                else -> PlaybackEvent.Next
            }
            val cmds = engine.submit(event)
            cmds.filterIsInstance<PlaybackCommand.LoadPlaylist>().forEach { load ->
                assertTrue(load.tracks.none { PlaybackRules.isPlaceholder(it) }, "step=$step 占位提交引擎")
            }
            assertTrue(engine.state.currentIndex in 0..19)
        }
    }
}
