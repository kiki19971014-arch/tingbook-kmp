package com.tingbook.shared

import com.tingbook.shared.model.SourceType
import com.tingbook.shared.playback.RemoteProfile
import com.tingbook.shared.playback.VlcOptions
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackDecisionEngine
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.PlaybackState
import com.tingbook.shared.remote.ResolveResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** T04 / §6.4：iOS 全量 MobileVLCKit 契约——VlcOptions 唯一媒体选项来源 */
class P4IosVlcKitContractTest {

    @Test
    fun vlcOptionsIsSingleMediaOptionSourceForNetworkSnapshot() {
        val headers = RemoteProfile.headers(SourceType.QUARK, cookieOverride = "pus=1; puus=2")
        val ua = headers["user-agent"] ?: RemoteProfile.ua(SourceType.QUARK)
        val referer = headers["Referer"].orEmpty()
        val cookie = headers["Cookie"].orEmpty()
        val result = ResolveResult(
            urls = mapOf("f1" to "https://dl.quark.cn/1"),
            uaByFid = mapOf("f1" to ua),
            cookieByFid = mapOf("f1" to cookie)
        )
        assertEquals("https://dl.quark.cn/1", result.urls["f1"])
        val options = VlcOptions.mediaOptionsForNetwork(
            ua = result.uaByFid.getValue("f1"),
            referer = referer,
            cookie = result.cookieByFid.getValue("f1")
        )
        assertTrue(options.contains(":http-user-agent=$ua"))
        assertTrue(options.contains(":http-referrer=$referer"))
        assertTrue(options.contains(":http-cookies=$cookie"))
        assertTrue(options.contains(":http-forward-cookies"))
        assertTrue(options.contains(":network-caching=1500"))
        assertEquals(listOf("--no-video", "--audio-time-stretch", "--no-media-library"), VlcOptions.libVlcOptions())
        assertTrue(VlcOptions.mediaOptionsForLocal().isEmpty())
    }

    @Test
    fun baiduPlaybackUaAndHeadersRemainIsolated() {
        assertEquals("pan.baidu.com", RemoteProfile.PAN_UA)
        val headers = RemoteProfile.headers(SourceType.BAIDU, cookieOverride = "BDUSS=abc")
        assertEquals("pan.baidu.com", RemoteProfile.ua(SourceType.BAIDU))
        assertEquals("https://pan.baidu.com/", headers["Referer"])
        assertEquals("BDUSS=abc", headers["Cookie"])
        assertEquals("XMLHttpRequest", headers["X-Requested-With"])
    }

    @Test
    fun stateMachineCommandsArePlatformNeutralForVlcKitSink() {
        val tracks = P4RegressionFixtures.localTracks(3)
        val engine = PlaybackDecisionEngine(PlaybackState(globalSkip = P4RegressionFixtures.NO_SKIP))
        val commands = engine.submit(PlaybackEvent.PlayBook(tracks, 0))
        val typeNames = commands.map { it::class.java.name }
        assertTrue(typeNames.all { it.startsWith("com.tingbook.shared.playback.decision.PlaybackCommand") })
        assertTrue(commands.any { it is PlaybackCommand.LoadPlaylist })
        assertTrue(commands.none { it is PlaybackCommand.RequestResolveWindow })
    }
}
