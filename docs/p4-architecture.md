# 听书 App KMP 重构 · P4 增量架构设计与有序任务分解

> 作者：高见远（架构师） · 工程：`F:/tingbook-kmp` · 阶段：P4（播放决策下沉）
> 硬约束：**只写本设计文档，不改任何业务代码，严禁触碰 `F:/tingbook-android`**；P4 不启用 iOS target、不写宿主接线代码。
> 契约基线：`docs/p2-architecture.md` §3/§5/§10、`docs/p3-architecture.md` §3/§5/§10。老大决策不变：iOS 14–16、iOS 全量 MobileVLCKit、CI pin `macos-15` + Xcode 16.4 + Kotlin 2.2.10 不动。

---

## 0. 范围与基线

### 0.1 P0–P3 已验证基线（不得破坏）

- P1：`domain/ResumeRules.kt`（`pickResumeMs(trackId, trackPositions, trackStates)`）、`domain/SkipRules.kt`（`effective`/`introSeekMs`/`outroSeekMs`/`shouldAutoSkipIntro`/`shouldAutoSkipOutro`）、`model/{Models,TrackPlayState}`、`playback/VlcOptions.kt`、`platform/PlatformClock.kt`。
- P2：Ktor 3.2.3、`codec/JsonOpt`、`remote/{QuarkSource,BaiduSource,WebDavSource,RemoteLinkProbe,RemoteSource}`、`playback/{RemoteProfile,WmaHeader}`、`expect object PlatformBridge`（凭据 Provider + 诊断）、`androidMain/android/AndroidBridge.bindHost`。
- P3：`platform/{KeyValueStore,FileGateway,PlatformBridge(+4 存储成员)}`、`storage/{SettingsKeys,SettingsStore,BookCache,ProgressStore,BookSkipStore,BookSpeedStore,DownloadLinkCache,PlaybackCredentials}`；全量测试绿。

### 0.2 P4 下沉范围（Android 原文件只读参考）

| 原文件 | 下沉内容 | 去向 |
|---|---|---|
| `player/PlayerController.kt`（2039 行） | 进度/重播、切集跳过根因、占位守卫与补链队列、片头片尾跳过与睡眠守卫、已听完四入口、队列与配置、sleep timer、窗口解析与代次守卫 | `commonMain/playback/decision/*` 纯状态机 + 协调器 |
| `player/PlaybackService.kt:314-345`（`AppState`） | `skipIntroSeconds/outroSeconds/enabled`、`audioFocusEnabled`、`currentBookId`、`bookSkipOverride`、`effectiveSkip()` | `PlaybackState` + `PlaybackRules.effectiveSkip` |

**留在平台层（不进 commonMain）**：Media3 `MediaController`/`ExoPlayer`、`VLCAudioPlayer`、`RemoteAudioDownloader`、`AudioCacheCleaner`、`Handler` 轮询线程、`SessionToken`/`MediaSessionService`、`WmaHeader` 探测结果注入 ExoPlayer 解码参数、`RemoteLinkProbe` 错误嗅探的引擎错误码映射。

---

## Part A：增量架构

### 1. Implementation Approach（难点与选型）

#### 1.1 核心难点

1. **把 2039 行 Android 控制器拆成纯决策 + 副作用**：采用「`(State, Event) → (State, List<Command>)`」纯归约函数 `PlaybackDecisionEngine.reduce`，不持有 `Context`/`MediaController`/`Handler`/`CoroutineScope`。所有引擎动作、磁盘写入、网络换链、缓存清理均以 `PlaybackCommand` 表达，由 `PlaybackCoordinator` 经 `EngineSink` / `PlaybackServices` 执行。这使 v5.25 等现网修复可用毫秒级纯单测锁定，且 iOS 端可零改写复用。
2. **v5.25 切集跳过根因**：原 `onMediaItemTransition` 无条件恢复旧进度（已听完集 `trackPositions≈片尾 → seek 片尾 → autoSkip next`），且 Media3/VLC 的 transition reason 两套常量都含 `0` 不可靠。修法：统一用 P1 `pickResumeMs`（completed→0，不写 `pendingResumeMs`），**事件不含 reason**；自然推进另以显式 `AutoAdvanced(oldIndex, oldPositionMs)` 表达，仅此入口标已完成。
3. **占位守卫 + 待补队列防递归**：窗口 `[center-2, center+10]` 外章节用 `https://tingbook.invalid/{id}` 占位；切到占位集先 `Pause` 并记录播放意愿，再 `RequestResolveAndJump`。补链忙时登记 `pendingResolveCenter`/`pendingJumpIndex`；`drainPendingResolve` **先清空字段再重入**（防自递归），跳转优先级高于窗口补链；补链失败 `Pause` + `_error`，**不做 `onPlayerError` 自动重试、不清理登录缓存**（防死循环）。
4. **睡眠守卫与 `outroTriggered=false`**：片尾自动跳集命中「播完本集停止」时必须把 `outroTriggered` 复位为 `false`，否则后续手动切集会误标当前集已听完；`cancelSleep` 同时作废 `resumeAfterPlaceholderResolve`。
5. **代次与列表身份守卫**：`playGeneration`/`trackGeneration` 在 `PlayBook`、`SeekToIndex`、`MediaItemTransition` 自增；异步换链结果携带捕获的代次与列表快照，不匹配一律丢弃，避免切书后旧结果按新索引写列表/进度/错误。

#### 1.2 依赖选型

**新增第三方依赖：无。** 复用 P1 `domain/*`、P2 `remote/*`+`playback/RemoteProfile`+`codec/JsonOpt`、P3 `storage/*`+`KeyValueStore`+`PlatformBridge`；协程仅用于 `PlaybackCoordinator` 的挂起换链（已在 `kotlinx-coroutines-core:1.9.0`）。`shared/build.gradle.kts` 不改。

#### 1.3 模块与包结构图

