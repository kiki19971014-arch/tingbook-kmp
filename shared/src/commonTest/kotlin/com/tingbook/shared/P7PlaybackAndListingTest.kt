package com.tingbook.shared

import com.tingbook.shared.model.SourceType
import com.tingbook.shared.net.HttpClientFactory
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackState
import com.tingbook.shared.remote.BaiduSource
import com.tingbook.shared.remote.QuarkSource
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineConfig
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** P7 真机修复回归：PlayBook 启动播放 + 网盘列目录共享 HttpClient */
class P7PlaybackAndListingTest {

    @AfterTest
    fun tearDown() = P2MockSupport.reset()

    @Test
    fun localPlayBookStartsPlayingAndLoadPlaylistKeepsPlaying() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val engine = PlaybackDecisionEngine(PlaybackState(globalSkip = P4RegressionFixtures.NO_SKIP))
        val commands = engine.submit(PlaybackEvent.PlayBook(tracks, 1))

        assertTrue(engine.state.isPlaying, "PlayBook 后必须进入播放态，否则 VLC 只装载不 play()")
        val load = commands.filterIsInstance<PlaybackCommand.LoadPlaylist>().single()
        assertEquals(1, load.startIndex)
        assertTrue(load.keepPlaying, "本地分支 LoadPlaylist.keepPlaying 必须为 true")
    }

    @Test
    fun remotePlayBookResolveWindowSucceededKeepsPlaying() {
        val placeholders = P4RegressionFixtures.placeholderTracks(SourceType.QUARK, 12)
        val engine = PlaybackDecisionEngine(PlaybackState(globalSkip = P4RegressionFixtures.NO_SKIP))
        val initial = engine.submit(PlaybackEvent.PlayBook(placeholders, 0))
        assertTrue(engine.state.isPlaying)
        assertTrue(initial.none { it is PlaybackCommand.LoadPlaylist }, "占位 URL 绝不直接提交给引擎")
        val req = initial.filterIsInstance<PlaybackCommand.RequestResolveWindow>().single()

        val resolved = placeholders.toMutableList().also { it[0] = it[0].copy(path = "https://dl.test/f0") }
        val after = engine.submit(
            PlaybackEvent.ResolveWindowSucceeded(req.playGeneration, req.trackGeneration, resolved, listOf(0))
        )
        assertTrue(engine.state.isPlaying)
        val load = after.filterIsInstance<PlaybackCommand.LoadPlaylist>().single()
        assertEquals(0, load.startIndex)
        assertTrue(load.keepPlaying, "网盘 ResolveWindowSucceeded 后 LoadPlaylist.keepPlaying 必须为 true")
    }

    @Test
    fun togglePlayAfterPlayBookStillPausesThenResumes() {
        val tracks = P4RegressionFixtures.localTracks(2)
        val engine = PlaybackDecisionEngine(PlaybackState(globalSkip = P4RegressionFixtures.NO_SKIP))
        engine.submit(PlaybackEvent.PlayBook(tracks, 0))
        assertTrue(engine.state.isPlaying)

        val pause = engine.submit(PlaybackEvent.TogglePlay)
        assertEquals(1, pause.filterIsInstance<PlaybackCommand.Pause>().size)
        assertFalse(engine.state.isPlaying)

        val resume = engine.submit(PlaybackEvent.TogglePlay)
        assertEquals(1, resume.filterIsInstance<PlaybackCommand.Play>().size)
        assertTrue(engine.state.isPlaying)
    }

    @Test
    fun quarkAndBaiduListReuseOneHttpClientPerInstance() = runTestCompatible {
        var created = 0
        HttpClientFactory.engineFactoryOverride = object : HttpClientEngineFactory<HttpClientEngineConfig> {
            override fun create(block: HttpClientEngineConfig.() -> Unit): HttpClientEngine {
                created++
                return MockEngine { request ->
                    val body = if (request.url.toString().contains("pan.baidu.com"))
                        P2RegressionFixtures.BAIDU_LIST_OK
                    else P2RegressionFixtures.QUARK_LIST_OK
                    respond(body)
                }
            }
        }

        val quark = QuarkSource(P2RegressionFixtures.QUARK_COOKIE)
        repeat(3) { assertTrue(quark.list("0").isSuccess) }
        assertEquals(1, created, "QuarkSource.list 多次调用应复用同一个 HttpClient")
        quark.close()

        val baidu = BaiduSource("BDUSS=test")
        repeat(3) { assertTrue(baidu.list("/听书").isSuccess) }
        assertEquals(2, created, "BaiduSource 实例应只创建一个共享 HttpClient")
        baidu.close()
    }
}
