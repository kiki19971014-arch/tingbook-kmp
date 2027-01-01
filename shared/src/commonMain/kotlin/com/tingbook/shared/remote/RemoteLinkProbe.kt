package com.tingbook.shared.remote

import com.tingbook.shared.codec.Hex
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.net.HttpClientFactory
import com.tingbook.shared.playback.RemoteProfile
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable

/**
 * 直链内容嗅探：用与换链相同的凭据对直链发 Range 请求只读前 4KB，
 * 通过魔数判断真实内容（魔数优先于 Content-Type），区分鉴权验证页与容器不支持。
 */
object RemoteLinkProbe {

    sealed class Kind(val label: String) {
        object Html : Kind("网页/验证页（鉴权失败）")
        object Json : Kind("接口错误数据")
        object Mp3 : Kind("MP3 音频")
        object Mp4 : Kind("M4A/MP4 音频")
        object Flac : Kind("FLAC 音频")
        object Ogg : Kind("OGG/Opus 音频")
        object Wav : Kind("WAV 音频")
        object Ape : Kind("APE 无损音频（播放器不支持）")
        object Wma : Kind("WMA 音频")
        object Unknown : Kind("未知内容")
        object Failed : Kind("探测失败（网络不可达）")
    }

    data class ProbeResult(
        val kind: Kind,
        val httpCode: Int,
        val contentType: String,
        val isRecognizedAudio: Boolean,
        val headHex: String,
        val wmaTag: Int = -1
    ) {
        val wmaVariant: String get() = when (wmaTag) {
            0x0160 -> "WMA1"
            0x0161 -> "WMA2"
            0x0162 -> "WMA Pro"
            0x0163 -> "WMA Lossless"
            0x000A -> "WMA Voice"
            else -> "未知 WMA 变体(tag=0x${wmaTag.toString(16)})"
        }

        /** 是否是可以正常播放的音频格式 */
        val playable: Boolean get() = kind in setOf(Kind.Mp3, Kind.Mp4, Kind.Flac, Kind.Ogg, Kind.Wav)
    }

    private const val PROBE_BYTES = 4096
    private val WMA_TAGS = setOf(0x0160, 0x0161, 0x0162, 0x0163, 0x000A)
    private val STREAM_PROPS_GUID = byteArrayOf(
        0x91.toByte(), 0x07, 0xDC.toByte(), 0xB7.toByte(), 0xB7.toByte(), 0xA9.toByte(),
        0xCF.toByte(), 0x11, 0x8E.toByte(), 0xE6.toByte(), 0x00, 0xC0.toByte(),
        0x0C, 0x20, 0x53, 0x65
    )

    suspend fun probe(
        url: String,
        source: SourceType,
        cookie: String,
        uaOverride: String? = null
    ): ProbeResult {
        val client = HttpClientFactory.create()
        return try {
            val ua = if (source == SourceType.BAIDU) {
                RemoteProfile.PAN_UA // BAIDU 强制覆盖 UA，即使传了 uaOverride
            } else {
                uaOverride?.takeIf { it.isNotBlank() } ?: RemoteProfile.ua(source)
            }
            val response = client.request(url) {
                method = HttpMethod.Get
                header("Range", "bytes=0-4095")
                header("User-Agent", ua)
                when (source) {
                    SourceType.QUARK -> {
                        if (cookie.isNotBlank()) header("Cookie", cookie)
                        header("Referer", "https://pan.quark.cn/")
                    }
                    SourceType.BAIDU -> {
                        if (cookie.isNotBlank()) header("Cookie", cookie)
                        header("Referer", "https://pan.baidu.com/")
                    }
                    else -> Unit
                }
            }
            val code = response.status.value
            val ct = response.headers["Content-Type"].orEmpty()
            val channel = response.bodyAsChannel()
            val all = try {
                readUpTo(channel, PROBE_BYTES)
            } finally {
                channel.cancel(null)
            }
            val hexBytes = all.copyOfRange(0, minOf(16, all.size))
            val kind = classify(hexBytes, ct)
            val wmaTag = if (kind is Kind.Wma) parseWmaTag(all) else -1
            ProbeResult(
                kind = kind,
                httpCode = code,
                contentType = ct,
                isRecognizedAudio = kind is Kind.Mp3 || kind is Kind.Mp4 || kind is Kind.Flac ||
                    kind is Kind.Ogg || kind is Kind.Wav || kind is Kind.Ape || kind is Kind.Wma,
                headHex = Hex.toUpperHex(hexBytes),
                wmaTag = wmaTag
            )
        } catch (_: Exception) {
            ProbeResult(Kind.Failed, -1, "", false, "")
        } finally {
            client.close()
        }
    }

