# 听书 App KMP 重构 · P3 增量架构设计与有序任务分解

> 作者：高见远（架构师） · 工程：`F:/tingbook-kmp` · 阶段：P3（存储与平台抽象）
> 硬约束：**只写本设计文档，不改任何业务代码，严禁触碰 `F:/tingbook-android`**；P3 **不启用 iOS target**。
> 契约基线：`docs/p2-architecture.md` §3/§5/§10（Ktor 3.2.3、JsonOpt、PlatformBridge、RemoteCredentialsProvider、AndroidBridge.bindHost、UrlCodec 按 Java `URLEncoder` 实际行为的主理人 Q1 裁决）。

---

## 0. 范围与基线

### 0.1 P0–P2 已验证基线（不得破坏）

- P0/P1：Kotlin `2.2.10` / AGP `8.7.3` / Gradle `8.11.1`；`shared` 仅 `androidTarget` + `jvm`；`model/Models.kt`（`Book`/`Track`/`SourceType`/`WebDavConfig`/`SkipSettings`/`ListenProgress`，`Book.addedAt = currentTimeMillis()`）、`domain/*`、`playback/VlcOptions.kt`、`platform/{PlatformClock,PlatformBridge,PlatformFiles}` expect/actual。
- P2：Ktor `3.2.3`、`kotlinx-serialization-json:1.8.1`、`xmlutil:0.90.3`；`codec/JsonOpt.kt` 等原语；`remote/*`、`playback/RemoteProfile.kt`、`playback/WmaHeader.kt`；`androidMain/android/AndroidBridge.kt`；**62/62 测试全绿，红线 1–11 通过**。
- 老大决策延续：iOS 14–16、iOS 全量 MobileVLCKit、CI pin `macos-15` + Xcode 16.4 + Kotlin 2.2.10 不动；`F:/tingbook-android` 保持零改动。

### 0.2 P3 迁移范围（Android 原文件只读参考，路径前缀 `F:/tingbook-android/app/src/main/java/com/tingbook/app/`）

| 原文件 | 下沉到 `commonMain` | 平台机制 |
|---|---|---|
| `data/SettingsStore.kt` | `storage/SettingsKeys.kt` + `storage/SettingsStore.kt` | `KeyValueStore("tingbook_settings")` + `observe()` |
| `data/BookCache.kt` | `storage/BookCache.kt` | `FileGateway("book_snapshot.json")` |
| `data/ListeningProgress.kt` | `storage/ProgressStore.kt`（`ListenProgress` 已在 `model/Models.kt`） | `KeyValueStore("tingbook_progress")` |
| `data/BookSkipStore.kt` | `storage/BookSkipStore.kt` | `KeyValueStore("tingbook_book_skip")` |
| `data/BookSpeedStore.kt` | `storage/BookSpeedStore.kt` | `KeyValueStore("tingbook_book_speed")` |
| `data/DownloadLinkCache.kt` | `storage/DownloadLinkCache.kt` | `KeyValueStore("quark_download_links")` |
| `player/PlaybackCredentials.kt` | `storage/PlaybackCredentials.kt` | `KeyValueStore("tingbook_playback_credentials")` + 钩子 |

---

## Part A：增量架构

### 1. Implementation Approach（难点与选型）

#### 1.1 核心难点

1. **三种平台存储语义统一而 key/JSON 零变化**：Android 侧 `SettingsStore` 用 DataStore Preferences（`tingbook_settings.preferences_pb`），其余 5 个 Store 用 SharedPreferences（其中 `BookSkipStore`/`BookSpeedStore`/`PlaybackCredentials` 用 `commit()` 同步双写，`ProgressStore`/`DownloadLinkCache` 用 `apply()`），`BookCache` 用 `Context.filesDir/book_snapshot.json`。设计单一 `KeyValueStore` + `FileGateway` 抽象，用 `commit: Boolean` 区分 `commit()`/`apply()`，用 `observe(): Flow<Unit>` 保留 DataStore 的响应式语义，不引入任何新依赖。
2. **旧 DataStore 数据可见性（最容易踩的坑）**：若宿主把 `"tingbook_settings"` 接到同名的 SharedPreferences，将读不到旧版 `tingbook_settings.preferences_pb` 中的 19 个设置，造成冷启动设置丢失。因此本设计规定：宿主必须为 `"tingbook_settings"` 注册 **DataStore-backed `KeyValueStore`**（读取 `dataStore.data.first()` / 写入 `dataStore.edit` / `observe()` 返回 `dataStore.data.map { Unit }`），其余 namespace 接 SharedPreferences-backed 实际实现。
3. **与 P2 桥接一致、不另起一套**：扩展 P2 已有的 `expect object PlatformBridge`（+4 个存储成员）与 `AndroidBridge.bindHost`（+2 个可选函数式参数），沿用 P2「不 import `com.tingbook.app.*`」纪律；`AndroidStorage.kt` 仅依赖 Android SDK `Context`/`SharedPreferences`，由宿主注入。
4. **org.json opt* 容错等价**：复用 P2 `JsonOpt`（`isLenient=true`、`ignoreUnknownKeys=true`、`optString` 取 `JsonPrimitive.content`、`has(key)` 按 key 存在判定），保证老缓存缺 `group`/`shortTitle`/`durationMs`/`ext` 时逐字段回退默认，损坏文件整体返回空快照而非崩溃。
5. **时间来源统一**：`ProgressStore.save` 的 `updatedAt`、`DownloadLinkCache` 的 `expire` 一律用 P1 `com.tingbook.shared.platform.currentTimeMillis()`，禁止 `System.currentTimeMillis()`（commonMain 零 `java.*`）。

#### 1.2 依赖选型结论

**新增第三方依赖：无。** 完全复用 P2 已锁定依赖：

| 依赖 | 版本 | 用途 |
|---|---|---|
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | `1.9.0` | `KeyValueStore.observe(): Flow<Unit>`、`SettingsStore` 各 `Flow` 属性、`suspend fun save*` |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | `1.8.1` | 经 `JsonOpt` + `buildJsonObject`/`buildJsonArray` 读写 7 份 JSON 契约 |
| `kotlin("test")` / `kotlinx-coroutines-test` | `1.9.0`（test） | 既有 `commonTest` 依赖，无需新增 |

> 不引入 `androidx.datastore`、`com.squareup.okhttp3`、`org.json` 或任何 KMP 存储库（如 Multiplatform Settings）：保留 Android 宿主原有磁盘格式与 key，同时让 JVM/iosMain 用最小自有实现落地。

#### 1.3 模块与包结构图

