@file:OptIn(kotlin.experimental.ExperimentalObjCName::class)

package com.tingbook.shared.bridge

import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.WebDavAuth
import com.tingbook.shared.model.WebDavConfig
import com.tingbook.shared.platform.DarwinKeyValueStore
import com.tingbook.shared.platform.FileGateway
import com.tingbook.shared.platform.InMemoryKeyValueStore
import com.tingbook.shared.platform.KeyValueStore
import com.tingbook.shared.platform.PlatformBridge
import com.tingbook.shared.platform.SandboxFileGateway
import com.tingbook.shared.platform.currentTimeMillis
import com.tingbook.shared.playback.RemoteProfile
import com.tingbook.shared.playback.VlcOptions
import com.tingbook.shared.playback.decision.EngineSink
import com.tingbook.shared.playback.decision.PlaybackCommand
import com.tingbook.shared.playback.decision.PlaybackCoordinator
import com.tingbook.shared.playback.decision.PlaybackEvent
import com.tingbook.shared.playback.decision.SharedPlaybackServices
import com.tingbook.shared.remote.BaiduSource
import com.tingbook.shared.remote.QuarkSource
import com.tingbook.shared.remote.RemoteCredentialsProvider
import com.tingbook.shared.remote.WebDavSource
import com.tingbook.shared.storage.BookCache
import com.tingbook.shared.storage.BookSkipStore
import com.tingbook.shared.storage.BookSpeedStore
import com.tingbook.shared.storage.DownloadLinkCache
import com.tingbook.shared.storage.PlaybackCredentials
import com.tingbook.shared.storage.ProgressStore
import com.tingbook.shared.storage.SettingsKeys
import com.tingbook.shared.storage.SettingsStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.native.ObjCName

/** 6 个注册 namespace，与 P3 §4.1 逐字一致 */
private val STORE_NAMES: List<String> = listOf(
    SettingsKeys.STORE_NAME,
    ProgressStore.STORE_NAME,
    BookSkipStore.STORE_NAME,
    BookSpeedStore.STORE_NAME,
    DownloadLinkCache.STORE_NAME,
    PlaybackCredentials.STORE_NAME
)

/** SettingsStore 响应式快照回调（同步 ObjC block，不暴露 Flow/suspend） */
@ObjCName("SettingsSnapshotCallback")
fun interface SettingsSnapshotCallback {
    fun invoke(
        themeMode: String,
        colorPalette: String,
        audioFocus: Boolean,
        introEnabled: Boolean,
        introSeconds: Int,
        outroEnabled: Boolean,
        outroSeconds: Int,
        durationPrefetchOnWifi: Boolean
    )
}

/** 取消订阅句柄 */
@ObjCName("CancelHandle")
class CancelHandle internal constructor(private val job: Job) {
    fun cancel() {
        job.cancel()
    }
}

/**
 * Swift 侧唯一同步互操作门面（Swift Export 不启用，默认 ObjC 互操作）。
 * 注册平台实现、构造协调器、把 Flow 转成回调；Swift 不直接触碰顶层 expect 函数。
 */
@ObjCName("DarwinPlatformRegistration")
object DarwinPlatformRegistration {

    fun register() {
        STORE_NAMES.forEach { name ->
            PlatformBridge.registerKeyValueStore(name, DarwinKeyValueStore(name))
        }
        PlatformBridge.registerFileGateway(SandboxFileGateway())
        PlatformBridge.registerDiagnosticsSink { tag, message ->
            println("[TingBook][$tag] $message")
        }
    }

    fun createMainScope(): CoroutineScope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    fun createPlaybackCoordinator(sink: EngineSink): PlaybackCoordinator =
        PlaybackCoordinator(sink, SharedPlaybackServices(), createMainScope())

    fun makeRemoteCredentials(
        quarkCookie: String,
        baiduCookie: String,
        webDavUser: String,
        webDavPass: String
    ): RemoteCredentials = RemoteCredentials(
        quarkCookie = quarkCookie,
        baiduCookie = baiduCookie,
        webDavAuth = if (webDavUser.isNotBlank() || webDavPass.isNotBlank())
            WebDavAuth(webDavUser, webDavPass)
        else null
    )

    fun observeSettingsFlows(callback: SettingsSnapshotCallback): CancelHandle {
        val store = SettingsStore()
        val job = createMainScope().launch {
            combine(
                store.themeMode,
                store.colorPalette,
                store.audioFocus,
                store.skipSettings,
                store.durationPrefetchOnWifi
            ) { theme, palette, focus, skip, prefetch ->
                SettingsSnapshot(
                    theme, palette, focus,
                    skip.introEnabled, skip.introSeconds,
                    skip.outroEnabled, skip.outroSeconds,
                    prefetch
                )
            }.collect { snapshot ->
                callback.invoke(
                    snapshot.themeMode,
                    snapshot.colorPalette,
                    snapshot.audioFocus,
                    snapshot.introEnabled,
                    snapshot.introSeconds,
                    snapshot.outroEnabled,
                    snapshot.outroSeconds,
                    snapshot.durationPrefetchOnWifi
                )
            }
        }
        return CancelHandle(job)
    }