```mermaid
graph TB
  subgraph KMP["F:/tingbook-kmp · :shared"]
    subgraph CM["commonMain · com.tingbook.shared.*"]
      subgraph DEC["playback/decision (P4 新)"]
        ST["PlaybackState.kt<br/>PlaybackState · SleepMode"]
        EV["PlaybackEvent.kt<br/>18 类事件（无 Media3 reason）"]
        CMD["PlaybackCommand.kt<br/>引擎/存储/换链副作用"]
        RULES["PlaybackRules.kt<br/>effectiveSkip · windowRange<br/>isPlaceholder · clampIntro · 文案"]
        ENG["PlaybackDecisionEngine.kt<br/>reduce(state,event) 纯归约"]
        SINK["EngineSink.kt<br/>平台引擎适配接口"]
        SVC["PlaybackServices.kt<br/>LinkResolver + Services 接口"]
        SSVC["SharedPlaybackServices.kt<br/>P2/P3 落地：缓存换链/进度/完成"]
        COORD["PlaybackCoordinator.kt<br/>事件泵 + 命令执行 + 代次守卫"]
      end
      P1["domain/{ResumeRules,SkipRules}<br/>model/{Models,TrackPlayState}"]
      P2["remote/{QuarkSource,BaiduSource,RemoteSource}<br/>playback/{RemoteProfile,VlcOptions}"]
      P3["storage/{ProgressStore,BookSkipStore,BookSpeedStore,<br/>DownloadLinkCache,PlaybackCredentials}<br/>platform/PlatformBridge"]
    end
    subgraph AM["androidMain / jvmMain（P4 不新增宿主代码）"]
      A1["PlatformBridge actual（P2/P3）<br/>AndroidBridge.bindHost（P2/P3，P4 不改）"]
    end
    subgraph IM["iosMain（P5 启用，仅约束）"]
      I1["VlcKitEngineSink（全量 MobileVLCKit）<br/>经 VlcOptions 唯一媒体选项来源"]
    end
    subgraph CT["commonTest"]
      CT1["P4DecisionEngineTest · P4CoordinatorTest<br/>P4AutoAdvanceAndResumeTest<br/>P4PlaceholderAndResolveTest<br/>P4EngineSinkContractTest · P4SleepAndSkipTest<br/>P4IosVlcKitContractTest · P4IntegrationTest ..."]
    end
    subgraph HOST["未来宿主（P5/P6，P4 零改动）"]
      AH["Android 薄适配：EngineSink→Media3/VLC<br/>回调→PlaybackEvent"]
      IH["iOS 薄适配：EngineSink→MobileVLCKit<br/>回调→PlaybackEvent"]
    end
  end

  ENG --> RULES
  ENG --> P1
  COORD --> ENG
  COORD --> SINK
  COORD --> SVC
  SSVC --> SVC
  SSVC --> P2
  SSVC --> P3
  DEC --> CM
  CM --> AM
  CM -.P5.-> IM
  CM --> CT
  AH -.实现.-> SINK
  IH -.实现.-> SINK
  AH -.上报.-> COORD
  IH -.上报.-> COORD
  LEGACY["F:/tingbook-android (只读参考，P4 零改动)"] -.语义对照，无编译依赖.-> DEC
```

### 2. File List（相对 `F:/tingbook-kmp`）

**新增 · commonMain（9）**
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackState.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackEvent.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackCommand.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackRules.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackDecisionEngine.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/EngineSink.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackServices.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/SharedPlaybackServices.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackCoordinator.kt`

**新增 · commonTest（10）**
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4RegressionFixtures.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4DecisionEngineTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4CoordinatorTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4AutoAdvanceAndResumeTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4PlaceholderAndResolveTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4EngineSinkContractTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4SleepAndSkipTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4IosVlcKitContractTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4IntegrationTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P4QaBoundaryTest.kt`

**新增 · jvmTest（1）**
- `shared/src/jvmTest/kotlin/com/tingbook/shared/P4JvmStateMachineTest.kt`

**修改**：无（P4 不修改 `PlatformBridge`、`AndroidBridge`、`build.gradle.kts` 或任何 Android 文件）。

---

### 3. Data Structures and Interfaces（精确签名）

#### 3.1 状态

```kotlin
// playback/decision/PlaybackState.kt
package com.tingbook.shared.playback.decision

enum class SleepMode { OFF, EPISODES, MINUTES, CURRENT_EPISODE }

data class PlaybackState(
    val playlist: List<Track> = emptyList(),
    val currentIndex: Int = -1,
    val currentTrack: Track? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val trackPositions: Map<String, Long> = emptyMap(),   // trackId -> positionMs（权威）
    val trackStates: Map<String, TrackPlayState> = emptyMap(),
    val progressMap: Map<String, ListenProgress> = emptyMap(),
    val lastPersistMs: Long = 0L,
    val introSkipped: Boolean = false,
    val outroTriggered: Boolean = false,
    val pendingResumeMs: Long = 0L,                      // >0 期间禁止写进度
    val suppressResumeTrackId: String? = null,
    val error: String? = null,
    val loading: Boolean = false,
    val speed: Float = 1f,
    val globalSkip: SkipSettings = SkipSettings(),
    val bookSkipOverride: SkipSettings? = null,
    val currentBookId: String = "",
    val audioFocusEnabled: Boolean = true,

    // 网盘占位与补链队列（v5.25）
    val lastQuarkTracks: List<Track> = emptyList(),      // 原始 path，供 retryResolve
    val lastQuarkIndex: Int = 0,
    val lastRemoteSource: SourceType = SourceType.QUARK,
    val resolvingWindow: Boolean = false,
    val pendingResolveCenter: Int? = null,
    val pendingJumpIndex: Int? = null,
    val resumeAfterPlaceholderResolve: Boolean = false,

    // 定时关闭
    val sleepMode: SleepMode = SleepMode.OFF,
    val sleepEpisodesLeft: Int = 0,
    val sleepEndAtMs: Long = 0L,
    val sleepRemainingMs: Long = 0L,

    // 异步任务代次守卫（v5.50）
    val playGeneration: Int = 0,
    val trackGeneration: Int = 0
) {
    val currentPlaylistTrack: Track? get() = playlist.getOrNull(currentIndex)
}
```

#### 3.2 事件（无任何 Media3 / VLCKit 类型）