```mermaid
graph TB
  subgraph KMP["F:/tingbook-kmp · :shared"]
    subgraph CM["commonMain · com.tingbook.shared.*"]
      PLAT_C["platform/<br/>PlatformClock (P1)<br/>PlatformBridge (P2, P3 扩展 +4)<br/>PlatformFiles (P2)<br/>KeyValueStore (P3 新)<br/>FileGateway (P3 新)<br/>InMemoryStorage (P3 新)"]
      STOR["storage/<br/>SettingsKeys · SettingsStore<br/>BookCache · ProgressStore<br/>BookSkipStore · BookSpeedStore<br/>DownloadLinkCache · PlaybackCredentials"]
      CODEC["codec/JsonOpt (P2 复用)"]
      MODEL["model/{Models,RemoteModels} (P1/P2 复用)"]
      REMOTE["remote/{RemoteCredentialsProvider,...} (P2 复用)"]
    end
    subgraph AM["androidMain"]
      AM1["platform/PlatformBridge.kt (P3 扩展 actual)<br/>android/AndroidBridge.kt (P3 扩展可选参数)<br/>android/AndroidStorage.kt (P3 新)<br/>  SharedPreferencesKeyValueStore<br/>  FilesDirFileGateway"]
    end
    subgraph JM["jvmMain"]
      JM1["platform/PlatformBridge.kt (P3 扩展 actual)<br/>默认 InMemoryKeyValueStore / InMemoryFileGateway"]
    end
    subgraph IM["iosMain (P5 启用，仅约束)"]
      IM1["DarwinKeyValueStore (NSUserDefaults + 命名空间前缀)<br/>SandboxFileGateway (Application Support)<br/>PlatformBridge actual"]
    end
    subgraph CT["commonTest"]
      CT1["P1RulesTest / P2* (62 项保留)<br/>P3SettingsAndBookCacheTest<br/>P3ProgressAndOverridesTest<br/>P3LinkCacheAndCredentialsTest<br/>P3RegressionFixtures / P3IntegrationTest"]
    end
    subgraph JT["jvmTest"]
      JT1["P3JvmFileGatewayTest"]
    end
  end
  HOST["未来宿主 App (P4 接入，P3 零改动)<br/>注册 SharedPreferences / DataStore-backed KeyValueStore<br/>与 Context.filesDir FileGateway"]

  STOR --> PLAT_C
  STOR --> CODEC
  STOR --> MODEL
  PLAT_C --> REMOTE
  CM --> AM
  CM --> JM
  CM -.P5.-> IM
  CM --> CT
  JM --> JT
  HOST -.函数式钩子注入，不 import com.tingbook.app.*.-> AM1
  LEGACY["F:/tingbook-android (只读参考，P3 零改动)"] -.仅语义对照，无编译依赖.-> STOR
```

### 2. File List（相对 `F:/tingbook-kmp`）

**修改（4）**
- `shared/src/commonMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
- `shared/src/androidMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
- `shared/src/jvmMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
- `shared/src/androidMain/kotlin/com/tingbook/shared/android/AndroidBridge.kt`

**新增 · commonMain（11）**
- `shared/src/commonMain/kotlin/com/tingbook/shared/platform/KeyValueStore.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/platform/FileGateway.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/platform/InMemoryStorage.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/storage/SettingsKeys.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/storage/SettingsStore.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/storage/BookCache.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/storage/ProgressStore.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/storage/BookSkipStore.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/storage/BookSpeedStore.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/storage/DownloadLinkCache.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/storage/PlaybackCredentials.kt`

**新增 · androidMain（1）**
- `shared/src/androidMain/kotlin/com/tingbook/shared/android/AndroidStorage.kt`

**新增 · commonTest / jvmTest（6）**
- `shared/src/commonTest/kotlin/com/tingbook/shared/P3RegressionFixtures.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P3SettingsAndBookCacheTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P3ProgressAndOverridesTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P3LinkCacheAndCredentialsTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P3IntegrationTest.kt`
- `shared/src/jvmTest/kotlin/com/tingbook/shared/P3JvmFileGatewayTest.kt`

**P5 预留（本阶段不创建）**
- `shared/src/iosMain/kotlin/com/tingbook/shared/platform/{PlatformBridge,PlatformFiles,DarwinKeyValueStore,SandboxFileGateway}.kt`

---

### 3. Data Structures and Interfaces（精确签名）

#### 3.1 平台存储抽象

```kotlin
// platform/KeyValueStore.kt
package com.tingbook.shared.platform
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

/** 一个具名命名空间（对应 Android SharedPreferences 文件名 / DataStore 名 / iOS NSUserDefaults 前缀） */
interface KeyValueStore {
    val name: String

    fun getString(key: String, default: String = ""): String
    fun putString(key: String, value: String, commit: Boolean = false)

    fun getBoolean(key: String, default: Boolean = false): Boolean
    fun putBoolean(key: String, value: Boolean, commit: Boolean = false)

    fun getInt(key: String, default: Int = 0): Int
    fun putInt(key: String, value: Int, commit: Boolean = false)

    fun getLong(key: String, default: Long = 0L): Long
    fun putLong(key: String, value: Long, commit: Boolean = false)

    fun remove(key: String, commit: Boolean = false)
    fun contains(key: String): Boolean
    fun allKeys(): Set<String>

    /**
     * 变更信号流，供 SettingsStore 保持与 Android DataStore 一致的响应式语义。
     * 默认仅发一次初始信号（内存/JVM/NSUserDefaults 默认实现）；
     * DataStore-backed 实际实现必须覆盖为 context.dataStore.data.map { Unit }。
     */
    fun observe(): Flow<Unit> = flowOf(Unit)
}
```

```kotlin
// platform/FileGateway.kt
package com.tingbook.shared.platform

/** 沙盒相对文件名访问（仅 book_snapshot.json）；不暴露绝对路径，便于 P5 iOS 沙盒落地 */
interface FileGateway {
    fun exists(fileName: String): Boolean
    /** 文件不存在或读取/解析失败返回 null */
    fun readText(fileName: String): String?
    /** 写入成功返回 true；失败返回 false，绝不抛异常打断主流程 */
    fun writeText(fileName: String, text: String): Boolean
    fun delete(fileName: String): Boolean
}
```

```kotlin
// platform/InMemoryStorage.kt —— commonMain 默认实现，供 jvmMain 与 commonTest 使用
class InMemoryKeyValueStore(override val name: String) : KeyValueStore { /* LinkedHashMap + synchronized */ }
class InMemoryFileGateway : FileGateway { /* MutableMap<String, String> + synchronized */ }
```

```kotlin
// platform/PlatformBridge.kt —— P3 扩展（保持 P2 全部既有成员签名不变）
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
```

```kotlin
// androidMain/android/AndroidStorage.kt —— 仅依赖 android.content.Context，禁止 import com.tingbook.app.*
object AndroidStorage {
    /** commit=true → SharedPreferences.edit().commit()；commit=false → apply() */
    fun sharedPreferencesKeyValueStore(context: Context, name: String): KeyValueStore
    /** 根目录 = context.applicationContext.filesDir */
    fun filesDirFileGateway(context: Context): FileGateway
}