    fun registerCredentialsProvider(provider: RemoteCredentialsProvider) {
        PlatformBridge.registerCredentialsProvider(provider)
    }

    fun registerDiagnosticsSink(sink: (String, String) -> Unit) {
        PlatformBridge.registerDiagnosticsSink(sink)
    }

    fun logDiagnostics(tag: String, message: String) {
        PlatformBridge.logPlaybackDiagnostics(tag, message)
    }

    fun clockMillis(): Long = currentTimeMillis()

    // —— 同步设置读写（Swift 侧无需 instantiate Kotlin 对象） ——
    fun settingsString(key: String, default: String): String =
        PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME).getString(key, default)

    fun putSettingsString(key: String, value: String, commit: Boolean) {
        PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME).putString(key, value, commit)
    }

    fun settingsBoolean(key: String, default: Boolean): Boolean =
        PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME).getBoolean(key, default)

    fun putSettingsBoolean(key: String, value: Boolean, commit: Boolean) {
        PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME).putBoolean(key, value, commit)
    }

    @Suppress("UNUSED_PARAMETER")
    fun settingsInt(key: String, default: Int, commit: Boolean): Int =
        PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME).getInt(key, default)

    fun putSettingsInt(key: String, value: Int, commit: Boolean) {
        PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME).putInt(key, value, commit)
    }

    fun removeSetting(key: String) {
        PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME).remove(key, true)
    }

    /** 动态读取当前凭据（禁止启动快照） */
    fun currentCredentials(): RemoteCredentials =
        PlatformBridge.credentialsProvider().current()

    /** 夸克滚动 Cookie 双写：Keychain 由 Swift 侧负责，此处同步镜像 + settings commit */
    fun updateQuarkCookieMirror(cookie: String) {
        val credentialStore = PlatformBridge.keyValueStore(PlaybackCredentials.STORE_NAME)
        PlaybackCredentials.updateQuarkCookie(credentialStore, cookie) { updated ->
            PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
                .putString(SettingsKeys.QUARK_COOKIE, updated, true)
        }
    }

    fun saveCredentialSnapshot(quarkCookie: String, baiduCookie: String) {
        PlaybackCredentials.save(
            PlatformBridge.keyValueStore(PlaybackCredentials.STORE_NAME),
            PlaybackCredentials.Cred(
                quarkCookie = quarkCookie,
                baiduCookie = baiduCookie,
                webDavUser = settingsString(SettingsKeys.USERNAME, ""),
                webDavPass = settingsString(SettingsKeys.PASSWORD, "")
            )
        )
    }

    fun mediaOptionsForNetwork(ua: String, referer: String, cookie: String): List<String> =
        VlcOptions.mediaOptionsForNetwork(ua, referer, cookie)

    fun mediaOptionsForLocal(): List<String> = VlcOptions.mediaOptionsForLocal()

    fun libVlcOptions(): List<String> = VlcOptions.libVlcOptions()

    fun remoteProfileHeaders(sourceName: String, cookieOverride: String?): Map<String, String> =
        RemoteProfile.headers(runCatching { com.tingbook.shared.model.SourceType.valueOf(sourceName) }
            .getOrDefault(com.tingbook.shared.model.SourceType.LOCAL), cookieOverride)

    fun remoteProfileUa(sourceName: String): String =
        RemoteProfile.ua(runCatching { com.tingbook.shared.model.SourceType.valueOf(sourceName) }
            .getOrDefault(com.tingbook.shared.model.SourceType.LOCAL))

    fun defaultSettingsSnapshot(): SkipSettings = SkipSettings()
}

private data class SettingsSnapshot(
    val themeMode: String = SettingsKeys.DEFAULT_THEME_MODE,
    val colorPalette: String = SettingsKeys.DEFAULT_COLOR_PALETTE,
    val audioFocus: Boolean = SettingsKeys.DEFAULT_AUDIO_FOCUS,
    val introEnabled: Boolean = SettingsKeys.DEFAULT_INTRO_ENABLED,
    val introSeconds: Int = SettingsKeys.DEFAULT_INTRO_SECONDS,
    val outroEnabled: Boolean = SettingsKeys.DEFAULT_OUTRO_ENABLED,
    val outroSeconds: Int = SettingsKeys.DEFAULT_OUTRO_SECONDS,
    val durationPrefetchOnWifi: Boolean = SettingsKeys.DEFAULT_DURATION_PREFETCH_ON_WIFI
)

