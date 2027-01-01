package com.tingbook.shared.playback

import com.tingbook.shared.net.HttpClientFactory
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.platform.readFilePrefix
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpMethod
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readAvailable

/**
 * ASF/WAVEFORMATEX 头部解析器：两段式读取完整 ASF 头，取 WMA 的精确参数。
 * 平移自 F:/tingbook-android/.../player/WmaHeader.kt，平台依赖改为 expect/PlatformBridge。
 */
object WmaHeader {

    const val INITIAL_PROBE_BYTES = 64 * 1024
    const val MAX_HEADER_BYTES = 4 * 1024 * 1024

    /** ASF 头解析结果；blockAlign <= 0 视为无效 */
    data class Info(
        val formatTag: Int,
        val channels: Int,
        val sampleRate: Int,
        val avgBytesPerSec: Int,
        val blockAlign: Int
    )

    private val ASF_HEADER = byteArrayOf(
        0x30, 0x26, 0xB2.toByte(), 0x75, 0x8E.toByte(), 0x66, 0xCF.toByte(), 0x11,
        0xA6.toByte(), 0xD9.toByte(), 0x00, 0xAA.toByte(), 0x00, 0x62, 0xCE.toByte(), 0x6C
    )
    private val STREAM_PROPERTIES = byteArrayOf(
        0x91.toByte(), 0x07, 0xDC.toByte(), 0xB7.toByte(), 0xB7.toByte(), 0xA9.toByte(), 0xCF.toByte(), 0x11,
        0x8E.toByte(), 0xE6.toByte(), 0x00, 0xC0.toByte(), 0x0C, 0x20, 0x53, 0x65
    )
    private val AUDIO_MEDIA = byteArrayOf(
        0x40, 0x9E.toByte(), 0x69, 0xF8.toByte(), 0x4D, 0x5B, 0xCF.toByte(), 0x11,
        0xA8.toByte(), 0xFD.toByte(), 0x00, 0x80.toByte(), 0x5F, 0x5C, 0x44, 0x2B
    )

    fun codecNameForTag(tag: Int): String? = when (tag) {
        0x0160 -> "wmav1"
        0x0161 -> "wmav2"
        0x0162 -> "wmapro"
        0x0163 -> "wmalossless"
        0x000A -> "wmavoice"
        else -> null
    }

    private fun guidMatch(d: ByteArray, off: Int, guid: ByteArray): Boolean {
        if (off + 16 > d.size) return false
        for (i in 0 until 16) if (d[off + i] != guid[i]) return false
        return true
    }

    private fun le16(d: ByteArray, off: Int): Int =
        (d[off].toInt() and 0xFF) or ((d[off + 1].toInt() and 0xFF) shl 8)

    private fun le32(d: ByteArray, off: Int): Int =
        (d[off].toInt() and 0xFF) or ((d[off + 1].toInt() and 0xFF) shl 8) or
            ((d[off + 2].toInt() and 0xFF) shl 16) or ((d[off + 3].toInt() and 0xFF) shl 24)

    private fun le64(d: ByteArray, off: Int): Long =
        (le32(d, off).toLong() and 0xFFFFFFFFL) or
            ((le32(d, off + 4).toLong() and 0xFFFFFFFFL) shl 32)

    /** ASF Header Object 在字节 16-24 声明包含全部子对象的总长度 */
    fun declaredHeaderSize(data: ByteArray): Long =
        if (data.size >= 24 && guidMatch(data, 0, ASF_HEADER)) le64(data, 16) else 0L

    /** 解析 ASF 头，取第一个音频流的 WAVEFORMATEX */
    fun parse(data: ByteArray): Info? {
        if (data.size < 30 || !guidMatch(data, 0, ASF_HEADER)) return null
        val hsize = le64(data, 16).coerceAtMost(data.size.toLong()).toInt()
        var p = 30
        while (p + 24 <= hsize) {
            val objSize = le64(data, p + 16)
            if (objSize < 24) break
            if (guidMatch(data, p, STREAM_PROPERTIES)) {
                val pl = p + 24
                if (pl + 54 + 18 <= data.size && guidMatch(data, pl, AUDIO_MEDIA)) {
                    val wfx = pl + 54
                    val tag = le16(data, wfx)
                    val ch = le16(data, wfx + 2)
                    val sr = le32(data, wfx + 4)
                    val avg = le32(data, wfx + 8)
                    val ba = le16(data, wfx + 12)
                    if (codecNameForTag(tag) != null && ba > 0) {
                        return Info(tag, ch, sr, avg, ba)
                    }
                    return null
                }
            }
            p += objSize.toInt()
        }
        return null
    }