// androidMain/android/AndroidBridge.kt —— P2 签名兼容扩展（新增可选参数置末）
object AndroidBridge {
    fun bindHost(
        credentials: () -> RemoteCredentials,
        onQuarkCookieUpdated: (String) -> Unit = {},
        diagnostics: (String, String) -> Unit = { _, _ -> },
        keyValueStoreFactory: ((String) -> KeyValueStore?)? = null,
        fileGateway: FileGateway? = null
    ) { /* 前两项注册到 P2 既有钩子；后两项逐 namespace 注册或回退内存实现 */ }
}
```

#### 3.2 SettingsKeys 与 SettingsStore

```kotlin
// storage/SettingsKeys.kt
object SettingsKeys {
    const val STORE_NAME = "tingbook_settings"
    const val SERVER_URL = "server_url"
    const val USERNAME = "username"
    const val PASSWORD = "password"
    const val ROOT_PATH = "root_path"
    const val LOCAL_ROOT = "local_root"
    const val INTRO_ENABLED = "intro_enabled"
    const val INTRO_SECONDS = "intro_seconds"
    const val OUTRO_ENABLED = "outro_enabled"
    const val OUTRO_SECONDS = "outro_seconds"
    const val QUARK_COOKIE = "quark_cookie"
    const val QUARK_FID = "quark_fid"
    const val QUARK_FID_NAME = "quark_fid_name"
    const val BAIDU_COOKIE = "baidu_cookie"
    const val BAIDU_PATH = "baidu_path"
    const val BAIDU_PATH_NAME = "baidu_path_name"
    const val THEME_MODE = "theme_mode"
    const val COLOR_PALETTE = "color_palette"
    const val AUDIO_FOCUS = "audio_focus"
    const val DURATION_PREFETCH_ON_WIFI = "duration_prefetch_on_wifi"

    const val DEFAULT_THEME_MODE = "system"
    const val DEFAULT_COLOR_PALETTE = "classic"
    const val DEFAULT_INTRO_ENABLED = true
    const val DEFAULT_INTRO_SECONDS = 45
    const val DEFAULT_OUTRO_ENABLED = true
    const val DEFAULT_OUTRO_SECONDS = 30
    const val DEFAULT_AUDIO_FOCUS = true
    const val DEFAULT_DURATION_PREFETCH_ON_WIFI = true
}

// storage/SettingsStore.kt
class SettingsStore(
    private val store: KeyValueStore = PlatformBridge.keyValueStore(SettingsKeys.STORE_NAME)
) {
    val webDavConfig: Flow<WebDavConfig>
    val localRoot: Flow<String>
    val skipSettings: Flow<SkipSettings>
    val themeMode: Flow<String>
    val colorPalette: Flow<String>
    val audioFocus: Flow<Boolean>
    val durationPrefetchOnWifi: Flow<Boolean>
    val quarkCookie: Flow<String>
    val quarkFid: Flow<String>
    val quarkFidName: Flow<String>
    val baiduCookie: Flow<String>
    val baiduPath: Flow<String>
    val baiduPathName: Flow<String>

    suspend fun saveWebDav(config: WebDavConfig)
    suspend fun saveLocalRoot(path: String)
    suspend fun saveSkip(s: SkipSettings)
    suspend fun saveThemeMode(mode: String)
    suspend fun saveColorPalette(id: String)
    suspend fun saveAudioFocus(enabled: Boolean)
    suspend fun saveDurationPrefetchOnWifi(enabled: Boolean)
    suspend fun saveQuark(cookie: String)
    suspend fun saveQuarkDir(fid: String, name: String)
    suspend fun clearQuark()      // remove QUARK_COOKIE / QUARK_FID / QUARK_FID_NAME
    suspend fun saveBaidu(cookie: String)
    suspend fun saveBaiduDir(path: String, name: String)
    suspend fun clearBaidu()      // remove BAIDU_COOKIE / BAIDU_PATH / BAIDU_PATH_NAME
}
```
> 所有 `Flow` 由 `store.observe().map { ... }` 构造；`store.observe()` 默认 `flowOf(Unit)`，DataStore-backed 实际覆盖为真实变更流；`clearQuark()`/`clearBaidu()` 使用 `store.remove(key)` 而非写空串（与 DataStore `p.remove(...)` 等价，读回默认值 `""`）。

#### 3.3 BookCache（SCHEMA_VERSION = 5）

```kotlin
// storage/BookCache.kt
object BookCache {
    const val SCHEMA_VERSION = 5
    const val FILE_NAME = "book_snapshot.json"

    data class Snapshot(
        val books: List<Book> = emptyList(),
        val tracksMap: Map<String, List<Track>> = emptyMap()
    )

    fun load(gateway: FileGateway = PlatformBridge.fileGateway()): Snapshot
    /** 文件缺失 / 损坏 / schema < 5 → true；仅触发重扫，不删旧缓存 */
    fun isStale(gateway: FileGateway = PlatformBridge.fileGateway()): Boolean
    /** 缓存写入失败吞异常，不影响主流程；字段顺序与原 JSONObject 写入一致 */
    fun save(gateway: FileGateway, books: List<Book>, tracksMap: Map<String, List<Track>>)
}
```

#### 3.4 ProgressStore（三 key）

```kotlin
// storage/ProgressStore.kt
object ProgressStore {
    const val STORE_NAME = "tingbook_progress"
    const val KEY = "progress_json"
    const val TRACK_KEY = "track_positions_json"
    const val COMPLETED_KEY = "completed_tracks_json"

