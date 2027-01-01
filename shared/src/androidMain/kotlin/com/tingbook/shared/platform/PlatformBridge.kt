package com.tingbook.shared.platform

import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.remote.RemoteCredentialsProvider

private val bridgeLock = Any()

private var registeredProvider: RemoteCredentialsProvider = object : RemoteCredentialsProvider {
    override fun current(): RemoteCredentials = RemoteCredentials()
    override fun updateQuarkCookie(cookie: String) = Unit
}

private var diagnosticsSink: (String, String) -> Unit = { _, _ -> }

private val registeredStores = LinkedHashMap<String, KeyValueStore>()
private var registeredGateway: FileGateway = InMemoryFileGateway()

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
