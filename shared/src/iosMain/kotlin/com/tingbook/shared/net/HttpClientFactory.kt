@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package com.tingbook.shared.net

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.darwin.Darwin
import io.ktor.client.engine.darwin.DarwinClientEngineConfig
import platform.Foundation.NSNumber

/**
 * iOS Darwin 引擎工厂（Ktor 3.2.3）。
 *
 * 红线不可放宽：
 * - 禁 NSHTTPCookieStorage 自动注入（Ktor createSession 已 setHTTPCookieStorage(null)，此处 KVC 再强制清空）；
 * - 禁 HTTPShouldSetCookies、禁系统 URLCache、requestCachePolicy=0（ReloadIgnoringLocalCacheData）；
 * - 读/写超时取 max(read, write)/1000.0；
 * - expectSuccess=false、followRedirects=true、禁 HttpCookies 插件由 commonMain HttpClientFactory.create() 保证；
 * - Darwin 逗号合并的 Set-Cookie 串统一交 commonMain SetCookieParser.normalize() 再吸收。
 *
 * 使用 KVC 键名（ObjC 属性名）规避 Kotlin/Native 对 HTTP/URL 缩写属性的映射差异。
 */
actual fun platformHttpEngine(
    connectTimeoutMillis: Long,
    readTimeoutMillis: Long,
    writeTimeoutMillis: Long,
    followRedirects: Boolean
): HttpClientEngineFactory<*> {
    val timeoutSeconds = maxOf(readTimeoutMillis, writeTimeoutMillis) / 1000.0
    @Suppress("UNUSED_VARIABLE")
    val redirect = followRedirects
    return object : HttpClientEngineFactory<DarwinClientEngineConfig> {
        override fun create(block: DarwinClientEngineConfig.() -> Unit): HttpClientEngine =
            Darwin.create {
                block()
                configureSession {
                    setValue(null, forKey = "HTTPCookieStorage")
                    setValue(NSNumber.numberWithBool(false), forKey = "HTTPShouldSetCookies")
                    setValue(null, forKey = "URLCache")
                    setValue(NSNumber.numberWithInt(0), forKey = "requestCachePolicy")
                    setValue(NSNumber.numberWithDouble(timeoutSeconds), forKey = "timeoutIntervalForRequest")
                    setValue(NSNumber.numberWithDouble(timeoutSeconds), forKey = "timeoutIntervalForResource")
                }
            }
    }
}