    fun loadCompleted(store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME)): Set<String>
    fun saveCompleted(store: KeyValueStore, trackId: String)
    fun clearCompleted(store: KeyValueStore, trackIds: List<String>)
    fun loadTracks(store: KeyValueStore): Map<String, Long>
    /** positionMs == 0 → remove(trackId)；< 0 或空 trackId 直接返回 */
    fun saveTrack(store: KeyValueStore, trackId: String, positionMs: Long)
    fun clearTracks(store: KeyValueStore, trackIds: List<String>)
    fun loadAll(store: KeyValueStore): Map<String, ListenProgress>
    /** 覆盖 updatedAt = currentTimeMillis()；所有写入 commit=false（apply） */
    fun save(store: KeyValueStore, progress: ListenProgress)
    fun clear(store: KeyValueStore, bookId: String)
}
```
> 为便于宿主/测试调用，每个函数也可提供 `store: KeyValueStore = PlatformBridge.keyValueStore(STORE_NAME)` 默认参数（下文同）。

#### 3.5 BookSkipStore / BookSpeedStore

```kotlin
// storage/BookSkipStore.kt
object BookSkipStore {
    const val STORE_NAME = "tingbook_book_skip"
    const val KEY = "book_skip_json"
    fun load(store: KeyValueStore, bookId: String): SkipSettings?   // null = 用全局设置
    fun save(store: KeyValueStore, bookId: String, s: SkipSettings)
    fun clear(store: KeyValueStore, bookId: String)
    // 所有写入 commit = true（对应原 .commit()）
}

// storage/BookSpeedStore.kt
object BookSpeedStore {
    const val STORE_NAME = "tingbook_book_speed"
    const val KEY = "book_speed_json"
    const val GLOBAL_KEY = "__global__"
    const val MIN = 0.5f
    const val MAX = 3.0f
    fun load(store: KeyValueStore, bookId: String): Float?   // 缺 "speed" 键返回 null
    fun save(store: KeyValueStore, bookId: String, speed: Float)
    fun clear(store: KeyValueStore, bookId: String)
    fun loadGlobal(store: KeyValueStore): Float
    fun saveGlobal(store: KeyValueStore, speed: Float)
    fun effective(store: KeyValueStore, bookId: String): Float
    // sanitize: if (speed.isFinite() && speed > 0f) speed.coerceIn(MIN, MAX) else 1f
    // 写入 JSON 用 sanitize(speed).toDouble()；所有写入 commit = true
}
```

#### 3.6 DownloadLinkCache

```kotlin
// storage/DownloadLinkCache.kt
object DownloadLinkCache {
    const val STORE_NAME = "quark_download_links"
    const val TTL_MS = 30 * 60 * 1000L
    fun keyFor(source: SourceType, path: String): String =
        if (source == SourceType.BAIDU) "baidu:$path" else path

    fun get(store: KeyValueStore, fid: String): String?
    fun getUa(store: KeyValueStore, fid: String): String?       // 旧条目无 ua → null
    fun getCookie(store: KeyValueStore, fid: String): String?   // 旧条目无 cookie → null
    fun putAll(
        store: KeyValueStore,
        map: Map<String, String>,
        uaByFid: Map<String, String> = emptyMap(),
        cookieByFid: Map<String, String> = emptyMap()
    )
    fun remove(store: KeyValueStore, fids: Collection<String>)
    // 写入 commit = false；expire = currentTimeMillis() + TTL_MS；
    // store.allKeys().size > 2000 时清理 expire <= now 的条目（逐条 runCatching 忽略坏 JSON）
}
```

#### 3.7 PlaybackCredentials（同步镜像）

```kotlin
// storage/PlaybackCredentials.kt
object PlaybackCredentials {
    const val STORE_NAME = "tingbook_playback_credentials"
    const val K_COOKIE = "quark_cookie"
    const val K_USER = "webdav_user"
    const val K_PASS = "webdav_pass"
    const val K_BAIDU_COOKIE = "baidu_cookie"

    data class Cred(
        val quarkCookie: String = "",
        val webDavUser: String = "",
        val webDavPass: String = "",
        val baiduCookie: String = ""
    )

    fun load(store: KeyValueStore): Cred
    /** commit = true（对应原 .commit()，保证后续启动立刻读到） */
    fun save(store: KeyValueStore, cred: Cred)
    fun saveQuarkCookie(store: KeyValueStore, cookie: String)
    fun saveBaiduCookie(store: KeyValueStore, cookie: String)
    /** 双写语义：镜像 commit + 回调宿主补写 DataStore */
    fun updateQuarkCookie(
        store: KeyValueStore,
        cookie: String,
        onDataStoreSync: (String) -> Unit = {}
    )
    /** 镜像优先；镜像为空时由 fallback（宿主阻塞读 DataStore）补齐并写镜像 */
    fun restore(store: KeyValueStore, fallback: () -> Cred = { Cred() }): Cred
    /** 纯映射：镜像 Cred → P2 RemoteCredentials，供 AndroidBridge.bindHost(credentials = ...) 动态读取 */
    fun toRemoteCredentials(cred: Cred): RemoteCredentials = RemoteCredentials(
        quarkCookie = cred.quarkCookie,
        baiduCookie = cred.baiduCookie,
        webDavAuth = cred.webDavUser.takeIf { it.isNotBlank() }
            ?.let { WebDavAuth(it, cred.webDavPass) }
    )
}
```
> **防循环约定**：`PlaybackCredentials` 不调用 `PlatformBridge.credentialsProvider().updateQuarkCookie(...)`；`QuarkSource` 的 `onCookieUpdated` 仍由 P2 `AndroidBridge.bindHost` 的宿主 lambda 接收，宿主在其中调用 `updateQuarkCookie(store, it) { runBlocking { SettingsStore(context).saveQuark(it) } }`，而 `credentials` lambda 每次动态读取 `PlaybackCredentials.load(store)` → 与 Android 原 `AppState` + `PlaybackCredentials` 镜像完全一致且无回调递归。

#### 3.8 类关系图

```mermaid
classDiagram
    direction LR
    class KeyValueStore {
        <<interface>>
        +String name
        +getString(key, default) String
        +putString(key, value, commit)
        +getBoolean / putBoolean
        +getInt / putInt
        +getLong / putLong
        +remove(key, commit)
        +contains(key) bool
        +allKeys() Set~String~
        +observe() Flow~Unit~
    }
    class FileGateway {
        <<interface>>
        +exists(fileName) bool
        +readText(fileName) String?
        +writeText(fileName, text) bool
        +delete(fileName) bool
    }
    class InMemoryKeyValueStore
    class InMemoryFileGateway
    class PlatformBridge {
        <<expect object>>
        +credentialsProvider() RemoteCredentialsProvider
        +registerCredentialsProvider(p)
        +logPlaybackDiagnostics(tag, msg)
        +registerDiagnosticsSink(sink)
        +keyValueStore(name) KeyValueStore
        +fileGateway() FileGateway
        +registerKeyValueStore(name, store)
        +registerFileGateway(gateway)
    }
    class AndroidBridge {
        <<androidMain object>>
        +bindHost(credentials, onQuarkCookieUpdated, diagnostics, keyValueStoreFactory, fileGateway)
    }
    class AndroidStorage {
        <<androidMain object>>
        +sharedPreferencesKeyValueStore(context, name) KeyValueStore
        +filesDirFileGateway(context) FileGateway
    }
    class SettingsKeys {
        <<object>>
        +19 个 key 常量 + 8 个默认值
    }
    class SettingsStore {
        +13 个 Flow 属性
        +13 个 suspend save/clear 方法
    }
    class BookCache {
        <<object>>
        +int SCHEMA_VERSION = 5
        +String FILE_NAME = book_snapshot.json
        +Snapshot
        +load(gateway) Snapshot
        +isStale(gateway) bool
        +save(gateway, books, tracksMap)
    }
    class ProgressStore {
        <<object>>
        +String STORE_NAME = tingbook_progress
        +loadCompleted / saveCompleted / clearCompleted
        +loadTracks / saveTrack / clearTracks
        +loadAll / save / clear
    }
    class BookSkipStore {
        <<object>>
        +load / save / clear
    }
    class BookSpeedStore {
        <<object>>
        +GLOBAL_KEY = __global__
        +load / save / clear
        +loadGlobal / saveGlobal / effective
    }
    class DownloadLinkCache {
        <<object>>
        +long TTL_MS = 1800000
        +keyFor(source, path) String
        +get / getUa / getCookie
        +putAll / remove
    }
    class PlaybackCredentials {
        <<object>>
        +Cred
        +load / save / saveQuarkCookie
        +saveBaiduCookie / updateQuarkCookie / restore
        +toRemoteCredentials(cred) RemoteCredentials
    }
    class JsonOpt {
        <<object · P2 复用>>
        +parseObject / has / optString / optInt / optLong / optBoolean
    }

    KeyValueStore <|.. InMemoryKeyValueStore
    FileGateway <|.. InMemoryFileGateway
    AndroidStorage ..> KeyValueStore : creates
    AndroidStorage ..> FileGateway : creates
    AndroidBridge ..> PlatformBridge : registers
    PlatformBridge ..> KeyValueStore : provides
    PlatformBridge ..> FileGateway : provides
    SettingsStore ..> SettingsKeys : uses
    SettingsStore ..> KeyValueStore : uses
    BookCache ..> FileGateway : uses
    ProgressStore ..> KeyValueStore : uses
    BookSkipStore ..> KeyValueStore : uses
    BookSpeedStore ..> KeyValueStore : uses
    DownloadLinkCache ..> KeyValueStore : uses
    PlaybackCredentials ..> KeyValueStore : uses
    BookCache ..> JsonOpt : opt* 容错
    ProgressStore ..> JsonOpt : opt* 容错
    BookSkipStore ..> JsonOpt : opt* 容错
    BookSpeedStore ..> JsonOpt : opt* 容错
    DownloadLinkCache ..> JsonOpt : opt* 容错
