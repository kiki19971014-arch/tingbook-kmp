package com.tingbook.shared.net

import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngineFactory

/**
 * 全局统一 HTTP 客户端工厂。
 *
 * 红线：显式 expectSuccess=false（Ktor 3 默认 true 会吞掉 401/403/404 自定义解析），
 * followRedirects=true，10s connect/read/write，全局禁止安装 HttpCookies。
 * Cookie 一律由业务侧通过原始 header("Cookie", snapshot) 设置并手工 absorbSetCookie。
 */
object HttpClientFactory {
    const val DEFAULT_TIMEOUT_MS = 10_000L
    const val WMA_CONNECT_TIMEOUT_MS = 6_000L
    const val WMA_READ_TIMEOUT_MS = 8_000L

    /** 仅供单元测试注入 MockEngine；生产代码恒为 null */
    internal var engineFactoryOverride: HttpClientEngineFactory<*>? = null

    fun create(): HttpClient = create(DEFAULT_TIMEOUT_MS, DEFAULT_TIMEOUT_MS)

    fun create(connectTimeoutMillis: Long, socketTimeoutMillis: Long): HttpClient =
        HttpClient(
            engineFactoryOverride ?: platformHttpEngine(
                connectTimeoutMillis,
                socketTimeoutMillis,
                DEFAULT_TIMEOUT_MS,
                true
            )
        ) {
            expectSuccess = false
            followRedirects = true
        }
}

/** 各平台提供带写超时与重定向设置的引擎工厂（androidMain/jvmMain=OkHttp，P5 iosMain=Darwin） */
expect fun platformHttpEngine(
    connectTimeoutMillis: Long,
    readTimeoutMillis: Long,
    writeTimeoutMillis: Long,
    followRedirects: Boolean
): HttpClientEngineFactory<*>