```kotlin
// playback/decision/PlaybackEvent.kt
sealed interface PlaybackEvent {
    data class PlayBook(
        val tracks: List<Track>,
        val startIndex: Int = 0,
        val startFromProgress: Boolean = false,
        val manualPick: Boolean = false
    ) : PlaybackEvent
    data class EnginePlayingChanged(val isPlaying: Boolean) : PlaybackEvent
    data class EngineReady(val positionMs: Long, val durationMs: Long) : PlaybackEvent
    /** 400ms 轮询：统一驱动 autoSkip、进度限频落盘与 sleep 倒计时 */
    data class PositionTick(val positionMs: Long, val durationMs: Long, val nowMs: Long) : PlaybackEvent
    /** 目标集变化；v5.25 关键：不含 transition reason */
    data class MediaItemTransition(val newIndex: Int) : PlaybackEvent
    /** 自然播完切下一集（仅 DISCONTINUITY_REASON_AUTO_TRANSITION）→ 标旧集已完成 */
    data class AutoAdvanced(val oldIndex: Int, val oldPositionMs: Long) : PlaybackEvent
    /** 手动切集导致的 discontinuity → 仅存档旧集位置，不标完成 */
    data class ManualSwitch(val oldIndex: Int, val oldPositionMs: Long) : PlaybackEvent
    /** 最后一集 STATE_ENDED / VLC EndReached */
    data class EngineCompleted(val index: Int) : PlaybackEvent
    data class EngineError(val message: String, val isPlaceholderNetworkFailure: Boolean = false) : PlaybackEvent

    data object Next : PlaybackEvent
    data object Previous : PlaybackEvent
    data class SeekTo(val ms: Long) : PlaybackEvent
    data object ReplayCurrent : PlaybackEvent
    data class SeekToIndex(val index: Int) : PlaybackEvent
    data object TogglePlay : PlaybackEvent
    data object PauseActive : PlaybackEvent
    data object ClearError : PlaybackEvent
    data object FlushProgress : PlaybackEvent
    data object RetryResolve : PlaybackEvent
    data class RestartBook(val tracks: List<Track>) : PlaybackEvent
    data class ClearBookProgress(val bookId: String, val trackIds: List<String> = emptyList()) : PlaybackEvent

    data class SetSpeed(val speed: Float) : PlaybackEvent
    data class SetAudioFocus(val enabled: Boolean) : PlaybackEvent
    data class UpdateGlobalSkip(val settings: SkipSettings) : PlaybackEvent
    data class UpdateBookSkipOverride(val settings: SkipSettings?) : PlaybackEvent
    data object SkipIntro : PlaybackEvent
    data object SkipOutro : PlaybackEvent

    data class SetSleepEpisodes(val n: Int) : PlaybackEvent
    data class SetSleepMinutes(val minutes: Int, val nowMs: Long) : PlaybackEvent
    data object SetSleepCurrentEpisode : PlaybackEvent
    data object CancelSleep : PlaybackEvent

    // —— 异步补链结果（由 Coordinator 携带代次回灌） ——
    data class ResolveWindowStarted(val center: Int, val playGeneration: Int, val trackGeneration: Int) : PlaybackEvent
    data class ResolveWindowSucceeded(
        val playGeneration: Int, val trackGeneration: Int,
        val resolvedTracks: List<Track>, val resolvedIndices: List<Int>
    ) : PlaybackEvent
    data class ResolveWindowFailed(
        val playGeneration: Int, val trackGeneration: Int,
        val reason: String, val limitedFids: Set<String>
    ) : PlaybackEvent
    data class ResolveJumpSucceeded(
        val playGeneration: Int, val trackGeneration: Int,
        val index: Int, val resolvedTracks: List<Track>, val resolvedIndices: List<Int>,
        val result: ResolveResult
    ) : PlaybackEvent
    data class ResolveJumpFailed(
        val playGeneration: Int, val trackGeneration: Int,
        val reason: String, val limitedFids: Set<String>
    ) : PlaybackEvent
    /** 一轮补链结束；state 先清 resolvingWindow 再 drain（防递归） */
    data class ResolveFinished(val playGeneration: Int, val trackGeneration: Int) : PlaybackEvent
}
```

#### 3.3 命令（纯副作用描述）

```kotlin
// playback/decision/PlaybackCommand.kt
sealed interface PlaybackCommand {
    enum class PauseReason { PLACEHOLDER_GUARD, SLEEP_STOP, RESOLVE_FAILED, USER, ENGINE }

    data class LoadPlaylist(
        val tracks: List<Track>, val startIndex: Int,
        val resumeMs: Long, val keepPlaying: Boolean
    ) : PlaybackCommand
    data class SeekTo(val index: Int?, val positionMs: Long, val keepPlaying: Boolean) : PlaybackCommand
    data class ReplaceItems(val indices: List<Int>, val tracks: List<Track>) : PlaybackCommand
    data class Pause(val reason: PauseReason) : PlaybackCommand
    data object Play : PlaybackCommand
    data class SetSpeed(val speed: Float) : PlaybackCommand
    data class SetAudioFocus(val enabled: Boolean) : PlaybackCommand
    data class EmitError(val message: String) : PlaybackCommand
    data object ClearError : PlaybackCommand

    data class PersistTrackPosition(val trackId: String, val positionMs: Long) : PlaybackCommand
    data class PersistBookProgress(val progress: ListenProgress) : PlaybackCommand
    data class MarkCompleted(val trackId: String) : PlaybackCommand
    data class ClearCompleted(val trackIds: List<String>) : PlaybackCommand
    data class ClearLinkCache(val keys: List<String>) : PlaybackCommand
    data object TrimCacheOnEpisodeCompleted : PlaybackCommand
    data class LogDiagnostics(val tag: String, val message: String) : PlaybackCommand

    data class RequestResolveWindow(val center: Int, val playGeneration: Int, val trackGeneration: Int) : PlaybackCommand
    data class RequestResolveAndJump(val index: Int, val playGeneration: Int, val trackGeneration: Int) : PlaybackCommand
}
```

#### 3.4 纯规则与归约引擎

```kotlin
// playback/decision/PlaybackRules.kt
object PlaybackRules {
    const val INVALID_URL_PREFIX = "https://tingbook.invalid/"
    const val WINDOW_BEFORE = 2
    const val WINDOW_AFTER = 10          // v5.25：6→10
    const val PERSIST_THROTTLE_MS = 3_000L
    const val TRACK_DELTA_MS = 2_000L
    const val RESUME_SEEK_TOLERANCE_MS = 1_500L

    fun effectiveSkip(state: PlaybackState): SkipSettings =
        SkipRules.effective(state.globalSkip, state.bookSkipOverride)

    fun resumeMsFor(trackId: String, state: PlaybackState): Long =
        pickResumeMs(trackId, state.trackPositions, state.trackStates)

    fun isPlaceholder(track: Track?): Boolean =
        track != null && track.path.startsWith(INVALID_URL_PREFIX)
    fun isRemoteNetDisk(source: SourceType?): Boolean =
        source == SourceType.QUARK || source == SourceType.BAIDU
    fun netDiskLabel(source: SourceType?): String =
        if (source == SourceType.BAIDU) "百度网盘" else "夸克"
    fun windowRange(center: Int, lastIndex: Int): IntRange =
        (center - WINDOW_BEFORE).coerceAtLeast(0)..(center + WINDOW_AFTER).coerceAtMost(lastIndex)
    fun stripPlaceholder(path: String): String = path.removePrefix(INVALID_URL_PREFIX)
    fun placeholderFor(path: String): String = INVALID_URL_PREFIX + path
    fun sanitizeSpeed(speed: Float): Float =
        if (speed.isFinite() && speed > 0f) speed.coerceIn(0.5f, 3.0f) else 1f
    fun clampIntroPosition(pos: Long, durationMs: Long, skip: SkipSettings): Long
    fun resolveErrorMessage(reason: String, limitedFids: Set<String>, source: SourceType?): String
    fun shouldStopAfterCurrentEpisode(state: PlaybackState): Boolean =
        state.sleepMode == SleepMode.CURRENT_EPISODE
    fun sleepStopsOnSwitch(state: PlaybackState): Boolean =
        shouldStopAfterCurrentEpisode(state) ||
            (state.sleepMode == SleepMode.EPISODES && state.sleepEpisodesLeft <= 1)
}

// playback/decision/PlaybackDecisionEngine.kt
class PlaybackDecisionEngine(initialState: PlaybackState = PlaybackState()) {
    val state: PlaybackState get() = current
    private var current: PlaybackState = initialState

    fun submit(event: PlaybackEvent): List<PlaybackCommand> {
        val (next, commands) = reduce(current, event)
        current = next
        return commands
    }

    companion object {
        /** 纯归约：(State, Event) → (State, List<Command>)，零 I/O、零平台类型 */
        fun reduce(state: PlaybackState, event: PlaybackEvent): Pair<PlaybackState, List<PlaybackCommand>>
    }
}
```

