package com.tingbook.shared.net

import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.HttpClientEngineFactory
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.engine.okhttp.OkHttpConfig
import java.util.concurrent.TimeUnit

actual fun platformHttpEngine(
    connectTimeoutMillis: Long,
    readTimeoutMillis: Long,
    writeTimeoutMillis: Long,
    followRedirects: Boolean
): HttpClientEngineFactory<*> {
    val redirect = followRedirects
    return object : HttpClientEngineFactory<OkHttpConfig> {
        override fun create(block: OkHttpConfig.() -> Unit): HttpClientEngine =
            OkHttp.create {
                block()
                config {
                    connectTimeout(connectTimeoutMillis, TimeUnit.MILLISECONDS)
                    readTimeout(readTimeoutMillis, TimeUnit.MILLISECONDS)
                    writeTimeout(writeTimeoutMillis, TimeUnit.MILLISECONDS)
                    followRedirects(redirect)
                }
            }
    }
}