```

---

### 4. 序列化模型与 key / JSON 字段映射表

#### 4.1 Namespace 与提交语义总表

| Store | `KeyValueStore.name` / `FileGateway` | 原 Android 介质 | 写提交语义 |
|---|---|---|---|
| `SettingsStore` | `tingbook_settings` | DataStore `tingbook_settings.preferences_pb` | `commit=false`（DataStore 实际 `edit`） |
| `ProgressStore` | `tingbook_progress` | SharedPreferences | `commit=false`（`apply()`） |
| `BookSkipStore` | `tingbook_book_skip` | SharedPreferences | `commit=true`（`commit()`） |
| `BookSpeedStore` | `tingbook_book_speed` | SharedPreferences | `commit=true`（`commit()`） |
| `DownloadLinkCache` | `quark_download_links` | SharedPreferences | `commit=false`（`apply()`） |
| `PlaybackCredentials` | `tingbook_playback_credentials` | SharedPreferences | `commit=true`（`commit()`） |
| `BookCache` | 文件名 `book_snapshot.json` | `Context.filesDir` | 整文件覆盖写，异常吞掉 |

#### 4.2 JSON 字段逐项映射

| Key / 文件 | JSON 顶层结构 | 字段（类型） | 缺省/容错默认 | 备注 |
|---|---|---|---|---|
| `book_snapshot.json` | `{"schema":5,"books":[...],"tracks":{bookId:[...]}}` | `schema`(int=5) | `isStale` 读 `optInt("schema",0) < 5` | 仅触发重扫，不删文件 |
| ↳ `books[i]` | JSON 对象 | `id`(String), `title`(String), `source`(String enum→`valueOf` 失败回退 `LOCAL`), `path`(String), `trackCount`(Int), `addedAt`(Long), `cover`(String), `group`(String), `shortTitle`(String) | 字符串 `""` / 数值 `0` / `source=LOCAL` | 老缓存缺 `group`/`shortTitle` → `""`；写入字段顺序逐字保持 |
| ↳ `tracks[bookId][j]` | JSON 对象 | `id`, `title`, `bookId`, `bookTitle`, `source`(enum), `path`, `index`(Int), `size`(Long), `durationMs`(Long), `ext`(String) | `durationMs=0L`、`ext=""`、`source=LOCAL` | `playUa`/`playCookie` **不落盘**，load 为 `""`；老缓存缺 `durationMs`/`ext` 不崩 |
| `progress_json` | `{bookId: {…}}` | `trackId`(String), `trackIndex`(Int), `positionMs`(Long), `updatedAt`(Long) | `""` / `0` / `0L` | `save` 时 `updatedAt=currentTimeMillis()`，忽略入参 `progress.updatedAt` |
| `track_positions_json` | `{trackId: positionMs}` | 值 Long | `loadTracks` 只返 `v > 0` | `saveTrack(0)` → `remove(trackId)`；`<0` 或空白 key 直接返回 |
| `completed_tracks_json` | `{trackId: true}` | 值 Boolean | `optBoolean(key,false)` 为 true 才收入集合 | 缺省 `"{}"`；`saveCompleted` 空白 key 返回 |
| `book_skip_json` | `{bookId: {…}}` | `introEnabled`(Boolean), `introSeconds`(Int), `outroEnabled`(Boolean), `outroSeconds`(Int) | `true / 45 / true / 30` | `load` 无该 bookId → `null`（回退全局） |
| `book_speed_json` | `{bookId: {"speed":Double}, "__global__": {"speed":Double}}` | `speed`(Double) | 缺 `"speed"` 键 → `null`；全局默认 `1.0` | `sanitize` 到 `[0.5f, 3.0f]`，非有限/≤0 → `1f` |
| `quark_download_links` 单条 | 每条一个 JSON 字符串 | `url`(String), `expire`(Long), `ua`(String), `cookie`(String) | 缺 `ua`/`cookie` → `""`（getUa/getCookie 返回 null） | `expire = now + 30*60*1000`；`expire <= now` 删除并返回 null；`>2000` 条清理过期项 |
| ↳ key 规则 | `DownloadLinkCache.keyFor(source,path)` | `BAIDU → "baidu:$path"`，其余 `→ path` | — | 与 P2 `ResolveResult` 及播放换链缓存 key 完全一致 |
| `tingbook_playback_credentials` | 4 个独立字符串键 | `quark_cookie`, `webdav_user`, `webdav_pass`, `baidu_cookie` | `""` | `save`/`saveQuarkCookie`/`saveBaiduCookie`/`updateQuarkCookie` 均 `commit=true` |

#### 4.3 关键时序（旧缓存冷启动 + `__puus` 双写）

```mermaid
sequenceDiagram
    autonumber
    participant Host as 宿主 App (P4)
    participant AB as AndroidBridge / PlatformBridge
    participant BC as BookCache
    participant DL as DownloadLinkCache
    participant PC as PlaybackCredentials
    participant QS as QuarkSource (P2)
    participant KV as KeyValueStore (DataStore/SP)

    Note over Host,KV: 启动注册（P3 仅提供门面，不改老工程）
    Host->>AB: bindHost(credentials, onQuarkCookieUpdated, diagnostics,<br/>keyValueStoreFactory, fileGateway)
    AB->>AB: registerKeyValueStore("tingbook_settings", DataStore-backed)<br/>registerKeyValueStore(其余 5 个, SharedPreferences)<br/>registerFileGateway(filesDir)

    Note over Host,KV: 冷启动加载旧缓存
    Host->>BC: load() / isStale()
    BC->>AB: fileGateway()
    BC->>KV: readText("book_snapshot.json")
    KV-->>BC: 旧版 JSON（schema=4/5，缺 group/shortTitle/durationMs/ext）
    BC-->>Host: Snapshot(逐字段 opt* 回退默认)；isStale 仅提示重扫

    Note over Host,KV: __puus 滚动更新双写
    QS->>QS: absorbSetCookie → 仅变化时触发 onCookieUpdated
    QS-->>Host: onCookieUpdated(newCookie)
    Host->>PC: updateQuarkCookie(store, newCookie)<br/>{ runBlocking { SettingsStore.saveQuark(newCookie) } }
    PC->>KV: putString("quark_cookie", newCookie, commit=true)
    PC->>KV: onDataStoreSync(newCookie) → DataStore saveQuark
    Note over AB,PC: credentials lambda 每次动态读 PlaybackCredentials.load(store)<br/>→ RemoteProfile.headers() 无启动快照、无回调递归

    Host->>DL: putAll(store, urls, uaByFid, cookieByFid)
    DL->>KV: putString(keyFor(source,fid), {"url":...,"expire":...,"ua":...,"cookie":...}, commit=false)