    /** 限长读取，读满即停止（服务端忽略 Range 返回整文件时不会拉完整文件） */
    internal suspend fun readUpTo(channel: ByteReadChannel, max: Int): ByteArray {
        val out = ByteArray(max)
        var total = 0
        val buffer = ByteArray(8192)
        while (total < max) {
            val n = channel.readAvailable(buffer, 0, minOf(buffer.size, max - total))
            if (n <= 0) break
            buffer.copyInto(out, total, 0, n)
            total += n
        }
        return if (total == max) out else out.copyOf(total)
    }

    private fun classify(b: ByteArray, contentType: String): Kind {
        fun u(i: Int) = b[i].toInt() and 0xFF
        if (b.size >= 3 && u(0) == 0x49 && u(1) == 0x44 && u(2) == 0x33) return Kind.Mp3
        if (b.size >= 2 && u(0) == 0xFF && (u(1) and 0xE0) == 0xE0) return Kind.Mp3
        if (b.size >= 4 && u(0) == 0x66 && u(1) == 0x4C && u(2) == 0x61 && u(3) == 0x43) return Kind.Flac
        if (b.size >= 4 && u(0) == 0x4F && u(1) == 0x67 && u(2) == 0x67 && u(3) == 0x53) return Kind.Ogg
        if (b.size >= 4 && u(0) == 0x52 && u(1) == 0x49 && u(2) == 0x46 && u(3) == 0x46) return Kind.Wav
        if (b.size >= 4 && u(0) == 0x4D && u(1) == 0x41 && u(2) == 0x43 && u(3) == 0x20) return Kind.Ape
        if (b.size >= 8 && u(0) == 0x30 && u(1) == 0x26 && u(2) == 0xB2 && u(3) == 0x75) return Kind.Wma
        if (b.size >= 8 && u(4) == 0x66 && u(5) == 0x74 && u(6) == 0x79 && u(7) == 0x70) return Kind.Mp4
        val head = b.decodeToString().trimStart()
        if (head.startsWith("<") || head.startsWith("<!DOCTYPE", ignoreCase = true)) return Kind.Html
        if (head.startsWith("{") || head.startsWith("[")) return Kind.Json
        if (contentType.contains("html", ignoreCase = true)) return Kind.Html
        if (contentType.contains("json", ignoreCase = true)) return Kind.Json
        return Kind.Unknown
    }

    /** ASF 对象遍历取 WAVEFORMATEX.wFormatTag + 全头兜底扫描 */
    private fun parseWmaTag(all: ByteArray): Int {
        if (all.size < 30) return -1
        fun u(i: Int) = all[i].toInt() and 0xFF
        fun u16(i: Int) = u(i) or (u(i + 1) shl 8)
        var p = 30
        while (p + 24 <= all.size) {
            val guid = (0 until 16).all { u(p + it) == (STREAM_PROPS_GUID[it].toInt() and 0xFF) }
            val size = u(p + 16) or (u(p + 17) shl 8) or (u(p + 18) shl 16) or (u(p + 19) shl 24)
            if (guid) {
                val end = minOf(p + 24 + 64, all.size)
                var q = p + 24
                while (q + 1 < end) {
                    val tag = u16(q)
                    if (tag in WMA_TAGS) return tag
                    q++
                }
            }
            if (size <= 0 || p + 24 + size > all.size) break
            p += 24 + size
        }
        var i = 0
        while (i + 1 < minOf(all.size, 4096)) {
            val tag = u16(i)
            if (tag in WMA_TAGS) return tag
            i++
        }
        return -1
    }
}