#### 3.5 引擎适配接口与服务接口

```kotlin
// playback/decision/EngineSink.kt —— 平台媒体引擎唯一对接契约（无 Media3 / VLCKit 类型）
interface EngineSink {
    fun loadPlaylist(command: PlaybackCommand.LoadPlaylist)
    fun seekTo(command: PlaybackCommand.SeekTo)
    fun replaceItems(command: PlaybackCommand.ReplaceItems)
    fun pause(reason: PlaybackCommand.PauseReason)
    fun play()
    fun setSpeed(speed: Float)
    fun setAudioFocus(enabled: Boolean)
    fun clearError()
    fun onError(message: String)
}

// playback/decision/PlaybackServices.kt
interface LinkResolver {
    suspend fun resolve(paths: List<String>, source: SourceType, cookie: String): Result<ResolveResult>
}

interface PlaybackServices : LinkResolver {
    fun persistTrackPosition(trackId: String, positionMs: Long)
    fun persistBookProgress(progress: ListenProgress)
    fun markCompleted(trackId: String)
    fun clearCompleted(trackIds: List<String>)
    fun clearLinkCache(keys: List<String>)
    fun trimCacheOnEpisodeCompleted()
    fun logDiagnostics(tag: String, message: String)
    fun globalSkip(): SkipSettings
    fun bookSkip(bookId: String): SkipSettings?
    fun speedFor(bookId: String): Float
    fun cookieFor(source: SourceType?): String
    fun onQuarkCookieUpdated(cookie: String)
}

/** P2/P3 默认落地：ProgressStore / BookSkipStore / BookSpeedStore /
 *  DownloadLinkCache / PlaybackCredentials / QuarkSource / BaiduSource / PlatformBridge */
class SharedPlaybackServices(
    private val progressStore: KeyValueStore = PlatformBridge.keyValueStore(ProgressStore.STORE_NAME),
    private val skipStore: KeyValueStore = PlatformBridge.keyValueStore(BookSkipStore.STORE_NAME),
    private val speedStore: KeyValueStore = PlatformBridge.keyValueStore(BookSpeedStore.STORE_NAME),
    private val linkStore: KeyValueStore = PlatformBridge.keyValueStore(DownloadLinkCache.STORE_NAME),
    private val credentialStore: KeyValueStore = PlatformBridge.keyValueStore(PlaybackCredentials.STORE_NAME)
) : PlaybackServices

// playback/decision/PlaybackCoordinator.kt
class PlaybackCoordinator(
    private val sink: EngineSink,
    private val services: PlaybackServices,
    private val scope: CoroutineScope
) {
    val engine: PlaybackDecisionEngine = PlaybackDecisionEngine()
    val state: PlaybackState get() = engine.state

    /** 宿主在单线程（Android 主线程 / iOS 主线程）泵入引擎回调；异步结果经本方法回灌 */
    fun onEvent(event: PlaybackEvent): List<PlaybackCommand> {
        val commands = synchronized(this) { engine.submit(event) }
        commands.forEach(::execute)
        return commands
    }
    private fun execute(command: PlaybackCommand) { /* 分派 sink / services / 挂起 resolve */ }
}
```

#### 3.6 类关系图

```mermaid
classDiagram
    direction LR
    class PlaybackState {
        +List~Track~ playlist
        +int currentIndex
        +Map~String,Long~ trackPositions
        +Map~String,TrackPlayState~ trackStates
        +long pendingResumeMs
        +bool outroTriggered
        +bool resolvingWindow
        +int? pendingResolveCenter
        +int? pendingJumpIndex
        +bool resumeAfterPlaceholderResolve
        +SleepMode sleepMode
        +int playGeneration
        +int trackGeneration
    }
    class SleepMode {
        <<enum>>
        OFF
        EPISODES
        MINUTES
        CURRENT_EPISODE
    }
    class PlaybackEvent {
        <<sealed interface>>
        +PlayBook
        +PositionTick
        +MediaItemTransition
        +AutoAdvanced
        +EngineCompleted
        +ResolveWindowSucceeded
        +ResolveJumpSucceeded
        +ResolveFinished
    }
    class PlaybackCommand {
        <<sealed interface>>
        +LoadPlaylist
        +SeekTo
        +ReplaceItems
        +Pause
        +PersistTrackPosition
        +MarkCompleted
        +RequestResolveWindow
        +RequestResolveAndJump
    }
    class PlaybackRules {
        <<object>>
        +INVALID_URL_PREFIX
        +WINDOW_BEFORE = 2
        +WINDOW_AFTER = 10
        +effectiveSkip(state) SkipSettings
        +resumeMsFor(trackId, state) Long
        +windowRange(center, last) IntRange
        +clampIntroPosition(...) Long
    }
    class PlaybackDecisionEngine {
        +PlaybackState state
        +submit(event) List~PlaybackCommand~
        +reduce(state, event) Pair
    }
    class PlaybackCoordinator {
        +PlaybackDecisionEngine engine
        +onEvent(event) List~PlaybackCommand~
        -execute(command)
    }
    class EngineSink {
        <<interface>>
        +loadPlaylist(cmd)
        +seekTo(cmd)
        +replaceItems(cmd)
        +pause(reason)
        +play()
        +setSpeed(speed)
        +setAudioFocus(enabled)
    }
    class LinkResolver {
        <<interface>>
        +resolve(paths, source, cookie) Result~ResolveResult~
    }
    class PlaybackServices {
        <<interface>>
        +persistTrackPosition / persistBookProgress
        +markCompleted / clearCompleted
        +clearLinkCache / trimCacheOnEpisodeCompleted
        +globalSkip / bookSkip / speedFor / cookieFor
    }
    class SharedPlaybackServices
    class ResumeRules {
        <<P1>>
        +pickResumeMs(...) Long
    }
    class SkipRules {
        <<P1>>
        +effective / shouldAutoSkipIntro / shouldAutoSkipOutro
    }
    class ProgressStore {
        <<P3>>
        +saveTrack / save / loadCompleted / saveCompleted
    }
    class DownloadLinkCache {
        <<P3>>
        +keyFor / get / getUa / getCookie / putAll / remove
    }
    class QuarkSource {
        <<P2>>
        +downloadUrls(fids) Result~ResolveResult~
    }
    class BaiduSource {
        <<P2>>
        +downloadUrls(fsIds) Result~ResolveResult~
    }
    class VlcOptions {
        <<P1>>
        +mediaOptionsForNetwork(ua, referer, cookie)
    }

    PlaybackDecisionEngine ..> PlaybackState : reduces
    PlaybackDecisionEngine ..> PlaybackEvent : consumes
    PlaybackDecisionEngine ..> PlaybackCommand : emits
    PlaybackDecisionEngine ..> PlaybackRules : uses
    PlaybackRules ..> ResumeRules : pickResumeMs
    PlaybackRules ..> SkipRules : effectiveSkip
    PlaybackCoordinator --> PlaybackDecisionEngine
    PlaybackCoordinator --> EngineSink : executes
    PlaybackCoordinator --> PlaybackServices : executes
    LinkResolver <|-- PlaybackServices
    PlaybackServices <|.. SharedPlaybackServices
    SharedPlaybackServices ..> ProgressStore : persists
    SharedPlaybackServices ..> DownloadLinkCache : caches
    SharedPlaybackServices ..> QuarkSource : resolves
    SharedPlaybackServices ..> BaiduSource : resolves
    SharedPlaybackServices ..> VlcOptions : UA/Cookie snapshot feed
```