```

---

### 5. P3 红线逐条落地核对表

| # | 红线 | 落地位置与强制要求 |
|---|---|---|
| 1 | 既有 key 名与 JSON 结构逐字不变 | `SettingsKeys` 19 常量；`ProgressStore` 三 key；`BookSkipStore`/`BookSpeedStore`/`DownloadLinkCache`/`PlaybackCredentials` 全量 namespace 与 key 见 §4.1/§4.2；`BookCache` 字段顺序与写入文本一致 |
| 2 | `BookCache.SCHEMA_VERSION=5` 不变 | `const val SCHEMA_VERSION = 5`；`isStale` = `optInt("schema",0) < 5`；仅触发重扫，不删文件 |
| 3 | 老缓存缺字段回退默认不变 | `group=""`、`shortTitle=""`、`durationMs=0L`、`ext=""`、`source` 非法回退 `LOCAL`；损坏 JSON 整体返回空 `Snapshot()` 不崩 |
| 4 | 进度三 key 语义不变 | `saveTrack(0)` 删除 key；`loadTracks` 只返 `v>0`；`completed` 用 `optBoolean`；`save` 的 `updatedAt=currentTimeMillis()`；全部写入 `commit=false` |
| 5 | `DownloadLinkCache` TTL / 前缀 / 清理 | `TTL_MS=30*60*1000L`；`keyFor` 对 `BAIDU` 加 `baidu:`；条目 `url/expire/ua/cookie`；命中过期即删除；`allKeys().size>2000` 清理过期项 |
| 6 | `__puus` 双写镜像 | `PlaybackCredentials` 4 键镜像 `commit=true` + `updateQuarkCookie(..., onDataStoreSync)` 回调宿主补写 DataStore；`restore` 镜像优先、fallback 补齐；与 P2 `AndroidBridge.bindHost` 串联不循环 |
| 7 | commonMain 零平台依赖 | 不出现 `java.*`/`android.*`/`com.tingbook.app.*`；`currentTimeMillis()` 用 P1 expect；文件与存储走 `KeyValueStore`/`FileGateway` |
| 8 | 与 P2 桥接一致 | 仅扩展 `PlatformBridge` expect object 与 `AndroidBridge.bindHost` 可选参数；P2 既有成员签名零改动；禁止第二套桥接 |
| 9 | P3 不启用 iOS target | `shared/build.gradle.kts` 不改 target；接口保证 P5 可用 NSUserDefaults + 沙盒实现（见 §6） |

---

## Part B：任务分解

### 6. iOS 14–16 / P5 落地约束（本阶段不写 iOS 代码）

1. `KeyValueStore` 的 iOS actual（`DarwinKeyValueStore(name)`）：用 `NSUserDefaults.standard`，为隔离 namespace 对 key 加 `"$name:"` 前缀（iOS 无旧数据，不改 Android 磁盘 key）；`commit=true` 调 `synchronize()`；`observe()` 可用 `UserDefaults.didChangeNotification`（iOS 14 可用）经 `callbackFlow` 转 `Flow<Unit>`。
2. `FileGateway` 的 iOS actual（`SandboxFileGateway`）：定位 `FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first` 下 `tingbook/` 子目录（不存在则 `createDirectory`），仅接受相对文件名如 `book_snapshot.json`；全部使用 iOS 14 可用 Foundation API。
3. `PlatformBridge` 的 iOS actual：按相同 `registerKeyValueStore(name, store)` / `registerFileGateway(gateway)` 契约注册；默认 `InMemoryKeyValueStore` / `InMemoryFileGateway`。
4. `SettingsStore` 的 `Flow` API 与 `observe()` 契约在 iOS 上天然成立（NSUserDefaults 变更通知），无需 Android DataStore；`PlaybackCredentials` 的 `onDataStoreSync` 钩子在 iOS 可传空 lambda。
5. 沿用老大决策：iOS 14 部署目标、全量 MobileVLCKit（唯一媒体选项来源 `VlcOptions`）、CI pin `macos-15` + Xcode 16.4 + Kotlin 2.2.10 不动。

### 7. 有序任务列表 T01–T05

#### T01 · 平台存储抽象与 P2 桥接扩展（P0）
- **Dependencies**: 无 · **Priority**: P0
- **Source Files**（9）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/platform/KeyValueStore.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/platform/FileGateway.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/platform/InMemoryStorage.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`（改）
  - `shared/src/androidMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`（改）
  - `shared/src/jvmMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`（改）
  - `shared/src/androidMain/kotlin/com/tingbook/shared/android/AndroidStorage.kt`
  - `shared/src/androidMain/kotlin/com/tingbook/shared/android/AndroidBridge.kt`（改）
