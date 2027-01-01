package com.tingbook.shared.playback

/**
 * 平移自 F:/tingbook-android/app/src/main/java/com/tingbook/app/player/VlcOptions.kt
 * 纯字符串工厂，无平台依赖；iOS 端如引入 VLCKit 可直接复用同一套选项纪律。
 */
object VlcOptions {

    fun libVlcOptions(): List<String> = listOf(
        "--no-video",
        "--audio-time-stretch",
        "--no-media-library"
    )

    fun libVlcOptionsCandidates(): List<List<String>> = listOf(
        libVlcOptions(),
        listOf("--no-video"),
        emptyList()
    )

    fun mediaOptionsForNetwork(ua: String, referer: String, cookie: String): List<String> =
        buildList {
            if (ua.isNotBlank()) add(":http-user-agent=$ua")
            if (referer.isNotBlank()) add(":http-referrer=$referer")
            if (cookie.isNotBlank()) add(":http-cookies=$cookie")
            add(":http-forward-cookies")
            add(":network-caching=1500")
        }

    fun mediaOptionsForLocal(): List<String> = emptyList()
}
