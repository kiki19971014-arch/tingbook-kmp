@file:OptIn(kotlin.experimental.ExperimentalObjCName::class)

package com.tingbook.shared.bridge

import com.tingbook.shared.domain.BookGroup
import com.tingbook.shared.domain.LibraryItem
import com.tingbook.shared.domain.buildFlatLibraryItems
import com.tingbook.shared.domain.buildFolderItems
import com.tingbook.shared.domain.buildLibraryItems
import com.tingbook.shared.model.Book
import com.tingbook.shared.model.ListenProgress
import com.tingbook.shared.model.RemoteCredentials
import com.tingbook.shared.model.SkipSettings
import com.tingbook.shared.model.SourceType
import com.tingbook.shared.model.Track
import com.tingbook.shared.model.TrackPlayState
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
import com.tingbook.shared.playback.decision.PlaybackState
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
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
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
class CancelHandle internal constructor(
    private val job: Job,
    private val onCancel: () -> Unit = {}
) {
    fun cancel() {
        job.cancel()
        onCancel()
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

    internal var activeCoordinator: PlaybackCoordinator? = null

    fun createPlaybackCoordinator(sink: EngineSink): PlaybackCoordinator {
        val coordinator = PlaybackCoordinator(sink, SharedPlaybackServices(), createMainScope())
        activeCoordinator = coordinator
        return coordinator
    }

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
            var quark: QuarkSource? = null
            var baidu: BaiduSource? = null
            try {
                runCatching {
                    when (sourceName.uppercase()) {
                        "QUARK" -> {
                            val source = QuarkSource(cookie).also { quark = it }
                            source.list(directory).fold(
                                onSuccess = { files -> files.map { DarwinFileItem(it.name, it.fid, it.isDir, it.size, "") } },
                                onFailure = { return@launch callback.invoke(emptyList(), it.message.orEmpty()) }
                            )
                        }
                        "BAIDU" -> {
                            val source = BaiduSource(cookie).also { baidu = it }
                            source.list(directory).fold(
                                onSuccess = { files -> files.map { DarwinFileItem(it.name, it.path, it.isDir, it.size, "") } },
                                onFailure = { return@launch callback.invoke(emptyList(), it.message.orEmpty()) }
                            )
                        }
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
            } finally {
                quark?.close()
                baidu?.close()
            }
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

// ============================================================================
// P6 §3.1 DTO 与回调协议（纯基本类型 / 已导出模型，避免 Swift 处理 Pair / sealed）
// ============================================================================

@ObjCName("DarwinRefreshCallback")
fun interface DarwinRefreshCallback {
    fun invoke(errorSummary: String)
}

@ObjCName("DarwinValidateCallback")
fun interface DarwinValidateCallback {
    fun invoke(finalCookie: String, error: String)
}

/** 书架网格条目：Folder 与 BookItem 共用同一渲染结构（对齐 LibraryScreen.FolderCard/BookCard） */
@ObjCName("DarwinLibraryItem")
class DarwinLibraryItem(
    val isFolder: Boolean,
    val groupId: String,
    val title: String,
    val bookId: String,
    val sourceName: String,
    val subtitle: String,
    val progressText: String,
    val hasProgress: Boolean,
    val progressFraction: Float,
    val coverBookId: String,
    val coverPath: String,
    val bookCount: Int,
    val trackCount: Int
)

@ObjCName("DarwinLibrarySnapshot")
class DarwinLibrarySnapshot(
    val items: List<DarwinLibraryItem>,
    val groupIds: List<String>
)

/** 最近播放行（对齐 RecentScreen.RecentBookRow） */
@ObjCName("DarwinRecentItem")
class DarwinRecentItem(
    val book: Book,
    val progress: ListenProgress,
    val trackTitle: String,
    val sourceLabel: String,
    val progressFraction: Float
)

/** Swift 枚举的本地音频条目 → Kotlin 统一生成 Book/Track */
@ObjCName("DarwinLocalAudioEntry")
class DarwinLocalAudioEntry(
    val bookKey: String,
    val bookTitle: String,
    val shortTitle: String,
    val group: String,
    val trackPath: String,
    val trackTitle: String,
    val index: Int,
    val size: Long,
    val ext: String
)

// ============================================================================
// P6 §3.2 DarwinLibraryScanner（对齐 MainViewModel.refresh() 7 条红线）
// ============================================================================

@ObjCName("DarwinLibraryScanner")
object DarwinLibraryScanner {
    private val ioScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val mainScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val lock = SynchronizedObject()

    private var refreshing = false
    private var cacheLoaded = false
    private var booksSnapshot: List<Book> = emptyList()
    private var tracksSnapshot: Map<String, List<Track>> = emptyMap()
    private var localEntries: List<DarwinLocalAudioEntry> = emptyList()
    private val noopRefreshCallback = DarwinRefreshCallback { }

    private fun ensureCacheLoaded() {
        if (cacheLoaded) return
        val snapshot = BookCache.load()
        booksSnapshot = snapshot.books
        tracksSnapshot = snapshot.tracksMap
        cacheLoaded = true
    }

    fun isRefreshing(): Boolean = synchronized(lock) { refreshing }

    fun cachedBooks(): List<Book> {
        ensureCacheLoaded()
        return booksSnapshot
    }

    fun cachedTracks(bookId: String): List<Track> {
        ensureCacheLoaded()
        return tracksSnapshot[bookId].orEmpty()
    }

    /** 暴露 commonMain naturalCompare，供 Swift 本地章节自然排序复用 */
    fun naturalCompare(a: String, b: String): Int = com.tingbook.shared.domain.naturalCompare(a, b)

    fun setLocalEntries(entries: List<DarwinLocalAudioEntry>) {
        synchronized(lock) { localEntries = entries.toList() }
    }

    fun clearLocalEntries() {
        synchronized(lock) { localEntries = emptyList() }
    }

    /** 互斥后台刷新：读真实配置 → 同步凭据镜像 → 逐源 scan → keepSource → 写 BookCache → 主线程回调 */
    fun refreshBooks(callback: DarwinRefreshCallback) {
        if (synchronized(lock) {
                if (refreshing) true else { refreshing = true; false }
            }) return
        ioScope.launch {
            val errors = mutableListOf<String>()
            try {
                val settings = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
                val quarkCookie = settings.getString(SettingsKeys.QUARK_COOKIE, "")
                val quarkFid = settings.getString(SettingsKeys.QUARK_FID, "")
                val quarkFidName = settings.getString(SettingsKeys.QUARK_FID_NAME, "")
                val baiduCookie = settings.getString(SettingsKeys.BAIDU_COOKIE, "")
                val baiduPath = settings.getString(SettingsKeys.BAIDU_PATH, "")
                val baiduPathName = settings.getString(SettingsKeys.BAIDU_PATH_NAME, "")
                val serverUrl = settings.getString(SettingsKeys.SERVER_URL, "")
                val webDavUser = settings.getString(SettingsKeys.USERNAME, "")
                val webDavPass = settings.getString(SettingsKeys.PASSWORD, "")
                val rootPath = settings.getString(SettingsKeys.ROOT_PATH, "")

                // 红线 3：镜像必须完整带 baiduCookie 与 WebDAV 凭据，避免抹掉百度播放凭据
                PlaybackCredentials.save(
                    PlatformBridge.keyValueStore(PlaybackCredentials.STORE_NAME),
                    PlaybackCredentials.Cred(
                        quarkCookie = quarkCookie,
                        webDavUser = webDavUser,
                        webDavPass = webDavPass,
                        baiduCookie = baiduCookie
                    )
                )

                ensureCacheLoaded()
                val oldBooks = booksSnapshot
                val oldTracks = tracksSnapshot
                val mergedBooks = mutableListOf<Book>()
                val mergedTracks = mutableMapOf<String, List<Track>>()
                var cacheChanged = false

                // LOCAL：Swift 授权目录枚举注入；空扫描保护
                val entries = synchronized(lock) { localEntries }
                if (entries.isNotEmpty()) {
                    val (localBooks, localTracks) = buildLocalScan(entries)
                    if (localBooks.isNotEmpty()) {
                        mergedBooks.addAll(localBooks)
                        mergedTracks.putAll(localTracks)
                        cacheChanged = true
                    } else {
                        keepSource(oldBooks, oldTracks, sourceIds(oldBooks, SourceType.LOCAL), mergedBooks, mergedTracks)
                    }
                }

                // WEBDAV：数据层保留，仅当 server_url 非空
                if (serverUrl.isNotBlank()) {
                    val ids = sourceIds(oldBooks, SourceType.WEBDAV)
                    try {
                        val config = WebDavConfig(
                            serverUrl = serverUrl,
                            username = webDavUser,
                            password = webDavPass,
                            rootPath = rootPath
                        )
                        val result = WebDavSource(config).scan()
                        mergedBooks.addAll(result.books)
                        mergedTracks.putAll(result.tracksByBookId)
                        cacheChanged = true
                    } catch (e: Exception) {
                        keepSource(oldBooks, oldTracks, ids, mergedBooks, mergedTracks)
                        errors.add("WebDAV 读取失败：${e.message.orEmpty()}")
                    }
                }

                // QUARK：__puus 滚动签名回写到凭据 Provider + settings
                if (quarkCookie.isNotBlank() && quarkFid.isNotBlank()) {
                    val ids = sourceIds(oldBooks, SourceType.QUARK)
                    try {
                        val source = QuarkSource(quarkCookie) { updated ->
                            PlatformBridge.credentialsProvider().updateQuarkCookie(updated)
                        }
                        val result = source.scan(quarkFid, quarkFidName)
                        mergedBooks.addAll(result.books)
                        mergedTracks.putAll(result.tracksByBookId)
                        cacheChanged = true
                    } catch (e: Exception) {
                        keepSource(oldBooks, oldTracks, ids, mergedBooks, mergedTracks)
                        errors.add("夸克读取失败：${e.message.orEmpty()}")
                    }
                }

                // BAIDU
                if (baiduCookie.isNotBlank() && baiduPath.isNotBlank()) {
                    val ids = sourceIds(oldBooks, SourceType.BAIDU)
                    try {
                        val result = BaiduSource(baiduCookie).scan(baiduPath, baiduPathName)
                        mergedBooks.addAll(result.books)
                        mergedTracks.putAll(result.tracksByBookId)
                        cacheChanged = true
                    } catch (e: Exception) {
                        keepSource(oldBooks, oldTracks, ids, mergedBooks, mergedTracks)
                        errors.add("百度网盘读取失败：${e.message.orEmpty()}")
                    }
                }

                // 红线 5/6：仅 cacheChanged == true 才原子替换快照并写 BookCache
                if (cacheChanged) {
                    booksSnapshot = mergedBooks.toList()
                    tracksSnapshot = mergedTracks.toMap()
                    BookCache.save(PlatformBridge.fileGateway(), booksSnapshot, tracksSnapshot)
                }
            } catch (e: Exception) {
                errors.add("刷新失败：${e.message.orEmpty()}")
            } finally {
                val summary = errors.joinToString(" · ")
                mainScope.launch {
                    synchronized(lock) { refreshing = false }
                    callback.invoke(summary)
                }
            }
        }
    }

    /** 登录校验：QUARK 用 QuarkSource(cookie){...}.validate()，BAIDU 用 BaiduSource(cookie).validate() */
    fun validateCookie(sourceName: String, cookie: String, callback: DarwinValidateCallback) {
        ioScope.launch {
            var finalCookie = ""
            var error = ""
            try {
                when (sourceName.uppercase()) {
                    "QUARK" -> {
                        val source = QuarkSource(cookie) { updated ->
                            PlatformBridge.credentialsProvider().updateQuarkCookie(updated)
                        }
                        val result = source.validate()
                        if (result.isSuccess) {
                            finalCookie = source.currentCookie
                        } else {
                            error = result.exceptionOrNull()?.message.orEmpty().ifBlank { "登录已失效，请重新登录" }
                        }
                    }
                    "BAIDU" -> {
                        val source = BaiduSource(cookie)
                        val result = source.validate()
                        if (result.isSuccess) {
                            finalCookie = source.currentCookie
                        } else {
                            error = result.exceptionOrNull()?.message.orEmpty().ifBlank { "登录已失效，请重新登录" }
                        }
                    }
                    else -> error = "不支持的书源：$sourceName"
                }
            } catch (e: Exception) {
                error = "登录失败：${e.message.orEmpty()}"
            }
            mainScope.launch { callback.invoke(finalCookie, error) }
        }
    }

    /** 书架顶层条目：sourceName = QUARK / BAIDU / LOCAL（LOCAL 收录 LOCAL+WEBDAV） */
    fun libraryItems(
        sourceName: String,
        query: String,
        progressMap: Map<String, ListenProgress>
    ): DarwinLibrarySnapshot {
        ensureCacheLoaded()
        val prog = if (progressMap.isEmpty()) ProgressStore.loadAll() else progressMap
        val allowed = when (sourceName.uppercase()) {
            "BAIDU" -> setOf(SourceType.BAIDU)
            "LOCAL" -> setOf(SourceType.LOCAL, SourceType.WEBDAV)
            else -> setOf(SourceType.QUARK)
        }
        val scoped = booksSnapshot.filter { it.source in allowed }
        val kw = query.trim()
        val items: List<LibraryItem>
        val groups: Map<String, BookGroup>
        if (kw.isNotEmpty()) {
            val matched = scoped.filter { book ->
                book.title.contains(kw, ignoreCase = true) ||
                    book.shortTitle.contains(kw, ignoreCase = true) ||
                    book.group.contains(kw, ignoreCase = true)
            }
            items = buildFlatLibraryItems(matched, prog)
            groups = emptyMap()
        } else {
            val built = buildLibraryItems(scoped, prog)
            items = built.first
            groups = built.second
        }
        val useShortTitle = kw.isNotEmpty()
        return DarwinLibrarySnapshot(
            items = items.map { buildDarwinItem(it, prog, useShortTitle) },
            groupIds = groups.keys.toList()
        )
    }

    /** 子书架本级条目：子书夹 + 直接散落的册，按最近收听降序（buildFolderItems） */
    fun folderItems(
        groupId: String,
        progressMap: Map<String, ListenProgress>
    ): List<DarwinLibraryItem> {
        ensureCacheLoaded()
        val prog = if (progressMap.isEmpty()) ProgressStore.loadAll() else progressMap
        val group = buildLibraryItems(booksSnapshot, prog).second[groupId] ?: return emptyList()
        return buildFolderItems(group, prog).map { buildDarwinItem(it, prog, useShortTitle = true) }
    }

    /** 子夹整棵子树「继续播放」目标：recentBook ?: allBooks.firstOrNull() */
    fun groupRecentBook(groupId: String): Book? {
        ensureCacheLoaded()
        val group = buildLibraryItems(booksSnapshot, ProgressStore.loadAll()).second[groupId] ?: return null
        return group.recentBook ?: group.allBooks.firstOrNull()
    }

    /** 最近播放：books ∩ progressMap.hasProgress，按 updatedAt 降序 */
    fun recentItems(
        progressMap: Map<String, ListenProgress>
    ): List<DarwinRecentItem> {
        ensureCacheLoaded()
        val prog = if (progressMap.isEmpty()) ProgressStore.loadAll() else progressMap
        return booksSnapshot
            .mapNotNull { book -> prog[book.id]?.takeIf { it.hasProgress }?.let { book to it } }
            .sortedByDescending { it.second.updatedAt }
            .map { (book, p) ->
                DarwinRecentItem(
                    book = book,
                    progress = p,
                    trackTitle = tracksSnapshot[book.id]?.getOrNull(p.trackIndex)?.title
                        ?: "第 ${p.trackIndex + 1} 集",
                    sourceLabel = sourceLabel(book.source),
                    progressFraction = if (book.trackCount > 0)
                        ((p.trackIndex + 1).toFloat() / book.trackCount).coerceIn(0f, 1f)
                    else 0f
                )
            }
    }

    /** 与 SourceImportScreen.kt:245-262 逐字等价 */
    fun sourceStatusSummary(): String {
        val settings = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
        val quarkCookie = settings.getString(SettingsKeys.QUARK_COOKIE, "")
        val quarkFid = settings.getString(SettingsKeys.QUARK_FID, "")
        val baiduCookie = settings.getString(SettingsKeys.BAIDU_COOKIE, "")
        val baiduPath = settings.getString(SettingsKeys.BAIDU_PATH, "")
        val localRoot = settings.getString(SettingsKeys.LOCAL_ROOT, "")
        val labels = mutableListOf<String>()
        if (quarkCookie.isNotBlank()) labels.add(if (quarkFid.isNotBlank()) "已登录夸克" else "夸克待选目录")
        if (baiduCookie.isNotBlank()) labels.add(if (baiduPath.isNotBlank()) "已登录百度" else "百度待选目录")
        if (localRoot.isNotBlank()) labels.add("本地已设置")
        return if (labels.isEmpty()) "未配置" else labels.joinToString(" · ")
    }

    fun saveQuarkDir(fid: String, name: String) {
        val settings = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
        settings.putString(SettingsKeys.QUARK_FID, fid, true)
        settings.putString(SettingsKeys.QUARK_FID_NAME, name, true)
        refreshBooks(noopRefreshCallback)
    }

    fun saveBaiduDir(path: String, name: String) {
        val settings = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
        settings.putString(SettingsKeys.BAIDU_PATH, path, true)
        settings.putString(SettingsKeys.BAIDU_PATH_NAME, name, true)
        refreshBooks(noopRefreshCallback)
    }

    fun clearQuark() {
        val settings = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
        settings.remove(SettingsKeys.QUARK_COOKIE, true)
        settings.remove(SettingsKeys.QUARK_FID, true)
        settings.remove(SettingsKeys.QUARK_FID_NAME, true)
        syncCredentialMirror()
        refreshBooks(noopRefreshCallback)
    }

    fun clearBaidu() {
        val settings = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
        settings.remove(SettingsKeys.BAIDU_COOKIE, true)
        settings.remove(SettingsKeys.BAIDU_PATH, true)
        settings.remove(SettingsKeys.BAIDU_PATH_NAME, true)
        syncCredentialMirror()
        refreshBooks(noopRefreshCallback)
    }

    fun saveLocalRoot(path: String) {
        PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
            .putString(SettingsKeys.LOCAL_ROOT, path, true)
        refreshBooks(noopRefreshCallback)
    }

    private fun syncCredentialMirror() {
        val settings = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
        PlaybackCredentials.save(
            PlatformBridge.keyValueStore(PlaybackCredentials.STORE_NAME),
            PlaybackCredentials.Cred(
                quarkCookie = settings.getString(SettingsKeys.QUARK_COOKIE, ""),
                webDavUser = settings.getString(SettingsKeys.USERNAME, ""),
                webDavPass = settings.getString(SettingsKeys.PASSWORD, ""),
                baiduCookie = settings.getString(SettingsKeys.BAIDU_COOKIE, "")
            )
        )
    }

    private fun sourceIds(books: List<Book>, source: SourceType): Set<String> =
        books.filter { it.source == source }.map { it.id }.toSet()

    private fun keepSource(
        oldBooks: List<Book>,
        oldTracks: Map<String, List<Track>>,
        ids: Set<String>,
        outBooks: MutableList<Book>,
        outTracks: MutableMap<String, List<Track>>
    ) {
        oldBooks.filter { it.id in ids }.forEach { book ->
            if (outBooks.none { it.id == book.id }) outBooks.add(book)
            oldTracks[book.id]?.let { if (!outTracks.containsKey(book.id)) outTracks[book.id] = it }
        }
    }

    private fun buildLocalScan(
        entries: List<DarwinLocalAudioEntry>
    ): Pair<List<Book>, Map<String, List<Track>>> {
        val grouped = entries.groupBy { it.bookKey }
        val books = mutableListOf<Book>()
        val tracksMap = mutableMapOf<String, List<Track>>()
        for ((bookKey, raw) in grouped) {
            if (bookKey.isBlank() || raw.isEmpty()) continue
            val bookId = "local:$bookKey"
            if (books.any { it.id == bookId }) continue
            val sorted = raw.sortedWith { a, b ->
                val byIndex = a.index.compareTo(b.index)
                if (byIndex != 0) byIndex else com.tingbook.shared.domain.naturalCompare(a.trackTitle, b.trackTitle)
            }
            val bookTitle = raw.first().bookTitle.ifBlank { bookKey.substringAfterLast('/', bookKey) }
            val tracks = sorted.mapIndexed { idx, entry ->
                Track(
                    id = "$bookId/${entry.trackPath}",
                    title = entry.trackTitle.ifBlank { entry.trackPath.substringAfterLast('/') },
                    bookId = bookId,
                    bookTitle = bookTitle,
                    source = SourceType.LOCAL,
                    path = entry.trackPath,
                    index = idx,
                    size = entry.size,
                    durationMs = 0L,
                    ext = entry.ext
                )
            }
            books.add(
                Book(
                    id = bookId,
                    title = bookTitle,
                    source = SourceType.LOCAL,
                    path = bookKey,
                    trackCount = tracks.size,
                    addedAt = currentTimeMillis(),
                    cover = "",
                    group = raw.first().group.ifBlank { "未分组" },
                    shortTitle = raw.first().shortTitle.ifBlank { bookTitle }
                )
            )
            tracksMap[bookId] = tracks
        }
        return books.toList() to tracksMap.toMap()
    }

    private fun buildDarwinItem(
        item: LibraryItem,
        progressMap: Map<String, ListenProgress>,
        useShortTitle: Boolean
    ): DarwinLibraryItem = when (item) {
        is LibraryItem.Folder -> {
            val group = item.group
            val progress = group.recentProgress
            val hasProgress = progress != null && progress.hasProgress
            val coverBook = group.allBooks.firstOrNull { it.cover.isNotBlank() }
            val sourceName = group.id.removePrefix("group:").substringBefore(":")
            DarwinLibraryItem(
                isFolder = true,
                groupId = group.id,
                title = group.title,
                bookId = group.recentBook?.id.orEmpty(),
                sourceName = sourceName,
                subtitle = "${group.bookCount} 册 · ${group.trackCount} 集",
                progressText = if (hasProgress && progress != null)
                    "第 ${progress.trackIndex + 1} 集 · ${formatShort(progress.positionMs)}"
                else "还没听过",
                hasProgress = hasProgress,
                progressFraction = if (hasProgress && progress != null && group.recentBook != null &&
                    group.recentBook.trackCount > 0
                ) ((progress.trackIndex + 1).toFloat() / group.recentBook.trackCount).coerceIn(0f, 1f)
                else 0f,
                coverBookId = (coverBook ?: group.allBooks.firstOrNull())?.id.orEmpty(),
                coverPath = coverBook?.cover.orEmpty(),
                bookCount = group.bookCount,
                trackCount = group.trackCount
            )
        }
        is LibraryItem.BookItem -> {
            val book = item.book
            val progress = progressMap[book.id]
            val hasProgress = progress != null && progress.hasProgress
            DarwinLibraryItem(
                isFolder = false,
                groupId = "",
                title = if (useShortTitle) book.shortTitle.ifBlank { book.title } else book.title,
                bookId = book.id,
                sourceName = book.source.name,
                subtitle = "${book.trackCount} 集 · ${sourceLabel(book.source)}",
                progressText = if (hasProgress && progress != null)
                    "第 ${progress.trackIndex + 1} 集 · ${formatShort(progress.positionMs)}"
                else "还没听过",
                hasProgress = hasProgress,
                progressFraction = if (hasProgress && progress != null && book.trackCount > 0)
                    ((progress.trackIndex + 1).toFloat() / book.trackCount).coerceIn(0f, 1f)
                else 0f,
                coverBookId = book.id,
                coverPath = book.cover,
                bookCount = 1,
                trackCount = book.trackCount
            )
        }
    }

    private fun sourceLabel(source: SourceType): String = when (source) {
        SourceType.LOCAL -> "本地"
        SourceType.WEBDAV -> "WebDAV"
        SourceType.QUARK -> "夸克"
        SourceType.BAIDU -> "百度"
    }

    private fun formatShort(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0L)
        val minutes = total / 60
        val seconds = total % 60
        return "${minutes.toString().padStart(2, '0')}:${seconds.toString().padStart(2, '0')}"
    }
}

// ============================================================================
// P6 §3.3 DarwinPlaybackBridge（snapshot / tick 双通道，避免 400ms tick 重组整页）
// ============================================================================

@ObjCName("DarwinPlaybackSnapshot")
class DarwinPlaybackSnapshot(
    val playlist: List<Track>,
    val currentIndex: Int,
    val currentTrack: Track?,
    val isPlaying: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
    val error: String?,
    val loading: Boolean,
    val sleepModeName: String,
    val sleepEpisodesLeft: Int,
    val sleepRemainingMs: Long,
    val currentBookId: String,
    val trackStates: Map<String, TrackPlayState>,
    val progressMap: Map<String, ListenProgress>,
    val audioFocusEnabled: Boolean,
    val globalSkip: SkipSettings,
    val bookSkipOverride: SkipSettings?
)

@ObjCName("DarwinPlaybackSnapshotCallback")
fun interface DarwinPlaybackSnapshotCallback {
    fun invoke(snapshot: DarwinPlaybackSnapshot)
}

@ObjCName("DarwinPlaybackTickCallback")
fun interface DarwinPlaybackTickCallback {
    fun invoke(
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
        loading: Boolean,
        error: String?,
        sleepModeName: String,
        sleepEpisodesLeft: Int,
        sleepRemainingMs: Long
    )
}

@ObjCName("DarwinPlaybackBridge")
object DarwinPlaybackBridge {
    private val lock = SynchronizedObject()
    private val snapshotCallbacks = mutableListOf<DarwinPlaybackSnapshotCallback>()
    private val tickCallbacks = mutableListOf<DarwinPlaybackTickCallback>()

    private fun state(): PlaybackState =
        DarwinPlatformRegistration.activeCoordinator?.state ?: PlaybackState()

    fun currentSnapshot(): DarwinPlaybackSnapshot {
        val s = state()
        return DarwinPlaybackSnapshot(
            playlist = s.playlist,
            currentIndex = s.currentIndex,
            currentTrack = s.currentTrack,
            isPlaying = s.isPlaying,
            positionMs = s.positionMs,
            durationMs = s.durationMs,
            speed = s.speed,
            error = s.error,
            loading = s.loading,
            sleepModeName = s.sleepMode.name,
            sleepEpisodesLeft = s.sleepEpisodesLeft,
            sleepRemainingMs = s.sleepRemainingMs,
            currentBookId = s.currentBookId,
            trackStates = s.trackStates,
            progressMap = s.progressMap,
            audioFocusEnabled = s.audioFocusEnabled,
            globalSkip = s.globalSkip,
            bookSkipOverride = s.bookSkipOverride
        )
    }

    fun subscribeSnapshot(callback: DarwinPlaybackSnapshotCallback): CancelHandle {
        synchronized(lock) { snapshotCallbacks.add(callback) }
        return CancelHandle(Job()) { removeSnapshot(callback) }
    }

    fun subscribeTick(callback: DarwinPlaybackTickCallback): CancelHandle {
        synchronized(lock) { tickCallbacks.add(callback) }
        return CancelHandle(Job()) { removeTick(callback) }
    }

    /** 必须在主线程调用；coordinator.onEvent(event) 后按事件类型分级广播 */
    fun pump(event: PlaybackEvent) {
        DarwinPlatformRegistration.activeCoordinator?.onEvent(event)
        val tickOnly = event is PlaybackEvent.PositionTick
        val s = state()
        val snapshot = if (tickOnly) null else currentSnapshotFor(s)
        synchronized(lock) {
            if (snapshot != null) {
                snapshotCallbacks.toList().forEach { it.invoke(snapshot) }
            }
            tickCallbacks.toList().forEach { cb ->
                cb.invoke(
                    s.positionMs, s.durationMs, s.isPlaying, s.loading, s.error,
                    s.sleepMode.name, s.sleepEpisodesLeft, s.sleepRemainingMs
                )
            }
        }
    }

    private fun currentSnapshotFor(s: PlaybackState): DarwinPlaybackSnapshot = DarwinPlaybackSnapshot(
        playlist = s.playlist,
        currentIndex = s.currentIndex,
        currentTrack = s.currentTrack,
        isPlaying = s.isPlaying,
        positionMs = s.positionMs,
        durationMs = s.durationMs,
        speed = s.speed,
        error = s.error,
        loading = s.loading,
        sleepModeName = s.sleepMode.name,
        sleepEpisodesLeft = s.sleepEpisodesLeft,
        sleepRemainingMs = s.sleepRemainingMs,
        currentBookId = s.currentBookId,
        trackStates = s.trackStates,
        progressMap = s.progressMap,
        audioFocusEnabled = s.audioFocusEnabled,
        globalSkip = s.globalSkip,
        bookSkipOverride = s.bookSkipOverride
    )

    internal fun removeSnapshot(callback: DarwinPlaybackSnapshotCallback) {
        synchronized(lock) { snapshotCallbacks.remove(callback) }
    }

    internal fun removeTick(callback: DarwinPlaybackTickCallback) {
        synchronized(lock) { tickCallbacks.remove(callback) }
    }
}