- **实现要点**: 按 §3.1 精确签名实现；`commit` 参数语义（androidMain SharedPreferences `commit()`/`apply()`）；`PlatformBridge` 按 name 缓存已注册 store，未注册返回 `InMemoryKeyValueStore(name)`，fileGateway 默认 `InMemoryFileGateway`；`AndroidBridge.bindHost` 追加两个可选函数式参数置末，保持 P2 二进制/源码调用兼容；`AndroidStorage` 严禁 import `com.tingbook.app.*`。
- **Android 回归验证点**: 既有 62/62 测试全绿（P2 `AndroidBridge.bindHost` 三参调用不破）；`AndroidStorage.sharedPreferencesKeyValueStore(ctx,"x")` 的 `commit=true`/`false` 与原 `commit()`/`apply()` 等价；`filesDirFileGateway` 读写 `book_snapshot.json` 落在 `context.filesDir`；`PlatformBridge` 注册前后 `keyValueStore(name)` 行为正确。

#### T02 · 设置存储与书单快照缓存（P0）
- **Dependencies**: T01 · **Priority**: P0
- **Source Files**（4）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/storage/SettingsKeys.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/storage/SettingsStore.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/storage/BookCache.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P3SettingsAndBookCacheTest.kt`
- **实现要点**: 19 个 key 与 8 个默认值逐字对齐 §4.2；Flow 属性全部由 `store.observe().map{...}` 构造；`save*` 保留 `suspend`；`clearQuark`/`clearBaidu` 用 remove 不写空串；`BookCache` 用 `JsonOpt` + `buildJsonObject` 保持字段顺序与紧凑输出，解析非对象数组项或坏 JSON 整体回退 `Snapshot()`；`isStale` 不删文件。
- **Android 回归验证点**: 旧 DataStore `tingbook_settings.preferences_pb` 中 19 key 经 DataStore-backed `KeyValueStore` 无损读回（默认 `theme_mode=system`/`color_palette=classic`/`audio_focus=true`/`duration_prefetch_on_wifi=true`/`intro 45`/`outro 30`）；旧 `book_snapshot.json`（`schema=5` 及 `schema=4`，缺 `group`/`shortTitle`/`durationMs`/`ext`）冷启动无损加载且 `isStale` 仅 schema<5 为 true；损坏 JSON 返回空 Snapshot 不崩；新写文件与原 `JSONObject.toString()` 文本一致。

#### T03 · 收听进度、单书跳过与倍速存储（P0）
- **Dependencies**: T01 · **Priority**: P0（可与 T02 并行）
- **Source Files**（4）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/storage/ProgressStore.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/storage/BookSkipStore.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/storage/BookSpeedStore.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P3ProgressAndOverridesTest.kt`
- **实现要点**: 按 §3.4/§3.5 与 §4.2 实现；复用 `JsonOpt` 解析与紧凑写；`ProgressStore` 全 `commit=false`、其余两 Store 全 `commit=true`；`BookSpeedStore.sanitize` 与 `has("speed")` 判定逐行对齐；所有异常吞掉不打断播放/切书。
- **Android 回归验证点**: `progress_json` / `track_positions_json` / `completed_tracks_json` 三 key 行为逐项对照（0 位置删 key、`loadTracks` 过滤 `<=0`、`save` 写 `currentTimeMillis()`、clear 仅删指定项）；`book_skip_json` 默认 `true/45/true/30` 与空白 bookId 返回 null；`book_speed_json` 的 `GLOBAL_KEY="__global__"`、`0.4→0.5`、`5→3`、`NaN/Inf→1`、`effective` 专属优先。

#### T04 · 直链缓存与播放凭据镜像（P0）
- **Dependencies**: T01 · **Priority**: P0（可与 T02/T03 并行）
- **Source Files**（3）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/storage/DownloadLinkCache.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/storage/PlaybackCredentials.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P3LinkCacheAndCredentialsTest.kt`
- **实现要点**: 按 §3.6/§3.7 实现；`TTL_MS`、`keyFor` 的 `baidu:` 前缀、`ua`/`cookie` 字段、`2000` 条清理、`expire > currentTimeMillis()` 判定；`PlaybackCredentials` 4 键全部 `commit=true`，`updateQuarkCookie` 镜像 commit + `onDataStoreSync` 回调，`restore` 镜像优先 fallback 补齐，`toRemoteCredentials` 纯映射供 P2 桥接。
- **Android 回归验证点**: TTL 30min 边界（未过期命中、过期删除返回 null）、`baidu:` 前缀隔离、旧条目无 `ua`/`cookie` 返回 null 触发回退、`putAll` 空 map 不写、>2000 条仅清过期；`__puus` 更新经 `updateQuarkCookie` 同步写 `tingbook_playback_credentials` 且回调 DataStore 补写，`restore` 冷启动镜像优先；与 P2 `QuarkSource` 的 `onCookieUpdated` 串联无递归。

#### T05 · 契约回归夹具与 JVM 文件落地验证（P1）
- **Dependencies**: T02, T03, T04 · **Priority**: P1
- **Source Files**（3）:
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P3RegressionFixtures.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P3IntegrationTest.kt`
  - `shared/src/jvmTest/kotlin/com/tingbook/shared/P3JvmFileGatewayTest.kt`
- **实现要点**: 夹具收集 Android 原版真实格式样本（v4/v5 老缓存缺字段与损坏样本、三 key 进度样本、book_skip/speed、download link cache 含 `baidu:` 与旧条目、playback credentials）；`P3IntegrationTest` 串联 `BookCache → ProgressStore → DownloadLinkCache → PlaybackCredentials → PlatformBridge` 与 `SettingsStore.observe()` 变更流；`P3JvmFileGatewayTest` 验证 JVM 文件读写/删除/不存在路径。
- **Android 回归验证点**: `F:/gradle/gradle-8.11.1/bin/gradle.bat :shared:jvmTest :shared:compileDebugKotlinAndroid :androidApp:compileDebugKotlin` BUILD SUCCESSFUL；P1+P2+P3 全部测试全绿（≥62 + P3 新增）；`F:/tingbook-android` 工作区零改动；§5 红线 1–9 逐项通过。

