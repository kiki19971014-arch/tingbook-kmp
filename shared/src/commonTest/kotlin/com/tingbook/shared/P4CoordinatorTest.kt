package com.tingbook.shared

import com.tingbook.shared.model.SourceType
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackCoordinator
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackRules
import com.tingbook.shared.remote.ResolveResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class P4CoordinatorTest {

    private fun coordinator(
        services: FakePlaybackServices = FakePlaybackServices()
    ): Triple<PlaybackCoordinator, FakeEngineSink, FakePlaybackServices> {
        val sink = FakeEngineSink()
        val coord = PlaybackCoordinator(sink, services, CoroutineScope(Dispatchers.Unconfined))
        return Triple(coord, sink, services)
    }

    @Test
    fun localPlayBookDispatchesLoadPlaylistAndConfigSync() {
        val services = FakePlaybackServices().apply {
            skip = com.tingbook.shared.model.SkipSettings(false, 10, false, 10)
            bookSkip = com.tingbook.shared.model.SkipSettings(true, 5, true, 5)
            speed = 1.5f
        }
        val (coord, sink, _) = coordinator(services)
        coord.onEvent(PlaybackEvent.PlayBook(P4RegressionFixtures.localTracks(3), 1))
        assertEquals("t1", coord.state.currentTrack?.id)
        assertEquals(1.5f, coord.state.speed)
        assertEquals(com.tingbook.shared.model.SkipSettings(true, 5, true, 5),
            com.tingbook.shared.playback.decision.PlaybackRules.effectiveSkip(coord.state))
        assertTrue(sink.events.any { it.startsWith("load:1:0:") })
        assertTrue(sink.events.contains("speed:1.5"))
    }

    @Test
    fun remotePlayBookWindowSuccessLoadsResolvedPlaylist() {
        val (coord, sink, _) = coordinator()
        coord.onEvent(PlaybackEvent.PlayBook(P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 15), 0))
        assertEquals(0, coord.state.currentIndex)
        assertTrue(sink.events.any { it.startsWith("load:0:0:") })
        assertTrue(coord.state.playlist.isNotEmpty())
        assertTrue(coord.state.playlist.take(11).none { PlaybackRules.isPlaceholder(it) })
        assertTrue(coord.state.playlist.drop(11).all { PlaybackRules.isPlaceholder(it) })
    }

    @Test
    fun remoteResolveFailurePausesAndEmitsErrorWithoutRetryOrCacheClear() {
        val (coord, sink, services) = coordinator(FakePlaybackServices { _, _, _ ->
            Result.success(ResolveResult(reason = "登录失效"))
        })
        coord.onEvent(PlaybackEvent.PlayBook(P4RegressionFixtures.placeholderTracks(SourceType.BAIDU, 12), 0))
        assertTrue(sink.events.any { it == "pause:RESOLVE_FAILED" })
        assertTrue(sink.events.any { it.startsWith("error:") && it.contains("百度网盘") })
        assertTrue(services.clearedLinkCache.isEmpty())
        assertTrue(sink.events.count { it.startsWith("error:") } == 1, "不做自动重试")
    }

    @Test
    fun staleGenerationResolveResultIsDiscarded() {
        val gate = CompletableDeferred<Result<ResolveResult>>()
        var calls = 0
        val services = FakePlaybackServices { paths, _, _ ->
            calls++
            if (calls == 1) gate.await()
            else Result.success(ResolveResult(paths.associateWith { "https://dl.test/$it" }))
        }
        val (coord, sink, _) = coordinator(services)
        val oldTracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 15, bookId = "book-old")
        coord.onEvent(PlaybackEvent.PlayBook(oldTracks, 0))
        val newTracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 15, bookId = "book-new")
        coord.onEvent(PlaybackEvent.PlayBook(newTracks, 0))
        val newGen = coord.state.playGeneration
        gate.complete(Result.success(ResolveResult(oldTracks.map { it.path to "https://dl.test/old" }.toMap())))
        assertEquals(newGen, coord.state.playGeneration)
        assertEquals("book-new", coord.state.currentBookId)
        assertTrue(coord.state.playlist.all { it.bookId == "book-new" })
        assertTrue(sink.events.none { it.startsWith("error:") }, "旧代次错误不得污染新书")
    }

    @Test
    fun configCommandsDispatchToSinkAndServices() {
        val (coord, sink, services) = coordinator()
        coord.onEvent(PlaybackEvent.SetSpeed(4f))
        assertEquals(3f, coord.state.speed)
        assertTrue(sink.events.contains("speed:3.0"))
        coord.onEvent(PlaybackEvent.SetAudioFocus(false))
        assertTrue(sink.events.contains("focus:false"))
        assertEquals(listOf(false), services.audioFocus)
        coord.onEvent(PlaybackEvent.UpdateGlobalSkip(com.tingbook.shared.model.SkipSettings(false, 10, false, 10)))
        assertEquals(1, services.globalSkipWrites.size)
    }

    @Test
    fun placeholderJumpSuccessReplacesItemsAndRestoresPlay() {
        val (coord, sink, _) = coordinator()
        val tracks = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 15)
        coord.onEvent(PlaybackEvent.PlayBook(tracks, 0))
        coord.onEvent(PlaybackEvent.EnginePlayingChanged(true))
        // 直接构造占位守卫事件序列（跳转代次由引擎维护）
        val start = coord.state.copy(
            playlist = tracks, currentIndex = 5, currentTrack = tracks[5],
            playGeneration = coord.state.playGeneration,
            trackGeneration = (coord.state.trackGeneration - 1).coerceAtLeast(0),
            resolvingWindow = false, isPlaying = true
        )
        val (afterGuard, guardCmds) = PlaybackDecisionEngine.reduce(start, PlaybackEvent.MediaItemTransition(5))
        val jump = guardCmds.filterIsInstance<PlaybackCommand.RequestResolveAndJump>().single()
        assertEquals(PlaybackCommand.PauseReason.PLACEHOLDER_GUARD,
            guardCmds.filterIsInstance<PlaybackCommand.Pause>().single().reason)
        assertTrue(afterGuard.resumeAfterPlaceholderResolve)
        coord.onEvent(PlaybackEvent.ResolveWindowStarted(5, jump.playGeneration, jump.trackGeneration))
        val resolved = tracks.toMutableList().also { it[5] = it[5].copy(path = "https://dl.test/f5") }
        coord.onEvent(PlaybackEvent.ResolveJumpSucceeded(
            jump.playGeneration, jump.trackGeneration, 5, resolved, listOf(5),
            ResolveResult(mapOf("f5" to "https://dl.test/f5"))
        ))
        coord.onEvent(PlaybackEvent.ResolveFinished(jump.playGeneration, jump.trackGeneration))
        assertTrue(sink.events.any { it.startsWith("replace:5") })
        assertTrue(sink.events.any { it.startsWith("seek:5") })
        // resumeAfterPlaceholderResolve → Play 的纯归约断言见 P4PlaceholderAndResolveTest
    }
}