---

### 4. 关键状态迁移与时序（现网修复逐条落地）

#### 4.1 状态图

```mermaid
stateDiagram-v2
    [*] --> Idle
    Idle --> WindowResolving: PlayBook(远程网盘)<br/>RequestResolveWindow(center)
    WindowResolving --> Ready: ResolveWindowSucceeded → LoadPlaylist
    WindowResolving --> ErrorPaused: ResolveWindowFailed<br/>当前集仍占位 → Pause + EmitError
    Idle --> Ready: PlayBook(本地/WebDAV) → LoadPlaylist

    Ready --> Resuming: MediaItemTransition(newIndex)<br/>resume=pickResumeMs>0 → pendingResumeMs
    Ready --> Ready: MediaItemTransition(newIndex)<br/>completed=true → resume=0（不写 pending）
    Resuming --> Ready: EngineReady / PositionTick<br/>applyPendingResume（|pos-target|>1500 才 seek）
    Ready --> Ready: PositionTick → autoSkip 片头 SeekTo / 片尾 Next
    Ready --> PlaceholderGuard: 目标集 path 以 https://tingbook.invalid/ 开头<br/>Pause + 记录 resumeAfterPlaceholderResolve
    PlaceholderGuard --> JumpResolving: RequestResolveAndJump(index)
    JumpResolving --> JumpResolving: 忙时登记 pendingJumpIndex / pendingResolveCenter
    JumpResolving --> Ready: ResolveJumpSucceeded → ReplaceItems + SeekTo(index, pickResumeMs)<br/>drain 先清字段再重入
    JumpResolving --> ErrorPaused: ResolveJumpFailed → Pause + EmitError<br/>（不做 onPlayerError 自动重试）
    Ready --> Ready: AutoAdvanced(oldIndex,oldPos) / EngineCompleted<br/>持久旧位置 + MarkCompleted（仅自然推进入口）
    Ready --> Ready: ManualSwitch / Next(outroTriggered=false) / Previous / SeekToIndex<br/>仅持久位置，不标 completed
    Ready --> SleepStopped: consumeSleepStopOnSwitch<br/>（CURRENT_EPISODE / 集数到 0 / 分钟到 0）
    SleepStopped --> Ready: 用户手动播放
    ErrorPaused --> WindowResolving: RetryResolve（当前 index，清窗口缓存）
```

#### 4.2 关键链路一：自动切到已听完集（v5.25 根因修复）

```mermaid
sequenceDiagram
    autonumber
    participant E as 平台引擎(Media3/VLC)
    participant C as PlaybackCoordinator
    participant D as PlaybackDecisionEngine
    participant S as SharedPlaybackServices(P3)

    Note over E,S: 第 N 集播完自然切到第 N+1 集（第 N+1 集 completed=true，trackPositions≈片尾）
    E->>C: AutoAdvanced(oldIndex=N, oldPositionMs=真实位置)
    C->>D: submit(AutoAdvanced)
    D-->>C: [PersistTrackPosition(N), PersistBookProgress, MarkCompleted(N)]
    C->>S: persistTrackPosition / persistBookProgress / markCompleted(N)
    E->>C: MediaItemTransition(newIndex=N+1)  [无 reason]
    C->>D: submit(MediaItemTransition)
    Note over D: trackGeneration++；introSkipped=false；outroTriggered=false<br/>resume = pickResumeMs(N+1, trackPositions, trackStates) = 0（completed 优先）<br/>pendingResumeMs 保持 0（不写恢复目标）
    D-->>C: [RequestResolveWindow(N+1)]
    E->>C: PositionTick(pos=0, dur>0)
    Note over D: pendingResumeMs==0，位置为 0 → 不会 seek 到片尾<br/>autoSkip 片头（若启用则 seek 到 introSeconds*1000）
    D-->>C: [SeekTo(introMs) 或空] + 限频 Persist*
    Note over E,S: 修复前：无条件恢复旧进度→seek 片尾→autoSkip next→连续跳过<br/>修复后：已听完集从头重播，且不依赖 transition reason（两套常量都含 0）
```

#### 4.3 关键链路二：占位守卫 + 待补队列 + 补链失败

