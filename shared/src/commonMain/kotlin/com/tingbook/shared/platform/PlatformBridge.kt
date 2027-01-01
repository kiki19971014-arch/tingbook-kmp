package com.tingbook.shared.platform

import com.tingbook.shared.remote.RemoteCredentialsProvider

/**
 * 宿主注册入口：androidMain/iosMain 各自给 actual，避免 shared 反向依赖宿主工程。
 * P2 提供空凭据 Provider 与 no-op 诊断输出；P3 扩展按 namespace 的存储与文件网关注册。
 */
expect object PlatformBridge {
    // —— P2 既有 ——
    fun credentialsProvider(): RemoteCredentialsProvider
    fun logPlaybackDiagnostics(tag: String, message: String)
    fun registerCredentialsProvider(provider: RemoteCredentialsProvider)
    fun registerDiagnosticsSink(sink: (String, String) -> Unit)

    // —— P3 新增 ——
    /** 按 namespace 取已注册的 KeyValueStore；未注册时返回同名 InMemoryKeyValueStore */
    fun keyValueStore(name: String): KeyValueStore
    fun fileGateway(): FileGateway
    fun registerKeyValueStore(name: String, store: KeyValueStore)
    fun registerFileGateway(gateway: FileGateway)
}