/** P4 PlaybackEvent 同步工厂，Swift 侧免构造 sealed class 子类 */
@ObjCName("DarwinPlaybackEvents")
object DarwinPlaybackEvents {
    fun playBook(
        tracks: List<com.tingbook.shared.model.Track>,
        startIndex: Int,
        startFromProgress: Boolean,
        manualPick: Boolean
    ): PlaybackEvent = PlaybackEvent.PlayBook(tracks, startIndex, startFromProgress, manualPick)

    fun playingChanged(isPlaying: Boolean): PlaybackEvent = PlaybackEvent.EnginePlayingChanged(isPlaying)
    fun ready(positionMs: Long, durationMs: Long): PlaybackEvent = PlaybackEvent.EngineReady(positionMs, durationMs)
    fun tick(positionMs: Long, durationMs: Long, nowMs: Long): PlaybackEvent =
        PlaybackEvent.PositionTick(positionMs, durationMs, nowMs)

    fun transition(newIndex: Int): PlaybackEvent = PlaybackEvent.MediaItemTransition(newIndex)
    fun autoAdvanced(oldIndex: Int, oldPositionMs: Long): PlaybackEvent =
        PlaybackEvent.AutoAdvanced(oldIndex, oldPositionMs)

    fun manualSwitch(oldIndex: Int, oldPositionMs: Long): PlaybackEvent =
        PlaybackEvent.ManualSwitch(oldIndex, oldPositionMs)

    fun completed(index: Int): PlaybackEvent = PlaybackEvent.EngineCompleted(index)
    fun error(message: String, placeholderNetworkFailure: Boolean): PlaybackEvent =
        PlaybackEvent.EngineError(message, placeholderNetworkFailure)

    fun next(): PlaybackEvent = PlaybackEvent.Next
    fun previous(): PlaybackEvent = PlaybackEvent.Previous
    fun seekTo(ms: Long): PlaybackEvent = PlaybackEvent.SeekTo(ms)
    fun replayCurrent(): PlaybackEvent = PlaybackEvent.ReplayCurrent
    fun seekToIndex(index: Int): PlaybackEvent = PlaybackEvent.SeekToIndex(index)
    fun togglePlay(): PlaybackEvent = PlaybackEvent.TogglePlay
    fun pauseActive(): PlaybackEvent = PlaybackEvent.PauseActive
    fun clearError(): PlaybackEvent = PlaybackEvent.ClearError
    fun flushProgress(): PlaybackEvent = PlaybackEvent.FlushProgress
    fun retryResolve(): PlaybackEvent = PlaybackEvent.RetryResolve
    fun restartBook(tracks: List<com.tingbook.shared.model.Track>): PlaybackEvent =
        PlaybackEvent.RestartBook(tracks)

    fun clearBookProgress(bookId: String, trackIds: List<String>): PlaybackEvent =
        PlaybackEvent.ClearBookProgress(bookId, trackIds)

    fun speed(speed: Float): PlaybackEvent = PlaybackEvent.SetSpeed(speed)
    fun audioFocus(enabled: Boolean): PlaybackEvent = PlaybackEvent.SetAudioFocus(enabled)
    fun globalSkip(settings: SkipSettings): PlaybackEvent = PlaybackEvent.UpdateGlobalSkip(settings)
    fun bookSkipOverride(settings: SkipSettings?): PlaybackEvent = PlaybackEvent.UpdateBookSkipOverride(settings)
    fun skipIntro(): PlaybackEvent = PlaybackEvent.SkipIntro
    fun skipOutro(): PlaybackEvent = PlaybackEvent.SkipOutro
    fun sleepEpisodes(n: Int): PlaybackEvent = PlaybackEvent.SetSleepEpisodes(n)
    fun sleepMinutes(minutes: Int, nowMs: Long): PlaybackEvent = PlaybackEvent.SetSleepMinutes(minutes, nowMs)
    fun sleepCurrentEpisode(): PlaybackEvent = PlaybackEvent.SetSleepCurrentEpisode
    fun cancelSleep(): PlaybackEvent = PlaybackEvent.CancelSleep
}

/** P4 命令字段读取器，Swift EngineSink 免依赖 sealed class 嵌套 ObjC 命名 */
@ObjCName("DarwinCommandReaders")
object DarwinCommandReaders {
    fun loadPlaylistTracks(command: PlaybackCommand.LoadPlaylist): List<com.tingbook.shared.model.Track> =
        command.tracks