```mermaid
sequenceDiagram
    autonumber
    participant E as 平台引擎
    participant C as PlaybackCoordinator
    participant D as PlaybackDecisionEngine
    participant S as SharedPlaybackServices(P2/P3)

    E->>C: MediaItemTransition(newIndex=K)  [Track.path = "https://tingbook.invalid/fidK"]
    C->>D: submit(MediaItemTransition)
    Note over D: 占位守卫（先于进度恢复）：<br/>resumeAfterPlaceholderResolve = wasPlaying && !sleepStopsOnSwitch<br/>pendingResumeMs = 0；consume suppress；currentIndex=K；onTrackChangedForSleep
    D-->>C: [Pause(PLACEHOLDER_GUARD), RequestResolveAndJump(K, gen, tgen)]
    C->>S: resolve(windowRange(K), source, cookieFor(source))
    Note over S: DownloadLinkCache.keyFor(baidu: 前缀) 命中且 ua/cookie 完整 → 复用<br/>夸克缓存凭据不全 → 删缓存重换；pending 走 QuarkSource/BaiduSource.downloadUrls<br/>成功后 DownloadLinkCache.putAll(urls, uaByFid, cookieByFid)
    S-->>C: ResolveResult(gen, tgen)

    alt 正在补链中又有切集
        E->>C: SeekToIndex(K+1) / PositionTick→resolveWindow(center)
        C->>D: submit(...)
        Note over D: resolvingWindow==true → 登记 pendingJumpIndex / pendingResolveCenter（不丢弃）
    end

    C->>D: submit(ResolveJumpSucceeded / ResolveWindowSucceeded)
    C->>D: submit(ResolveFinished(gen, tgen))
    Note over D: 先清 resolvingWindow / pending* 字段再 drain：<br/>pendingJumpIndex 优先于 pendingResolveCenter（防递归、防饿死）
    D-->>C: [ReplaceItems, SeekTo(index, pickResumeMs(target)), Play if resumeAfterPlaceholderResolve]

    alt 补链失败（urls 为空且当前集仍占位）
        S-->>C: ResolveResult(urls={}, limitedFids, reason)
        C->>D: submit(ResolveJumpFailed / ResolveWindowFailed)
        D-->>C: [Pause(RESOLVE_FAILED), EmitError(23018 或通用文案)]
        Note over C,D: 不做 onPlayerError 自动重试；不清理登录缓存（防死循环）<br/>用户点"重试换链" → RetryResolve：按 currentTrack.id 定位当前 index、清窗口缓存、playBook 重来
    end
```

---

### 5. 现网规则逐条落地核对表

| # | 规则 | 落地位置与强制要求 |
|---|---|---|
| 1 | 进度与重播 | 所有入口统一 `PlaybackRules.resumeMsFor` → P1 `pickResumeMs`：`PlayBook(manualPick/startFromProgress)`、`MediaItemTransition`、`SeekToIndex`、`ResolveJumpSucceeded`；`completed` 恒返回 0 且不写 `pendingResumeMs`；`manualPick` 仅手动点选入口为 true |
| 2 | 切集跳过根因（v5.25） | `MediaItemTransition(newIndex)` **无 reason**，不用 Media3/VLC 两套常量（都含 0）；自然推进以 `AutoAdvanced` 表达；`pendingResumeMs>0` 期间禁止写进度且 `applyPendingResume` 仅 `abs(pos-target)>1500` 才 seek |
| 3 | 占位守卫与补链队列 | `INVALID_URL_PREFIX`/`WINDOW_BEFORE=2`/`WINDOW_AFTER=10`；占位集先 `Pause` + `resumeAfterPlaceholderResolve`，`pendingResumeMs=0`；忙时 `pendingResolveCenter`/`pendingJumpIndex`；`ResolveFinished` 先清字段再 drain（跳转优先）；补链失败 `Pause`+`EmitError`；**不做 `onPlayerError` 自动重试、不清理登录缓存**；`RetryResolve` 用当前 index |
| 4 | 片头片尾自动跳过 | `PositionTick` 接入 `SkipRules.shouldAutoSkipIntro`/`shouldAutoSkipOutro`（经 `PlaybackRules.effectiveSkip`）；片头命中后 return 不重复判片尾；睡眠守卫拦截时 **`outroTriggered=false`**，避免「播完本集停止」后手动切集误标完成 |
| 5 | 「已听完」四入口 | `AutoAdvanced`（AUTO_TRANSITION）、`Next` 且 `outroTriggered=true`、`EngineCompleted`（末集 STATE_ENDED / VLC EndReached）、`RestartBook` 清标记；手动 `Next`/`Previous`/`SeekToIndex`/`ManualSwitch` **只记位置不标完成** |
| 6 | 队列与配置 | `PlayBook`/`Next`/`Previous`/`ReplayCurrent`/`RestartBook`/`SeekToIndex`/`SetSpeed`/`SetAudioFocus`/`UpdateGlobalSkip`/`UpdateBookSkipOverride` 纯状态迁移；`AppState.effectiveSkip()` → `PlaybackRules.effectiveSkip(state)`；进度/跳过/倍速经 P3 `ProgressStore`/`BookSkipStore`/`BookSpeedStore`；凭据经 P2 `RemoteProfile` + P3 `PlaybackCredentials`；sleep timer 纳入 `SleepMode` |
| 7 | 进度限频与钳制 | `PERSIST_THROTTLE_MS=3000`、按集变化 `>=2000` 或 force 或 `==0`、书级槽位变化 `>=2000` 或 force；片头钳制必须尊重 `introEnabled` 且 `duration>0`（`min(introMs,duration)`）；`pendingResumeMs>0` 一律不落盘 |
| 8 | 代次守卫 | `playGeneration`/`trackGeneration` 在 `PlayBook`、`MediaItemTransition`、`SeekToIndex` 自增；Coordinator 异步结果带代次与列表快照，`generationValid` 不通过一律丢弃；切书清 `pendingResolveCenter`/`pendingJumpIndex`/`resumeAfterPlaceholderResolve`/`resolvingWindow` |

---

## Part B：任务分解

### 6. 与 P2/P3 桥接及引擎对接契约

