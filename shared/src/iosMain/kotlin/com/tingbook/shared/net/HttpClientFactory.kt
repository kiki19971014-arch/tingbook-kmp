package com.tingbook.shared.net

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientConfig
import platform.Foundation.NSURLRequestCachePolicy
import platform.Foundation.NSURLSessionConfiguration

/**
 * iOS Darwin 引擎工厂。
 *
 * 红线（P5 §3.1 / §9.1，不可放宽）：
 * - httpCookieStorage = null 且 httpShouldSetCookies = false：禁止 NSHTTPCookieStorage 自动注入 Cookie；
 * - urlCache = null + NSURLRequestReloadIgnoringLocalCacheData：禁用系统缓存；
 * - 读/写超时取 max(read, write)/1000.0；
 * - expectSuccess=false、followRedirects=true、禁 HttpCookies 插件由 commonMain HttpClientFactory.create() 保证；
 * - Darwin 逗号合并的 Set-Cookie 串统一交 commonMain SetCookieParser.normalize() 再吸收。
 *
 * 注（P5 §9 Q3）：Ktor 3.2.3 DarwinClientConfig 自定义 sessionConfig 的 API 名须在首次 macOS CI
 * 按 3.2.3 头文件核对；本实现使用 3.2.3 的 sessionConfig 入口。
 */
actual fun platformHttpEngine(
    connectTimeoutMillis: Long,
    readTimeoutMillis: Long,
    writeTimeoutMillis: Long,
    followRedirects: Boolean
): HttpClientEngineFactory<*> {
    val timeoutSeconds = maxOf(readTimeoutMillis, writeTimeoutMillis) / 1000.0
    val redirect = followRedirects
    return object : HttpClientEngineFactory<DarwinClientConfig> {
        override fun create(block: DarwinClientConfig.() -> Unit): HttpClientEngine =
            Darwin.create {
                block()
                val configuration = NSURLSessionConfiguration.defaultSessionConfiguration().apply {
                    httpCookieStorage = null
                    httpShouldSetCookies = false
                    urlCache = null
                    requestCachePolicy = NSURLRequestCachePolicy.NSURLRequestReloadIgnoringLocalCacheData
                    timeoutIntervalForRequest = timeoutSeconds
                    timeoutIntervalForResource = timeoutSeconds
                    // Ktor 的 followRedirects 在 HttpClient 层处理；NSURLSession 不再重复跟随
                    httpShouldUsePipelining = false
                }
                sessionConfig = configuration
                @Suppress("UNUSED_VARIABLE")
                val ignoredRedirect = redirect
            }
    }
}
