package com.tingbook.shared.android

import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.platform.FileGateway
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.remote.RemoteCredentialsProvider
import com.tingbook.shared.storage.BookSkipStore
import com.tingbook.shared.storage.BookSpeedStore
import com.tingbook.shared.storage.DownloadLinkCache
import com.tingbook.shared.storage.PlaybackCredentials
import com.tingbook.shared.storage.ProgressStore
import com.tingbook.shared.storage.SettingsKeys

/**
 * 宿主注册门面：由未来 P3/P4 的宿主 App 在启动时调用一次 bindHost(...)，
 * 将 AppState / PlaybackCredentials / PlaybackDiagnostics 桥接到 shared。
 * 新增两个可选参数置末，P2 三参调用源码兼容；严禁 import com.tingbook.app.*。
 */
object AndroidBridge {

    fun bindHost(
        credentials: () -> RemoteCredentials,
        onQuarkCookieUpdated: (String) -> Unit = {},
        diagnostics: (String, String) -> Unit = { _, _ -> },
        keyValueStoreFactory: ((String) -> KeyValueStore?)? = null,
        fileGateway: FileGateway? = null
    ) {
        PlatformBridge.registerCredentialsProvider(object : RemoteCredentialsProvider {
            override fun current(): RemoteCredentials = credentials()
            override fun updateQuarkCookie(cookie: String) = onQuarkCookieUpdated(cookie)
        })
        PlatformBridge.registerDiagnosticsSink(diagnostics)

        val factory = keyValueStoreFactory
        if (factory != null) {
            listOf(
                SettingsKeys.STORE_NAME,
                ProgressStore.STORE_NAME,
                BookSkipStore.STORE_NAME,
                BookSpeedStore.STORE_NAME,
                DownloadLinkCache.STORE_NAME,
                PlaybackCredentials.STORE_NAME
            ).forEach { name ->
                factory(name)?.let { PlatformBridge.registerKeyValueStore(name, it) }
            }
        }
        if (fileGateway != null) PlatformBridge.registerFileGateway(fileGateway)
    }
}