    private data class RemoteChunk(val data: ByteArray, val httpCode: Int)

    /** 发起一次 Range 请求并读够即断开；非成功响应保留 HTTP 码供失败诊断 */
    private suspend fun readRemote(
        url: String,
        headers: Map<String, String>,
        endInclusive: Long
    ): RemoteChunk {
        val client = HttpClientFactory.create(HttpClientFactory.WMA_CONNECT_TIMEOUT_MS, HttpClientFactory.WMA_READ_TIMEOUT_MS)
        try {
            val response = client.request(url) {
                method = HttpMethod.Get
                headers.forEach { (k, v) -> if (v.isNotBlank()) header(k, v) }
                header("Range", "bytes=0-$endInclusive")
            }
            val channel = response.bodyAsChannel()
            val data = if (response.status.value in 200..299) {
                try {
                    readUpTo(channel, (endInclusive + 1L).toInt())
                } finally {
                    channel.cancel(null)
                }
            } else {
                channel.cancel(null)
                ByteArray(0)
            }
            return RemoteChunk(data, response.status.value)
        } finally {
            client.close()
        }
    }

    private suspend fun readUpTo(channel: ByteReadChannel, max: Int): ByteArray {
        val out = ByteArray(max)
        var total = 0
        val buffer = ByteArray(16384)
        while (total < max) {
            val n = channel.readAvailable(buffer, 0, minOf(buffer.size, max - total))
            if (n <= 0) break
            buffer.copyInto(out, total, 0, n)
            total += n
        }
        return if (total == max) out else out.copyOf(total)
    }

    private fun logProbe(url: String, info: Info?, headerSize: Long, bytesRead: Int, httpCode: Int?) {
        if (info != null) {
            PlatformBridge.logPlaybackDiagnostics(
                "WMA探测",
                "OK codec=${codecNameForTag(info.formatTag)} align=${info.blockAlign} " +
                    "header=${headerSize}B url=${url.take(80)}"
            )
        } else {
            val http = httpCode?.let { " http=$it" }.orEmpty()
            PlatformBridge.logPlaybackDiagnostics(
                "WMA探测",
                "FAIL header=${headerSize}B 已读=${bytesRead}B$http url=${url.take(80)}"
            )
        }
    }

    /** 远程两段式探测：先取 64KB；若 ASF 声明头更长且 ≤4MB，再按声明长度取完整头部 */
    suspend fun probeRemote(url: String, headers: Map<String, String>): Info? {
        var headerSize = 0L
        var bytesRead = 0
        var httpCode: Int? = null
        val info = runCatching {
            val first = readRemote(url, headers, INITIAL_PROBE_BYTES - 1L)
            httpCode = first.httpCode
            var data = first.data
            headerSize = declaredHeaderSize(data)
            if (headerSize > data.size.toLong() && headerSize <= MAX_HEADER_BYTES.toLong()) {
                val full = runCatching { readRemote(url, headers, headerSize - 1L) }.getOrNull()
                if (full != null) {
                    httpCode = full.httpCode
                    if (full.data.size > data.size) data = full.data
                }
            }
            bytesRead = data.size
            parse(data)
        }.getOrNull()
        logProbe(url, info, headerSize, bytesRead, httpCode)
        return info
    }

    /** 本地两段式探测：与远程共用 ASF 声明长度和 4MB 上限 */
    fun probeLocal(path: String): Info? {
        var headerSize = 0L
        var bytesRead = 0
        val info = runCatching {
            var data = readFilePrefix(path, INITIAL_PROBE_BYTES)
            headerSize = declaredHeaderSize(data)
            if (headerSize > data.size.toLong() && headerSize <= MAX_HEADER_BYTES.toLong()) {
                val full = readFilePrefix(path, headerSize.toInt())
                if (full.size > data.size) data = full
            }
            bytesRead = data.size
            parse(data)
        }.getOrNull()
        logProbe(path, info, headerSize, bytesRead, null)
        return info
    }
}