1. **不另起桥接**：P4 不改 `PlatformBridge`、`AndroidBridge.bindHost`、`AndroidStorage`。`SharedPlaybackServices` 通过 `PlatformBridge.keyValueStore(name)` 取得 P3 的 4 个 namespace，通过 `PlatformBridge.credentialsProvider().current()` 与 P3 `PlaybackCredentials.load()` 取凭据（Cookie 优先同步镜像，空则回退 Provider，与 Android 原 `cookieFor` 一致），通过 `PlatformBridge.logPlaybackDiagnostics` 写诊断。
2. **`SharedPlaybackServices.resolve` 流程**（平移 `PlayerController.resolvePaths:1198-1264`）：空 paths 或空 cookie → `Result.failure("登录状态为空")`；逐条查 `DownloadLinkCache.get/getUa/getCookie(keyFor(source,path))`，夸克缓存命中但 `ua`/`cookie` 任一为空判 `unreliable` → 删除缓存并进 pending；百度按原逻辑仅空 url 进 pending；`pending` 非空时调 `QuarkSource(cookie, onCookieUpdated).downloadUrls(pending)` 或 `BaiduSource(cookie).downloadUrls(pending)`，成功后 `DownloadLinkCache.putAll` 以 `keyFor` 映射写入，并归一化为 P2 `ResolveResult`。夸克 `onCookieUpdated` → `PlaybackCredentials.updateQuarkCookie(store, it)`（镜像 commit + P2 Provider 动态读，无递归）。
3. **Android 薄适配契约（未来 P5/P6，P4 不写代码）**：实现 `EngineSink`，把 `LoadPlaylist`/`SeekTo`/`ReplaceItems`/`Pause`/`Play`/`SetSpeed`/`SetAudioFocus` 映射到 Media3 `MediaController` 或 `VLCAudioPlayer`（格式分流：APE→VLC、WMA/ASF→ExoPlayer+FFmpeg 并注入 `WmaHeader.Info`、其余→ExoPlayer）；把 `MediaItemTransition`/`STATE_READY`/`STATE_ENDED`/`onPositionDiscontinuity`(仅 `AUTO_TRANSITION`→`AutoAdvanced`，SEEK→`ManualSwitch`)/`onIsPlayingChanged`/400ms `PositionTick` 回灌 `PlaybackCoordinator.onEvent`。`onPlayerError` 只映射为 `EngineError` 与 P2 `RemoteLinkProbe` 文案，**不自动重试、不清登录缓存**。
4. **iOS 全量 MobileVLCKit 契约（P5）**：单一 VLCKit 引擎实现 `EngineSink`（无 AVPlayer）；`LoadPlaylist` 时用 `RemoteProfile.headers` + `ResolveResult.uaByFid/cookieByFid` 快照调用 **`VlcOptions.mediaOptionsForNetwork(ua, referer, cookie)`**（唯一媒体选项来源，不得 iosMain 另起工厂）；`EndReached`→`EngineCompleted`、`PositionChanged`→`PositionTick`、`StateChanged`→`EnginePlayingChanged`。iOS 14 部署目标、NSUserDefaults/沙盒走 P3 `KeyValueStore`/`FileGateway` actual。
5. **宿主接线（P4 不写）**：未来宿主在启动时构造 `SharedPlaybackServices()` 与 `PlaybackCoordinator(engineSink, services, scope)`；P2 `AndroidBridge.bindHost` 仍负责凭据/诊断/存储注册，二者通过 `PlatformBridge` 共享同一事实来源。

### 7. 有序任务列表 T01–T05

#### T01 · 状态机契约与纯归约核心（P0）
- **Dependencies**: 无 · **Priority**: P0
- **Source Files**（6）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackState.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackEvent.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackCommand.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackRules.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackDecisionEngine.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4DecisionEngineTest.kt`
- **实现要点**: 按 §3.1–§3.4 精确签名；`PlaybackDecisionEngine.reduce` 为纯函数（无 I/O、无协程、无平台类型）；所有续播位置统一经 `PlaybackRules.resumeMsFor`→P1 `pickResumeMs`；`MediaItemTransition` 不含 reason；`PlaybackRules.effectiveSkip` 对接 `SkipRules.effective`；`windowRange` 用 `WINDOW_BEFORE=2`/`WINDOW_AFTER=10`。
- **Android 回归验证点**: `reduce(state, event)` 对 `PlayBook`/`MediaItemTransition`/`PositionTick`/`Next`/`Previous`/`SeekToIndex`/`AutoAdvanced`/`RestartBook` 的事件→命令序列逐项对照 Android `PlayerController`；`completed=true` 时 `resumeMsFor==0` 且不产生 `SeekTo(pending)`；不引用任何 `androidx.media3`/`org.videolan` 类型。

#### T02 · 引擎适配接口与跨平台协调器（P0）
- **Dependencies**: T01 · **Priority**: P0
- **Source Files**（5）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/EngineSink.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackServices.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/SharedPlaybackServices.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/decision/PlaybackCoordinator.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4CoordinatorTest.kt`
- **实现要点**: `EngineSink` 无平台类型；`SharedPlaybackServices` 按 §6.2 落地缓存+换链+持久化+诊断；`PlaybackCoordinator.onEvent` 单线程泵入并 `synchronized` 保护，按 `PlaybackCommand` 分派 sink/services，异步换链携带 `playGeneration`/`trackGeneration` 与列表快照，代次不符丢弃；`ResolveFinished` 先清字段再 `drainPendingResolve`。
- **Android 回归验证点**: `resolvePaths` 缓存命中与夸克 `unreliable` 删缓存重换、百度 `baidu:` 前缀、`QuarkSource` 回调经 `PlaybackCredentials.updateQuarkCookie` 无递归；`cookieFor` 镜像优先、空则回退 `PlatformBridge.credentialsProvider()`；切书后旧代次异步结果不写列表/进度/错误。

#### T03 · 关键链路回归（自动切已听完集 + 占位守卫补链）（P0）
- **Dependencies**: T01, T02 · **Priority**: P0
- **Source Files**（3）:
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4RegressionFixtures.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4AutoAdvanceAndResumeTest.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4PlaceholderAndResolveTest.kt`
- **实现要点**: 夹具构造带 `completed`/`trackPositions`/占位 path 的章节列表；覆盖 §4.2 与 §4.3 两条时序、§5 规则 1–8；断言 `outroTriggered=false` 睡眠拦截、四入口完成与手动切集不标完成、`pendingResumeMs>0` 禁写进度、`drainPendingResolve` 不递归、补链失败不自动重试/不清登录缓存、`RetryResolve` 当前 index。
- **Android 回归验证点**: 与 Android 原 `PlayerController` 修复记录（v5.23/v5.25/v5.26/v5.27/v5.49/v5.50）逐条对照，特别验证「自动切到已听完集从头播、不连跳」与「连点下一集切到占位集最终恢复出声」。

#### T04 · 引擎适配契约、片头片尾与定时关闭（P1）
- **Dependencies**: T02 · **Priority**: P1（可与 T03 并行）
- **Source Files**（3）:
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4EngineSinkContractTest.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4SleepAndSkipTest.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4IosVlcKitContractTest.kt`
- **实现要点**: Fake `EngineSink` 验证命令序列与播放状态保持 `keepPlayState`；睡眠三模式（EPISODES 1..10、MINUTES 5..180、`CURRENT_EPISODE` 与 `consumeSleepStopOnSwitch`/`onTrackChangedForSleep`/`tickSleep`）；`SkipRules` 片头钳制（`introEnabled=false` 不钳制、`duration<=0` 不钳制）；iOS 全量 VLCKit 契约测试验证 `VlcOptions.mediaOptionsForNetwork` 与 `ResolveResult` UA/Cookie 快照串联、命令集无平台类型。
- **Android 回归验证点**: 「播完本集停止」在自然切集/手动 next/previous/选集/片尾跳过全部只停一次且 `outroTriggered` 复位；`cancelSleep` 作废 `resumeAfterPlaceholderResolve`；倍速 `sanitize` 与 `BookSpeedStore.effective` 对齐。

