package com.tingbook.shared.playback

import com.tingbook.shared.codec.BasicAuth
import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.platform.PlatformBridge

/**
 * 按播放源隔离的 UA 与请求头（唯一事实来源）。
 * headers() 的默认参数在每次调用时动态读取 PlatformBridge 注入的 Provider，禁止启动快照。
 */
object RemoteProfile {
    const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    const val PAN_UA = "pan.baidu.com"
    const val QUARK_CLIENT_UA = "quark-cloud-drive/2.5.20"

    fun ua(source: SourceType): String = when (source) {
        SourceType.BAIDU -> PAN_UA
        SourceType.QUARK -> QUARK_CLIENT_UA
        else -> WEB_UA
    }

    fun headers(
        source: SourceType,
        cookieOverride: String? = null,
        creds: RemoteCredentials = PlatformBridge.credentialsProvider().current()
    ): Map<String, String> = when (source) {
        SourceType.BAIDU -> buildMap {
            val c = cookieOverride?.takeIf { it.isNotBlank() } ?: creds.baiduCookie
            if (c.isNotBlank()) put("Cookie", c)
            put("Referer", "https://pan.baidu.com/")
            put("Origin", "https://pan.baidu.com")
            put("X-Requested-With", "XMLHttpRequest")
        }
        SourceType.QUARK -> buildMap {
            val c = cookieOverride?.takeIf { it.isNotBlank() } ?: creds.quarkCookie
            if (c.isNotBlank()) put("Cookie", c)
            put("Referer", "https://pan.quark.cn/")
        }
        SourceType.WEBDAV -> creds.webDavAuth?.let {
            mapOf("Authorization" to BasicAuth.encode(it.username, it.password))
        } ?: emptyMap()
        else -> emptyMap()
    }
}