### 8. Task Dependency Graph

```mermaid
graph LR
  T01["T01 平台存储抽象<br/>KeyValueStore / FileGateway / Bridge 扩展"] --> T02["T02 SettingsKeys / SettingsStore / BookCache"]
  T01 --> T03["T03 ProgressStore / BookSkipStore / BookSpeedStore"]
  T01 --> T04["T04 DownloadLinkCache / PlaybackCredentials"]
  T02 --> T05["T05 回归夹具 + 集成 + JVM FileGateway 测试"]
  T03 --> T05
  T04 --> T05
```
> T02 / T03 / T04 在 T01 完成后可三路并行。

---

### 9. Shared Knowledge（跨任务统一约定）

1. **零新依赖**：复用 P2 的 `kotlinx-coroutines-core:1.9.0`、`kotlinx-serialization-json:1.8.1`；`shared/build.gradle.kts` 的 target 与依赖列表 P3 不改。
2. **JSON 统一**：复用 `JsonOpt`（`isLenient=true; ignoreUnknownKeys=true`；`optString` 取 `JsonPrimitive.content`；`has(key)` 按 key 存在判定）；写入用 `buildJsonObject`/`buildJsonArray` 输出紧凑无空格，字段顺序与 Android `JSONObject` 逐字一致。
3. **时间统一**：一律 `com.tingbook.shared.platform.currentTimeMillis()`，禁止 `System.currentTimeMillis()`。
4. **提交语义统一**：`commit=true` 仅用于 `BookSkipStore`、`BookSpeedStore`、`PlaybackCredentials`（对齐原 `.commit()`）；`ProgressStore`、`DownloadLinkCache`、`SettingsStore` 用 `commit=false`（对齐原 `.apply()` / DataStore `edit`）。
5. **异常策略统一**：所有存储读写 `runCatching`/try-catch 吞异常并返回默认值（空串/空集合/空 Snapshot/false），绝不因缓存损坏或写入失败打断扫描与播放。
6. **桥接唯一性**：只扩展 P2 `PlatformBridge` 与 `AndroidBridge.bindHost`，禁止新建第二套桥接对象；`AndroidBridge.bindHost` 新增参数置末且带默认值，保证 P2 调用源码兼容。
7. **工程隔离**：`shared` 任何源集禁止 `import com.tingbook.app.*`；P3 不写宿主接线代码、不改 `F:/tingbook-android`；宿主适配在 P4 通过 `AndroidStorage` + `AndroidBridge.bindHost` 完成。
8. **命名空间与 key 不变**：7 个存储 namespace、19 个设置 key、7 份 JSON 字段、`book_snapshot.json`、`SCHEMA_VERSION=5`、`baidu:` 前缀、30min TTL 全部逐字不变。
9. **iOS 可落地性**：`FileGateway` 只接受相对文件名；`KeyValueStore.observe()` 契约可用 NSUserDefaults 通知实现；commonMain 零 `java.*`/`android.*`。

### 10. Anything UNCLEAR（需主理人/老大确认）

| # | 待明确事项 | 本设计默认假设 |
|---|---|---|
| Q1(P3) | 宿主在 P4 接入时，是否为 `"tingbook_settings"` 注册 **DataStore-backed `KeyValueStore`**（读 `tingbook_settings.preferences_pb`）？ | **强建议是**：若误接同名 SharedPreferences，旧版 19 个设置将全部读不到；本设计已在 §1.1/§9 明确约束，需 P4 接线时严格执行 |
| Q2(P3) | P3 是否需要在 `AndroidBridge` 预留存储钩子？ | **建议预留**：`bindHost` 追加 `keyValueStoreFactory` + `fileGateway` 两个可选函数式参数（默认 null → 内存实现），同时新增 `AndroidStorage` 提供 SharedPreferences/filesDir 工厂；P3 只提供门面与工厂，不写宿主接线代码 |
| Q3(P3) | `KeyValueStore.observe(): Flow<Unit>` 默认 `flowOf(Unit)` 是否满足 `SettingsStore` 的 Flow 语义？ | 满足初始发射；Android DataStore-backed 实际必须覆盖为 `context.dataStore.data.map { Unit }` 以保持跨实例/跨进程变更响应；iOS 用 `didChangeNotification` |
| Q4(P3) | `PlatformBridge` 扩展方式：继续扩 `expect object` 还是改 `expect interface` + 全局实例？ | **继续扩 `expect object`**，与 P2 保持同一桥接、避免另起体系；androidMain/jvmMain actual 各补 4 个函数 |
| Q5(P3) | `FileGateway` 使用相对文件名（由各平台决定沙盒根）是否接受？ | 接受：Android=`Context.filesDir`，JVM=`InMemoryFileGateway`（`P3JvmFileGatewayTest` 可用临时目录实际实现），iOS=`Application Support/tingbook/`；避免绝对路径泄漏到 commonMain |
| Q6(P3) | `PlaybackCredentials` 在 commonMain 仅管镜像 + `onDataStoreSync` 回调，是否接受？ | 接受：避免 `shared` 依赖 `androidx.datastore`，同时精确保留原 `updateQuarkCookie` 的「镜像 commit + DataStore 补写」双写语义，且不引入 P2 回调递归 |

---

### 11. 未来宿主接线契约（仅示意，P3 不写入代码、不改 `F:/tingbook-android`）

```
启动阶段（P4 由宿主 App 调用一次，SharedPreferences / DataStore 适配均在宿主侧）：
  AndroidBridge.bindHost(
      credentials = { PlaybackCredentials.toRemoteCredentials(
                          PlaybackCredentials.restore(playbackStore) { dataStoreCredsBlocking() }) },
      onQuarkCookieUpdated = { updated ->
          PlaybackCredentials.updateQuarkCookie(playbackStore, updated) {
              runBlocking(Dispatchers.IO) { SettingsStore(context).saveQuark(it) }
          }
      },
      diagnostics = { tag, msg -> PlaybackDiagnostics.log(tag, msg) },
      keyValueStoreFactory = { name ->
          when (name) {
              "tingbook_settings" -> dataStoreBackedKeyValueStore(context.dataStore) // 保旧设置
              else -> AndroidStorage.sharedPreferencesKeyValueStore(context, name)
          }
      },
      fileGateway = AndroidStorage.filesDirFileGateway(context)
  )
效果：7 份存储 key/JSON 与磁盘格式零变化；RemoteProfile 动态读镜像无启动快照；
      __puus 双写、旧缓存冷启动、进度三 key 行为与 Android 原版完全一致。
```