#### T05 · 端到端集成与全量验收（P1）
- **Dependencies**: T03, T04 · **Priority**: P1
- **Source Files**（3）:
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4IntegrationTest.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P4QaBoundaryTest.kt`
  - `shared/src/jvmTest/kotlin/com/tingbook/shared/P4JvmStateMachineTest.kt`
- **实现要点**: `P4IntegrationTest` 用 P3 内存 `KeyValueStore` + FakeLinkResolver 串联 `ProgressStore`/`BookSkipStore`/`BookSpeedStore`/`DownloadLinkCache` 与 `PlaybackCoordinator`；`P4QaBoundaryTest` 覆盖空列表、越界 index、重复 `PlayBook`、`ResolveFinished` 乱序代次、损坏缓存 JSON；`P4JvmStateMachineTest` 覆盖长序列随机事件不崩与状态不变量（`pendingResumeMs>0` 无 Persist、`currentIndex` 恒在界内）。
- **Android 回归验证点**: `F:/gradle/gradle-8.11.1/bin/gradle.bat :shared:jvmTest :shared:compileDebugKotlinAndroid :androidApp:compileDebugKotlin` BUILD SUCCESSFUL；P1+P2+P3+P4 全部测试全绿；`F:/tingbook-android` 工作区零改动；§5 红线 1–8 逐项通过。

### 8. Task Dependency Graph

```mermaid
graph LR
  T01["T01 状态机契约与纯归约核心<br/>State/Event/Command/Rules/Engine"] --> T02["T02 EngineSink / PlaybackServices<br/>SharedPlaybackServices / Coordinator"]
  T01 --> T03["T03 自动切已听完集 + 占位守卫补链回归"]
  T02 --> T03
  T02 --> T04["T04 引擎适配契约 / Sleep / Skip / iOS VLCKit 契约"]
  T03 --> T05["T05 端到端集成 + QA 边界 + 全量验收"]
  T04 --> T05
```
> T03 与 T04 在 T02 完成后可并行。

---

### 9. Shared Knowledge（跨任务统一约定）

1. **纯核心零依赖**：`PlaybackDecisionEngine.reduce` 不读时钟、不写存储、不发网络、不引用平台类型；时间由事件参数 `nowMs` 传入，非确定性全部留在 `PlaybackCoordinator`/`SharedPlaybackServices`。
2. **事件不含 Media3 reason**：`MediaItemTransition(newIndex)` 不携带 transition reason；自然切集由 `AutoAdvanced` 单独表达，手动切集由 `ManualSwitch` 表达（仅存位置）。
3. **续播唯一入口**：所有「该从哪一毫秒开始」一律 `PlaybackRules.resumeMsFor` → P1 `pickResumeMs`；`completed=true` 恒 0，`pendingResumeMs` 不写正数。
4. **占位 URL 约束**：`https://tingbook.invalid/{原始path}` 仅存在于 `PlaybackState.playlist`，**绝不提交给 `EngineSink`**；`lastQuarkTracks` 始终保存原始 path 供 `RetryResolve`。
5. **补链串行化**：`resolvingWindow` 为真时只登记 `pendingResolveCenter`/`pendingJumpIndex`；`drainPendingResolve` 先清字段再重入，跳转优先；补链失败只 `Pause`+`EmitError`，无自动重试、无登录缓存清理。
6. **进度写入纪律**：`pendingResumeMs>0` 不写；片头钳制尊重 `introEnabled` 与 `duration>0`；3s 限频；按集 `>=2000` 或 `==0` 或 force 落盘；书级槽位仅表达最近集。
7. **睡眠守卫**：所有「离开当前集」路径先走 `consumeSleepStopOnSwitch`；片尾拦截必须复位 `outroTriggered=false`；`cancelSleep` 作废 `resumeAfterPlaceholderResolve`。
8. **代次守卫**：异步结果必须携带 `playGeneration`/`trackGeneration` 与列表快照；切书与 `SeekToIndex` 自增代次并清空补链队列。
9. **桥接唯一性**：复用 P2 `PlatformBridge` 与 P3 `KeyValueStore`/`ProgressStore`/`BookSkipStore`/`BookSpeedStore`/`DownloadLinkCache`/`PlaybackCredentials`；P4 不修改 `PlatformBridge`/`AndroidBridge`/`shared/build.gradle.kts`，不写宿主代码，不改 `F:/tingbook-android`。
10. **iOS 唯一选项来源**：全量 MobileVLCKit 下 `VlcOptions` 是唯一媒体选项工厂，与 `RemoteProfile.headers` + `ResolveResult` 快照配合；`EngineSink` 不暴露 Media3/VLCKit 类型。

### 10. Anything UNCLEAR（需主理人/老大裁决）

| # | 待明确事项 | 本设计默认假设 |
|---|---|---|
| Q1(P4) | P4 状态机是否要覆盖 Android 的 **WMA/APE 双引擎格式分流**与 `VlcFallback` 下载落盘？ | **不纳入 commonMain**：格式分流与降级属引擎适配（`EngineSink` 实现），commonMain 只提供统一的 `Track`/`ResolveResult` 与 `WmaHeader` 纯解析；iOS 全量 MobileVLCKit 无双引擎需求 |
| Q2(P4) | Android 原 `onPlayerError` 中的 `RemoteLinkProbe` 内容嗅探与详细错误文案是否下沉？ | **仅下沉错误分类入口 `EngineError(message, isPlaceholderNetworkFailure)`**；嗅探由平台层调用 P2 `RemoteLinkProbe` 后把文案回灌，避免状态机耦合网络探测 |
| Q3(P4) | `PlaybackCoordinator` 的事件泵是否强制单线程？ | **约定宿主在主线程泵入**，Coordinator 内部 `synchronized` 保护状态；异步换链在 `scope` 中挂起，回灌事件仍切回主线程（由宿主 `EngineSink` 或 Coordinator 持有的 main dispatcher 保证） |
| Q4(P4) | 是否需要把 `AudioCacheCleaner.trimIfOverLimit`（300MB 缓存止损）做成 commonMain 钩子？ | **以 `TrimCacheOnEpisodeCompleted` 命令 + `PlaybackServices.trimCacheOnEpisodeCompleted()` 钩子表达**；Android 由宿主实现，iOS/P5 可给 no-op 或按沙盒策略实现 |
| Q5(P4) | `playGeneration`/`trackGeneration` 是否需持久化？ | **不持久化**：仅进程内防旧异步任务，冷启动重建自然归零 |
| Q6(P4) | P4 是否同步提供 `AndroidPlaybackBridge`（函数式钩子）以便 P5 接线？ | **本阶段不提供**：P4 只交付 `EngineSink`/`PlaybackCoordinator` 契约与纯实现；宿主接线在 P5/P6 统一完成，继续保证 `F:/tingbook-android` 零改动 |
