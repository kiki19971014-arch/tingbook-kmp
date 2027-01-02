package com.tingbook.shared.platform

import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.remote.RemoteCredentialsProvider
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

private val bridgeLock = SynchronizedObject()

private var registeredProvider: RemoteCredentialsProvider = object : RemoteCredentialsProvider {
    override fun current(): RemoteCredentials = RemoteCredentials()
    override fun updateQuarkCookie(cookie: String) = Unit
}

private var diagnosticsSink: (String, String) -> Unit = { _, _ -> }

private val registeredStores = LinkedHashMap<String, KeyValueStore>()
private var registeredGateway: FileGateway = InMemoryFileGateway()

/**
 * iOS 宿主注册门面（与 jvmMain actual 语义完全一致）：
 * P2 4 成员（凭据 Provider + 诊断 sink，锁同步）+ P3 6 成员（按 namespace 注册存储与文件网关）。
 * 未注册时回退 InMemoryKeyValueStore / InMemoryFileGateway，由 DarwinBootstrap 注册真实实现。
 */
actual object PlatformBridge {
    actual fun credentialsProvider(): RemoteCredentialsProvider = synchronized(bridgeLock) {
        registeredProvider
    }

    actual fun logPlaybackDiagnostics(tag: String, message: String) {
        val sink = synchronized(bridgeLock) { diagnosticsSink }
        sink(tag, message)
    }

    actual fun registerCredentialsProvider(provider: RemoteCredentialsProvider) {
        synchronized(bridgeLock) { registeredProvider = provider }
    }

    actual fun registerDiagnosticsSink(sink: (String, String) -> Unit) {
        synchronized(bridgeLock) { diagnosticsSink = sink }
    }

    actual fun keyValueStore(name: String): KeyValueStore = synchronized(bridgeLock) {
        registeredStores.getOrPut(name) { InMemoryKeyValueStore(name) }
    }

    actual fun fileGateway(): FileGateway = synchronized(bridgeLock) { registeredGateway }

    actual fun registerKeyValueStore(name: String, store: KeyValueStore) {
        synchronized(bridgeLock) { registeredStores[name] = store }
    }

    actual fun registerFileGateway(gateway: FileGateway) {
        synchronized(bridgeLock) { registeredGateway = gateway }
    }
}