    fun loadPlaylistStartIndex(command: PlaybackCommand.LoadPlaylist): Int = command.startIndex
    fun loadPlaylistResumeMs(command: PlaybackCommand.LoadPlaylist): Long = command.resumeMs
    fun loadPlaylistKeepPlaying(command: PlaybackCommand.LoadPlaylist): Boolean = command.keepPlaying

    fun seekToIndex(command: PlaybackCommand.SeekTo): Int? = command.index
    fun seekToPositionMs(command: PlaybackCommand.SeekTo): Long = command.positionMs
    fun seekToKeepPlaying(command: PlaybackCommand.SeekTo): Boolean = command.keepPlaying

    fun replaceItemsIndices(command: PlaybackCommand.ReplaceItems): List<Int> = command.indices
    fun replaceItemsTracks(command: PlaybackCommand.ReplaceItems): List<com.tingbook.shared.model.Track> =
        command.tracks

    fun pauseReasonName(reason: PlaybackCommand.PauseReason): String = reason.name
}

/** P2 远程列目录结果项（纯基本类型，Swift 无泛型桥接负担） */
@ObjCName("DarwinFileItem")
class DarwinFileItem(
    val name: String,
    val path: String,
    val isFolder: Boolean,
    val size: Long,
    val ext: String
)

@ObjCName("DarwinFileListCallback")
fun interface DarwinFileListCallback {
    fun invoke(items: List<DarwinFileItem>, error: String)
}

/** P2 远程列目录回调门面：Swift 页面只调用同步入口，网络在 Kotlin 后台协程执行 */
@ObjCName("DarwinRemoteListing")
object DarwinRemoteListing {
    private val ioScope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    fun listDirectory(sourceName: String, directory: String, cookie: String, callback: DarwinFileListCallback) {
        ioScope.launch {
            runCatching {
                when (sourceName.uppercase()) {
                    "QUARK" -> QuarkSource(cookie).list(directory).fold(
                        onSuccess = { files -> files.map { DarwinFileItem(it.name, it.fid, it.isDir, it.size, "") } },
                        onFailure = { return@launch callback.invoke(emptyList(), it.message.orEmpty()) }
                    )
                    "BAIDU" -> BaiduSource(cookie).list(directory).fold(
                        onSuccess = { files -> files.map { DarwinFileItem(it.name, it.path, it.isDir, it.size, "") } },
                        onFailure = { return@launch callback.invoke(emptyList(), it.message.orEmpty()) }
                    )
                    "WEBDAV" -> {
                        val creds = PlatformBridge.credentialsProvider().current()
                        val config = WebDavConfig(
                            serverUrl = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
                                .getString(SettingsKeys.SERVER_URL),
                            username = creds.webDavAuth?.username.orEmpty(),
                            password = creds.webDavAuth?.password.orEmpty(),
                            rootPath = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
                                .getString(SettingsKeys.ROOT_PATH)
                        )
                        WebDavSource(config).scan().books.map { book ->
                            DarwinFileItem(book.title, book.path, true, 0L, "")
                        }
                    }
                    else -> emptyList()
                }
            }.fold(
                onSuccess = { callback.invoke(it, "") },
                onFailure = { callback.invoke(emptyList(), it.message.orEmpty()) }
            )
        }
    }
}

/** 供 Swift 侧用于读取/写入 BookCache 与进度的便捷门面 */
@ObjCName("DarwinBookStoreFacade")
object DarwinBookStoreFacade {
    fun loadCachedBooks(): List<com.tingbook.shared.model.Book> = BookCache.load().books

    fun isCacheStale(): Boolean = BookCache.isStale()

    fun loadCompletedTrackIds(): Set<String> = ProgressStore.loadCompleted()

    fun loadTrackPositions(): Map<String, Long> = ProgressStore.loadTracks()

    fun loadProgressMap(): Map<String, ListenProgress> = ProgressStore.loadAll()

    fun clearProgress(bookId: String) =
        ProgressStore.clear(PlatformBridge.keyValueStore(ProgressStore.STORE_NAME), bookId)

    fun saveSpeed(bookId: String, speed: Float) {
        val store = PlatformBridge.keyValueStore(BookSpeedStore.STORE_NAME)
        if (bookId.isBlank()) BookSpeedStore.saveGlobal(store, speed)
        else BookSpeedStore.save(store, bookId, speed)
    }

    fun effectiveSpeed(bookId: String): Float =
        BookSpeedStore.effective(PlatformBridge.keyValueStore(BookSpeedStore.STORE_NAME), bookId)

    fun fileGateway(): FileGateway = PlatformBridge.fileGateway()

    fun fallbackStore(name: String): KeyValueStore = InMemoryKeyValueStore(name)
}
