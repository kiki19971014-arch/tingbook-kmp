# 听书 App KMP 重构 · P2 增量架构设计与有序任务分解

> 作者：高见远（架构师） · 工程：`F:/tingbook-kmp` · 阶段：P2（网络与书源跨平台化）
> 硬约束：**严禁触碰 `F:/tingbook-android`**（零改动、两工程不混）；`F:/tingbook-kmp` 独立 Gradle 工程。
> 本文只做设计与任务拆解，不含业务代码实现；所有路径相对 `F:/tingbook-kmp`，除非显式写出绝对路径。

---

## 0. 范围与基线

### 0.1 P0/P1 已验证基线（不得破坏）

| 项 | 现状 |
|---|---|
| 工具链 | Gradle `F:/gradle/gradle-8.11.1/bin/gradle.bat`、JDK `F:/jdk/jdk-17.0.21.1+2`、Kotlin `2.2.10`、AGP `8.7.3`、Gradle `8.11.1` |
| 配置 | `settings.gradle.kts`（`:shared`、`:androidApp`）、`build.gradle.kts`、`gradle.properties`、`gradle/wrapper/gradle-wrapper.properties`、`shared/build.gradle.kts`（当前 `androidTarget` + `jvm`） |
| commonMain | `model/Models.kt`（Book/Track/SourceType/WebDavConfig/SkipSettings/ListenProgress，`Book.addedAt = currentTimeMillis()`）、`model/TrackPlayState.kt`、`domain/{BookTitle,CoverMatcher,LibraryGroups,ResumeRules,SkipRules}.kt`、`playback/VlcOptions.kt`、`platform/PlatformClock.kt`（`expect fun currentTimeMillis(): Long`） |
| 平台 actual | `androidMain/platform/PlatformClock.kt`、`jvmMain/platform/PlatformClock.kt` |
| 测试 | `commonTest/.../P1RulesTest.kt` 14 项全绿；`:shared:jvmTest :shared:compileDebugKotlinAndroid :androidApp:compileDebugKotlin` BUILD SUCCESSFUL |

### 0.2 P2 迁移范围（来源均为只读参考）

| Android 原文件（`F:/tingbook-android/app/src/main/java/com/tingbook/app/`） | 目标（KMP `shared/src/commonMain/...`） | 处理方式 |
|---|---|---|
| `data/QuarkSource.kt` | `remote/QuarkSource.kt` | 纯逻辑平移，OkHttp→Ktor 3 |
| `data/BaiduSource.kt` | `remote/BaiduSource.kt` | 纯逻辑平移，OkHttp→Ktor 3 |
| `data/WebDavSource.kt` | `remote/WebDavSource.kt` | 纯逻辑平移，OkHttp→Ktor 3，DOM→xmlutil |
| `data/RemoteLinkProbe.kt` | `remote/RemoteLinkProbe.kt` | 纯逻辑平移，OkHttp→Ktor 3 |
| `data/DownloadLinkCache.kt` | **不迁**（P2 留 androidMain） | 仅抽 `RemoteConfig`/`RemoteCredentials` 模型；原 key/TTL/前缀保持 |
| `player/RemoteProfile.kt` | `playback/RemoteProfile.kt` | 抽离 `AppState` 依赖为 `RemoteCredentialsProvider` |
| `player/WmaHeader.kt` | `playback/WmaHeader.kt` | `RandomAccessFile`/`PlaybackDiagnostics` 改 `expect`/`PlatformBridge` |
| `data/LocalSource.kt:18-30` | `domain/NaturalCompare.kt` | 仅下沉 `naturalCompare` |
| `data/SettingsStore.kt` / `BookCache.kt` / `ListeningProgress.kt` / `player/PlaybackCredentials.kt` | **不迁**（P2 留 androidMain） | 既有 key 与 SCHEMA_VERSION=5 不变 |

---

## Part A：增量架构

### 1. Implementation Approach（难点与技术选型）

#### 1.1 核心技术难点

1. **OkHttp → Ktor 3 的语义等价**：原代码多处人工读 401/403/404 与 HTML 验证页、手工合并 `Set-Cookie`、依赖 `URLEncoder.encode` / `Credentials.basic` 的逐字节输出、以及 Range 短读即断开（服务端可能忽略 Range 而返回整文件）。Ktor 必须 `expectSuccess = false`、禁止 `HttpCookies`、并在 Cookie 快照时机上保持「取链瞬间」语义。
2. **`org.json` opt* 容错等价**：`optString` 对数字型 fs_id/size 返回字面量、`optBoolean` 兼容字符串、`has(key)` 在 `"dir": null` 时为 `true`、`JSONArray.toString()` 紧凑无空格。直接上 `ContentNegotiation` + data class 会因严格类型/空值处理导致语义漂移，因此用 `JsonOpt` 在 `kotlinx-serialization-json` 之上复刻 opt* 原语。
3. **凭据动态性与双工程隔离**：`RemoteProfile.headers()` 每次请求动态读凭据；但 `F:/tingbook-kmp` 绝不能依赖 `F:/tingbook-android` 的 `AppState`/`PlaybackCredentials`/`PlaybackDiagnostics`。采用 `RemoteCredentialsProvider` 接口 + `PlatformBridge` 注册钩子（androidMain/jvmMain/iosMain 各给 actual），宿主 App 未来一行注册即可，P2 编译期零耦合。
4. **跨平台 XML / 文件前缀 / 诊断**：WebDAV 用 `io.github.pdvrieze.xmlutil:core` 按 `localName` + `namespaceUri == "DAV:"` 解析并显式拒绝 `DOCTYPE`（防 XXE/SSRF）；`WmaHeader.probeLocal` 用 `expect fun readFilePrefix`；诊断日志走 `PlatformBridge.logPlaybackDiagnostics`。
5. **iOS 14–16 + 全量 MobileVLCKit**：commonMain 不得出现 `java.*`/`android.*`，所有 expect 在 iosMain 必须有 iOS 14 可用实现；`VlcOptions` 作为唯一媒体选项来源，iOS 不得另起选项工厂。

#### 1.2 选型与理由

| 领域 | 选型（确定版本） | 理由 |
|---|---|---|
| HTTP | `io.ktor:ktor-client-core:3.2.3` + 引擎 `ktor-client-okhttp:3.2.3`（androidMain/jvmMain）、`ktor-client-darwin:3.2.3`（P5 iosMain）、`ktor-client-mock:3.2.3`（commonTest） | KMP 原生多平台；OkHttp 引擎与 Android 原端行为最接近；Darwin 引擎为 iOS 预留；Mock 引擎可做无网络契约测试 |
| JSON | `org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1` | 仅作 `JsonOpt` 底层解析器（`isLenient=true; ignoreUnknownKeys=true`），不引入 ContentNegotiation |
| XML | `io.github.pdvrieze.xmlutil:core:0.90.3` | 纯 Kotlin 多平台 streaming XmlReader，支持 `namespaceURI`/`localName`，不加载外部实体；0.90.3 与 Kotlin 2.2.10 兼容 |
| 协程 | `org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0`（沿用；Ktor 3.2.3 传递依赖可能提升到 1.10.1，属正常） | 与 P1 一致 |
| 架构模式 | commonMain 纯函数/无状态 object + 接口注入（`RemoteCredentialsProvider`、`PlatformBridge`）；各源实现统一 `RemoteSource` 契约 | 易单测、iOS/Android/P5 宿主解耦 |

#### 1.3 模块与包结构图

```mermaid
graph TB
  subgraph KMP["F:/tingbook-kmp (独立工程，零依赖 F:/tingbook-android)"]
    subgraph SHARED[":shared"]
      subgraph CM["commonMain (com.tingbook.shared.*)"]
        direction LR
        MODEL["model/<br/>Models.kt (已有)<br/>TrackPlayState.kt (已有)<br/>RemoteModels.kt (新)"]
        DOMAIN["domain/<br/>BookTitle/CoverMatcher/<br/>LibraryGroups/ResumeRules/SkipRules (已有)<br/>NaturalCompare.kt (新)<br/>AudioExtensions.kt (新)"]
        CODEC["codec/<br/>JsonOpt / UrlCodec /<br/>BasicAuth / CookieMerge / Hex"]
        NET["net/<br/>HttpClientFactory<br/>SetCookieParser"]
        PLAT_C["platform/<br/>PlatformClock (已有)<br/>PlatformBridge (expect object)<br/>PlatformFiles (expect fun)"]
        PLAY["playback/<br/>VlcOptions (已有)<br/>RemoteProfile (新)<br/>WmaHeader (新)"]
        REMOTE["remote/<br/>RemoteCredentialsProvider<br/>RemoteSource (统一接口+ResolveResult)<br/>RemoteLinkProbe / BaiduSource<br/>WebDavSource / QuarkSource"]
      end
      subgraph AM["androidMain (com.tingbook.shared.*)"]
        AM1["platform/PlatformBridge.kt (actual)<br/>platform/PlatformFiles.kt (actual)<br/>net/HttpClientFactory.kt (OkHttp actual)<br/>android/AndroidBridge.kt (宿主注册门面)"]
      end
      subgraph JM["jvmMain (com.tingbook.shared.*)"]
        JM1["platform/PlatformBridge.kt (actual)<br/>platform/PlatformFiles.kt (actual)<br/>net/HttpClientFactory.kt (OkHttp actual)"]
      end
      subgraph IM["iosMain (P5 启用，仅约束)"]
        IM1["platform/PlatformBridge.kt (actual)<br/>platform/PlatformFiles.kt (actual)<br/>net/HttpClientFactory.kt (Darwin actual)<br/>禁 NSHTTPCookieStorage 自动注入"]
      end
      subgraph CT["commonTest"]
        CT1["P1RulesTest.kt (已有)<br/>P2CodecAndProbeTest<br/>P2BaiduWebDavTest<br/>P2QuarkRulesTest / P2QuarkHttpMockTest<br/>P2RegressionFixtures / P2IntegrationTest"]
      end
    end
    APP[":androidApp (占位模块)"]
    SHARED --> APP
    CM --> AM
    CM --> JM
    CM -.P5.-> IM
    CM --> CT
  end
  LEGACY["F:/tingbook-android (只读参考，P2 零改动)"] -.仅设计对照，无编译依赖.-> CM
```

#### 1.4 源集边界清单

| 源集 | 允许 | 禁止 |
|---|---|---|
| `commonMain` | Kotlin stdlib、coroutines、Ktor client-core、kotlinx-serialization-json、xmlutil core、`expect` 声明 | 任何 `java.*`、`android.*`、`com.tingbook.app.*`；`HttpCookies` 插件；`ContentNegotiation` |
| `androidMain` | `java.io.RandomAccessFile`、`java.net.*`（仅 actual 实现）、`kotlinx`、Ktor OkHttp 引擎 | `import com.tingbook.app.*`（两工程隔离，改为 `AndroidBridge` 注入） |
| `jvmMain` | 同 androidMain 的 JVM actual | 同左 |
| `iosMain`（P5） | Foundation / `NSFileHandle` / Ktor Darwin / MobileVLCKit 适配层 | iOS 15+ 独有 API（必须支持 iOS 14）；`HttpCookies`；`NSHTTPCookieStorage` 自动 Cookie 注入 |
| `commonTest` | `kotlin("test")`、`ktor-client-mock`、`kotlinx-coroutines-test` | 真实网络、真实网盘凭据 |

---

### 2. File List（相对 `F:/tingbook-kmp`）

**修改**
- `shared/build.gradle.kts`

**新增 · commonMain**
- `shared/src/commonMain/kotlin/com/tingbook/shared/model/RemoteModels.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/domain/NaturalCompare.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/domain/AudioExtensions.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/codec/JsonOpt.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/codec/UrlCodec.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/codec/BasicAuth.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/codec/CookieMerge.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/codec/Hex.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/net/SetCookieParser.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/platform/PlatformFiles.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/RemoteProfile.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/playback/WmaHeader.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/remote/RemoteCredentialsProvider.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/remote/RemoteSource.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/remote/RemoteLinkProbe.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/remote/BaiduSource.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/remote/WebDavSource.kt`
- `shared/src/commonMain/kotlin/com/tingbook/shared/remote/QuarkSource.kt`

**新增 · androidMain / jvmMain**
- `shared/src/androidMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
- `shared/src/androidMain/kotlin/com/tingbook/shared/platform/PlatformFiles.kt`
- `shared/src/androidMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`
- `shared/src/androidMain/kotlin/com/tingbook/shared/android/AndroidBridge.kt`
- `shared/src/jvmMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
- `shared/src/jvmMain/kotlin/com/tingbook/shared/platform/PlatformFiles.kt`
- `shared/src/jvmMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`

**新增 · commonTest**
- `shared/src/commonTest/kotlin/com/tingbook/shared/P2RegressionFixtures.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P2CodecAndProbeTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P2BaiduWebDavTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P2QuarkRulesTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P2QuarkHttpMockTest.kt`
- `shared/src/commonTest/kotlin/com/tingbook/shared/P2IntegrationTest.kt`

**P5 预留（本阶段不创建）**
- `shared/src/iosMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`、`PlatformFiles.kt`、`shared/src/iosMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`

---

### 3. Data Structures and Interfaces（精确签名契约）

#### 3.1 模型与统一契约

```kotlin
// model/RemoteModels.kt
package com.tingbook.shared.model

data class WebDavAuth(val username: String, val password: String)

/** 配置模型：P2 仅抽象数据，SettingsStore / BookCache / ListeningProgress / DownloadLinkCache / PlaybackCredentials 仍留 androidMain */
data class RemoteConfig(
    val quarkCookie: String = "",
    val baiduCookie: String = "",
    val webDav: WebDavConfig = WebDavConfig()
)

/** 播放/请求凭据快照（每次请求动态读取，禁止启动快照） */
data class RemoteCredentials(
    val quarkCookie: String = "",
    val baiduCookie: String = "",
    val webDavAuth: WebDavAuth? = null
)
```

```kotlin
// remote/RemoteCredentialsProvider.kt
package com.tingbook.shared.remote
import com.tingbook.shared.model.RemoteCredentials

interface RemoteCredentialsProvider {
    fun current(): RemoteCredentials
    /** 夸克 __puus 滚动更新回调；仅当 Cookie 实际变化时才由 QuarkSource 触发 */
    fun updateQuarkCookie(cookie: String)
}
```

```kotlin
// platform/PlatformBridge.kt
package com.tingbook.shared.platform
import com.tingbook.shared.remote.RemoteCredentialsProvider

/** 宿主注册入口：androidMain/iosMain 各自给 actual，避免 shared 反向依赖宿主工程 */
expect object PlatformBridge {
    fun credentialsProvider(): RemoteCredentialsProvider
    fun logPlaybackDiagnostics(tag: String, message: String)
    fun registerCredentialsProvider(provider: RemoteCredentialsProvider)
    fun registerDiagnosticsSink(sink: (String, String) -> Unit)
}

// platform/PlatformFiles.kt
expect fun readFilePrefix(path: String, maxBytes: Int): ByteArray
```

```kotlin
// remote/RemoteSource.kt
package com.tingbook.shared.remote
import com.tingbook.shared.model.*

/** 统一换链结果：夸克/百度/WebDAV 共用，消除原端两个同名 ResolveResult 类的分叉 */
data class ResolveResult(
    val urls: Map<String, String> = emptyMap(),
    val limitedFids: Set<String> = emptySet(),   // 仅夸克 23018 语义，百度恒空
    val reason: String = "",
    val uaByFid: Map<String, String> = emptyMap(),
    val cookieByFid: Map<String, String> = emptyMap()
)

data class ScanResult(
    val books: List<Book>,
    val tracksByBookId: Map<String, List<Track>>
)

interface RemoteSource {
    val sourceType: SourceType
    suspend fun validate(): Result<String>
    suspend fun downloadUrl(id: String): Result<String>
    suspend fun downloadUrls(ids: List<String>): Result<ResolveResult>
    suspend fun scan(root: String, rootName: String): ScanResult
}
```

#### 3.2 编解码与 Cookie 原语

```kotlin
// codec/JsonOpt.kt —— org.json opt* 逐语义等价
object JsonOpt {
    val json: Json = Json { isLenient = true; ignoreUnknownKeys = true }
    fun parseObject(text: String): JsonObject?              // 解析失败返回 null，由调用方按 JSONObject() 空对象处理
    fun parseArray(text: String): JsonArray?
    fun has(obj: JsonObject?, key: String): Boolean          // 必须 key in obj（"dir":null 时为 true）
    fun optString(obj: JsonObject?, key: String, default: String = ""): String
    fun optInt(obj: JsonObject?, key: String, default: Int = 0): Int
    fun optLong(obj: JsonObject?, key: String, default: Long = 0L): Long
    fun optBoolean(obj: JsonObject?, key: String, default: Boolean = false): Boolean
    fun optJSONObject(obj: JsonObject?, key: String): JsonObject?
    fun optJSONArray(obj: JsonObject?, key: String): JsonArray?
    /** 输出紧凑无空格数组；数值型 id 用 JsonPrimitive(Long)，其余原样字符串 */
    fun compactJsonArray(ids: List<String>): String          // 例：[123,456]
}

// codec/UrlCodec.kt —— Java URLEncoder.encode(s, "UTF-8") 逐字节等价（主理人 Q1 裁决覆盖）
object UrlCodec {
    fun urlEncodeUtf8(s: String): String
    fun encodePath(path: String): String                    // split("/") + urlEncodeUtf8(seg).replace("+", "%20")
    fun decodeHref(href: String): String                    // href.replace("+","%2B") 后 UTF-8 percent decode；非法 % 抛 IllegalArgumentException
    fun resolveHref(baseUrl: String, href: String): String  // java.net.URL(base, href) 等价，不做 ".." 规范化
}

// codec/BasicAuth.kt —— okhttp3.Credentials.basic 逐字节等价
object BasicAuth {
    fun encode(username: String, password: String): String  // "Basic " + Base64("$username:$password".toByteArray(Charsets.ISO_8859_1))
}

// codec/CookieMerge.kt —— QuarkSource.absorbSetCookie 等价
object CookieMerge {
    /** LinkedHashMap 保序合并；仅变化时返回新串（调用方据此触发 onCookieUpdated） */
    fun absorbSetCookie(current: String, setCookieHeaders: List<String>): String
    fun stripCookie(cookie: String, name: String): String   // 用于 refreshSignature() 剔除 __puus、保留 __pus
}

// codec/Hex.kt
object Hex { fun toUpperHex(bytes: ByteArray): String }     // "%02X" 纯 Kotlin 实现

// domain/NaturalCompare.kt
fun naturalCompare(a: String, b: String): Int               // LocalSource.kt:18-30 逐行平移

// domain/AudioExtensions.kt
object AudioExtensions {
    val CLOUD_AUDIO_EXT: Set<String>   // mp3,m4a,m4b,aac,flac,wav,ogg,opus,wma,ape,mp4,m4v
    val WEBDAV_AUDIO_EXT: Set<String>  // mp3,m4a,m4b,aac,flac,wav,ogg,opus,wma（不含 mp4/m4v）
    fun extOf(name: String): String
    fun titleOf(name: String): String
    fun isCloudAudio(name: String): Boolean
    fun isWebDavAudio(name: String): Boolean
}
```

#### 3.3 HTTP 工厂与 Set-Cookie 归一

```kotlin
// net/HttpClientFactory.kt
package com.tingbook.shared.net
import io.ktor.client.*
import io.ktor.client.engine.*

object HttpClientFactory {
    const val DEFAULT_TIMEOUT_MS = 10_000L
    const val WMA_CONNECT_TIMEOUT_MS = 6_000L   // 沿用原 WmaHeader 专用客户端
    const val WMA_READ_TIMEOUT_MS = 8_000L

    /** 默认 10s/10s/10s，followRedirects=true，expectSuccess=false，禁止 install(HttpCookies) */
    fun create(): HttpClient = create(DEFAULT_TIMEOUT_MS, DEFAULT_TIMEOUT_MS)
    fun create(connectTimeoutMillis: Long, socketTimeoutMillis: Long): HttpClient
}
expect fun platformHttpEngine(
    connectTimeoutMillis: Long,
    readTimeoutMillis: Long,
    writeTimeoutMillis: Long,
    followRedirects: Boolean
): HttpClientEngineFactory<*>

// net/SetCookieParser.kt
object SetCookieParser {
    /** Darwin 引擎可能把多个 Set-Cookie 合并成逗号串；仅按非属性名边界拆分 */
    fun normalize(rawHeaders: List<String>): List<String>
}
```

> **超时注意**：Ktor 公共 `HttpClientEngineConfig` 只有 `connectTimeoutMillis` 与 `socketTimeoutMillis`；**写超时 10s 必须在各平台 actual 的引擎配置中设置**（androidMain/jvmMain OkHttp `writeTimeout(10, SECONDS)`；iosMain Darwin `NSURLSessionConfiguration.timeoutIntervalForRequest` 及 URLRequest 配置）。`WmaHeader` 使用 `create(6_000, 8_000)` 保持原端行为。

#### 3.4 播放凭据与头部规则

```kotlin
// playback/RemoteProfile.kt
package com.tingbook.shared.playback
object RemoteProfile {
    const val WEB_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"
    const val PAN_UA = "pan.baidu.com"
    const val QUARK_CLIENT_UA = "quark-cloud-drive/2.5.20"

    fun ua(source: SourceType): String = when (source) {
        SourceType.BAIDU -> PAN_UA
        SourceType.QUARK -> QUARK_CLIENT_UA
        else -> WEB_UA
    }

    /** 默认参数在每次调用时动态读取 PlatformBridge 注入的 Provider（禁止启动快照） */
    fun headers(
        source: SourceType,
        cookieOverride: String? = null,
        creds: RemoteCredentials = PlatformBridge.credentialsProvider().current()
    ): Map<String, String>
}
```
- `BAIDU`：`Cookie`（override 优先，否则 `creds.baiduCookie`，空则省略）、`Referer: https://pan.baidu.com/`、`Origin: https://pan.baidu.com`、`X-Requested-With: XMLHttpRequest`。
- `QUARK`：`Cookie`（同上，否则 `creds.quarkCookie`）、`Referer: https://pan.quark.cn/`。
- `WEBDAV`：`creds.webDavAuth` 非空时 `Authorization: BasicAuth.encode(user, pass)`，否则空 map。
- 其余：空 map。

#### 3.5 直链探测与 WMA 头

```kotlin
// remote/RemoteLinkProbe.kt
package com.tingbook.shared.remote
object RemoteLinkProbe {
    sealed class Kind(val label: String) {
        object Html : Kind("网页/验证页（鉴权失败）")
        object Json : Kind("接口错误数据")
        object Mp3 : Kind("MP3 音频")
        object Mp4 : Kind("M4A/MP4 音频")
        object Flac : Kind("FLAC 音频")
        object Ogg : Kind("OGG/Opus 音频")
        object Wav : Kind("WAV 音频")
        object Ape : Kind("APE 无损音频（播放器不支持）")
        object Wma : Kind("WMA 音频")
        object Unknown : Kind("未知内容")
        object Failed : Kind("探测失败（网络不可达）")
    }
    data class ProbeResult(
        val kind: Kind, val httpCode: Int, val contentType: String,
        val isRecognizedAudio: Boolean, val headHex: String, val wmaTag: Int = -1
    ) {
        val wmaVariant: String get() = /* 与 Android 原版一致 */
        val playable: Boolean get() = kind in setOf(Kind.Mp3, Kind.Mp4, Kind.Flac, Kind.Ogg, Kind.Wav)
    }
    suspend fun probe(url: String, source: SourceType, cookie: String, uaOverride: String? = null): ProbeResult
}
```
> 命名变更：原 `RemoteLinkProbe.Result` 与 `kotlin.Result` 冲突，commonMain 改名 `ProbeResult`（不改变业务字段）。

```kotlin
// playback/WmaHeader.kt
package com.tingbook.shared.playback
object WmaHeader {
    const val INITIAL_PROBE_BYTES = 64 * 1024
    const val MAX_HEADER_BYTES = 4 * 1024 * 1024
    data class Info(val formatTag: Int, val channels: Int, val sampleRate: Int,
                    val avgBytesPerSec: Int, val blockAlign: Int)
    fun codecNameForTag(tag: Int): String?   // 0x0160 wmav1 / 0x0161 wmav2 / 0x0162 wmapro / 0x0163 wmalossless / 0x000A wmavoice
    fun declaredHeaderSize(data: ByteArray): Long
    fun parse(data: ByteArray): Info?
    suspend fun probeRemote(url: String, headers: Map<String, String>): Info?
    fun probeLocal(path: String): Info?
}
```
- `probeRemote`：**两段式** Range：`bytes=0-65535`；若 `64KB < declaredHeaderSize <= 4MB` 再发 `bytes=0-(declared-1)`，短读不覆盖首段，读完即 `cancel()`；用 `HttpClientFactory.create(6_000, 8_000)`；通过 `PlatformBridge.logPlaybackDiagnostics("WMA探测", ...)` 输出与 Android 原版同格式日志。
- `probeLocal`：`readFilePrefix(path, max)` expect + 同样两段式 + 同格式诊断日志。

#### 3.6 三个网盘源

```kotlin
// remote/BaiduSource.kt
class BaiduSource(
    private val cookie: String,
    @Suppress("UNUSED_PARAMETER") private val onCookieUpdated: ((String) -> Unit)? = null
) : RemoteSource {
    companion object {
        const val WEB_UA = RemoteProfile.WEB_UA
        const val PAN_UA = RemoteProfile.PAN_UA
        const val BASE = "https://pan.baidu.com"
        const val CLIENT_PARAMS = "web=5&origin=dlna"
        val LOGIN_ERRORS = setOf(-3, 110)
    }
    data class BaiduFile(val fsId: String, val path: String, val name: String,
                         val isDir: Boolean, val size: Long)
    val currentCookie: String get() = cookie
    override val sourceType: SourceType = SourceType.BAIDU
    override suspend fun validate(): Result<String>
    suspend fun list(dirPath: String): Result<List<BaiduFile>>
    override suspend fun downloadUrl(fsId: String): Result<String>
    override suspend fun downloadUrls(fsIds: List<String>): Result<ResolveResult>
    override suspend fun scan(root: String, rootName: String): ScanResult
}
```

```kotlin
// remote/WebDavSource.kt
class WebDavSource(private val config: WebDavConfig) : RemoteSource {
    override val sourceType: SourceType = SourceType.WEBDAV
    fun fileUrl(relativePath: String): String
    suspend fun test(): Result<Unit>
    override suspend fun validate(): Result<String> = test().map { "WebDAV" }
    override suspend fun downloadUrl(id: String): Result<String> = Result.success(fileUrl(id))
    override suspend fun downloadUrls(ids: List<String>): Result<ResolveResult> = /* ids -> fileUrl */
    suspend fun scan(): ScanResult
    override suspend fun scan(root: String, rootName: String): ScanResult = scan()
    internal fun parsePropfind(xml: String, baseUrl: String): List<Entry>  // 可见性供测试
    internal data class Entry(val href: String, val name: String, val isDir: Boolean,
                              val path: String, val size: Long)
}
```

```kotlin
// remote/QuarkSource.kt
class QuarkSource(
    initialCookie: String,
    private val onCookieUpdated: ((String) -> Unit)? = null
) : RemoteSource {
    val currentCookie: String get() = cookie
    override val sourceType: SourceType = SourceType.QUARK
    companion object {
        const val WEB_UA = RemoteProfile.WEB_UA
        const val CLIENT_UA = RemoteProfile.QUARK_CLIENT_UA
        const val DESKTOP_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) quark-cloud-drive/2.5.20 Chrome/112.0.5615.165 Safari/537.36"
        val DOWNLOAD_UAS = listOf(CLIENT_UA, DESKTOP_UA, WEB_UA)
        const val BATCH = 5
        const val CODE_SIZE_LIMIT = 23018
        val FID_IN_MESSAGE = Regex("\\[([a-fA-F0-9]{32})\\]")
    }
    data class QFile(val fid: String, val name: String, val isDir: Boolean, val size: Long)
    override suspend fun validate(): Result<String>
    suspend fun list(fid: String = "0"): Result<List<QFile>>
    override suspend fun downloadUrl(fid: String): Result<String>
    override suspend fun downloadUrls(fids: List<String>): Result<ResolveResult>
    override suspend fun scan(root: String, rootName: String): ScanResult
    private data class BatchResult(val urls: Map<String, String>, val ua: String, val cookie: String)
    private class LimitException(val fid: String?, val code: Int, msg: String) : Exception(msg)
}
```

#### 3.7 类关系图

```mermaid
classDiagram
    direction LR
    class RemoteSource {
        <<interface>>
        +SourceType sourceType
        +validate() Result~String~
        +downloadUrl(id) Result~String~
        +downloadUrls(ids) Result~ResolveResult~
        +scan(root, rootName) ScanResult
    }
    class ResolveResult {
        +Map~String,String~ urls
        +Set~String~ limitedFids
        +String reason
        +Map~String,String~ uaByFid
        +Map~String,String~ cookieByFid
    }
    class ScanResult {
        +List~Book~ books
        +Map~String,List~Track~~ tracksByBookId
    }
    class QuarkSource {
        +String currentCookie
        +validate() Result~String~
        +list(fid) Result~List~QFile~~
        +downloadUrls(fids) Result~ResolveResult~
        +scan(root, rootName) ScanResult
        -suspend refreshSignature()
        -suspend requestBatch(batch, ua) BatchResult
        -suspend tryUas(batch, uas) BatchResult
        -BatchResult
        -LimitException
    }
    class BaiduSource {
        +String currentCookie
        +BaiduFile
        +list(dirPath) Result~List~BaiduFile~~
        +downloadUrls(fsIds) Result~ResolveResult~
        +scan(root, rootName) ScanResult
    }
    class WebDavSource {
        +fileUrl(relativePath) String
        +test() Result~Unit~
        +scan() ScanResult
        +parsePropfind(xml, baseUrl) List~Entry~
    }
    class RemoteCredentialsProvider {
        <<interface>>
        +current() RemoteCredentials
        +updateQuarkCookie(cookie)
    }
    class RemoteCredentials {
        +String quarkCookie
        +String baiduCookie
        +WebDavAuth? webDavAuth
    }
    class PlatformBridge {
        <<expect object>>
        +credentialsProvider() RemoteCredentialsProvider
        +logPlaybackDiagnostics(tag, msg)
        +registerCredentialsProvider(p)
        +registerDiagnosticsSink(sink)
    }
    class RemoteProfile {
        <<object>>
        +String WEB_UA
        +String PAN_UA
        +String QUARK_CLIENT_UA
        +ua(source) String
        +headers(source, cookieOverride, creds) Map
    }
    class HttpClientFactory {
        <<object>>
        +create() HttpClient
        +create(connect, socket) HttpClient
    }
    class JsonOpt {
        <<object>>
        +Json json
        +parseObject(text) JsonObject?
        +has(obj, key) bool
        +optString / optInt / optLong / optBoolean
        +compactJsonArray(ids) String
    }
    class UrlCodec {
        <<object>>
        +urlEncodeUtf8(s) String
        +encodePath(path) String
        +decodeHref(href) String
        +resolveHref(base, href) String
    }
    class BasicAuth {
        <<object>>
        +encode(user, pass) String
    }
    class CookieMerge {
        <<object>>
        +absorbSetCookie(current, headers) String
        +stripCookie(cookie, name) String
    }
    class RemoteLinkProbe {
        <<object>>
        +Kind
        +ProbeResult
        +probe(url, source, cookie, uaOverride) ProbeResult
    }
    class WmaHeader {
        <<object>>
        +Info
        +codecNameForTag(tag) String?
        +declaredHeaderSize(data) Long
        +parse(data) Info?
        +probeRemote(url, headers) Info?
        +probeLocal(path) Info?
    }
    class VlcOptions {
        <<object>>
        +libVlcOptions() List~String~
        +libVlcOptionsCandidates() List~List~String~~
        +mediaOptionsForNetwork(ua, referer, cookie) List~String~
        +mediaOptionsForLocal() List~String~
    }

    RemoteSource <|.. QuarkSource
    RemoteSource <|.. BaiduSource
    RemoteSource <|.. WebDavSource
    RemoteSource ..> ResolveResult : returns
    RemoteSource ..> ScanResult : returns
    PlatformBridge ..> RemoteCredentialsProvider : provides
    RemoteCredentialsProvider ..> RemoteCredentials : returns
    RemoteProfile ..> RemoteCredentials : consumes
    RemoteProfile ..> PlatformBridge : dynamic read
    QuarkSource ..> CookieMerge : uses
    QuarkSource ..> JsonOpt : uses
    QuarkSource ..> HttpClientFactory : uses
    QuarkSource ..> RemoteProfile : UA constants
    BaiduSource ..> UrlCodec : uses
    BaiduSource ..> JsonOpt : uses
    BaiduSource ..> HttpClientFactory : uses
    WebDavSource ..> BasicAuth : uses
    WebDavSource ..> UrlCodec : uses
    WebDavSource ..> HttpClientFactory : uses
    RemoteLinkProbe ..> HttpClientFactory : uses
    WmaHeader ..> HttpClientFactory : uses
    WmaHeader ..> PlatformBridge : diagnostics
    VlcOptions <.. RemoteProfile : UA/Cookie snapshot feed
```

---

### 4. Program Call Flow（关键时序）

```mermaid
sequenceDiagram
    autonumber
    participant Host as 宿主(Android/iOS)
    participant PB as PlatformBridge
    participant Q as QuarkSource
    participant HF as HttpClientFactory
    participant API as drive-h.quark.cn
    participant VLC as VlcOptions (唯一媒体选项源)

    Host->>PB: registerCredentialsProvider(provider)<br/>registerDiagnosticsSink(...)
    Host->>Q: downloadUrls(fids)
    loop 每批 chunked(5)
        Q->>HF: create() [expectSuccess=false, 10s, 无 HttpCookies]
        Note over Q: requestCookie = cookie（取链前锁定快照）
        Q->>API: POST /1/clouddrive/file/download<br/>Cookie=requestCookie, UA∈DOWNLOAD_UAS
        API-->>Q: 200 + Set-Cookie(__puus滚动) 或 status!=200
        Q->>Q: CookieMerge.absorbSetCookie → 变化时 onCookieUpdated<br/>BatchResult(urls, ua, requestCookie)
        alt code=23018 且本轮未续签
            Q->>Q: refreshSignature() [最多一次]<br/>stripCookie(cookie,"__puus") 保留 __pus
            Q->>API: GET config/member [CLIENT_UA, 无 __puus]
            API-->>Q: Set-Cookie(__puus)
            Q->>Q: absorbSetCookie → onCookieUpdated
            Q->>Q: tryUas(batch) 重试整批
        end
        alt 仍 23018
            Q->>Q: limited.add(e.fid); note(..., priority=3)<br/>去坏 fid 重试 → 仍失败则逐集隔离
        end
        Q->>Q: absorb(BatchResult) 覆盖 uaByFid / cookieByFid
        Note over Q: reason 仅取批内最高优先级(3>2>1)
    end
    Q-->>Host: ResolveResult(urls, limitedFids, reason, uaByFid, cookieByFid)
    Host->>VLC: mediaOptionsForNetwork(uaByFid[fid], referer, cookieByFid[fid])
    VLC-->>Host: :http-user-agent / :http-referrer / :http-cookies / :http-forward-cookies / :network-caching=1500
```

```mermaid
sequenceDiagram
    autonumber
    participant Host as 宿主
    participant W as WebDavSource
    participant X as xmlutil XmlStreaming
    participant B as BaiduSource
    participant P as RemoteLinkProbe
    participant WH as WmaHeader
    participant PB as PlatformBridge

    Host->>W: scan()
    loop maxDepth=6, visited 去重
        W->>W: PROPFIND + Depth:1 + Authorization: Basic + 空 body
        W->>X: parsePropfind(xml, baseUrl)
        X-->>W: response/href/resourcetype(collection)/getcontentlength<br/>namespaceUri=="DAV:" + localName；拒绝 DOCTYPE
        W->>W: decodeHref 先 "+"→"%2B"，非法 % 跳单条；尾 "/" 判目录<br/>isWebDavAudio（不含 mp4/m4v）；naturalCompare
    end
    W-->>Host: ScanResult（webdav:__root__ 置顶）

    Host->>B: downloadUrls(fsIds)
    B->>B: compactJsonArray(fsIds) → UrlCodec.urlEncodeUtf8
    B->>B: GET /api/filemetas?fsids=...&dlink=1&web=5&origin=dlna<br/>五头含 X-Requested-With
    B->>B: errno∈(-3,110) → reason 不写 limitedFids<br/>主解析 info[]，list[] 兜底；norm() 过滤空/"0"/"null"<br/>精确 key 优先 + 严格顺序下标回退
    B-->>Host: ResolveResult

    Host->>P: probe(url, BAIDU, cookie, uaOverride)
    P->>P: Range bytes=0-4095；BAIDU 强制 UA=pan.baidu.com<br/>魔数优先于 Content-Type；headHex 大写；ASF 遍历取 wmaTag
    P-->>Host: ProbeResult

    Host->>WH: probeRemote / probeLocal
    WH->>WH: 首段 64KB → declaredHeaderSize<br/>若 64KB < size <= 4MB 再取 0-(size-1)
    WH->>PB: logPlaybackDiagnostics("WMA探测", OK/FAIL ...)
    WH-->>Host: Info(formatTag, channels, sampleRate, avgBytesPerSec, blockAlign)
```

---

### 5. 红线逐条落地核对表（工程师实现时逐项打勾）

| # | 红线 | 落地位置与强制要求 |
|---|---|---|
| 1 | Ktor 3 显式 `expectSuccess = false`、10s connect/read/write、`followRedirects = true`、禁 `HttpCookies`、Cookie 原始 `header("Cookie", snapshot)` + 手工 `absorbSetCookie` | `net/HttpClientFactory.kt`、`codec/CookieMerge.kt`、`net/SetCookieParser.kt`；写超时在平台 actual 引擎中设置；Range 读取用 `bodyAsChannel()` 限长并 `cancel()`，不得 `body<ByteArray>()` 拉整文件 |
| 2 | `UrlCodec.urlEncodeUtf8` 与 `BasicAuth.encode` 逐字节等价 | **以 Java `URLEncoder.encode(s, "UTF-8")` 实际行为为准**（主理人 Q1 裁决覆盖、实现已按此落地并经 QA 逐字节验证）：空格→`+`、`*` 不编码、`~`→`%7E`、字母数字与 `-_.` 不编码、其余 UTF-8 大写 `%XX`；Basic 用 ISO-8859-1 + 纯 Kotlin Base64（与 `okhttp3.Credentials.basic` 等价） |
| 3 | `JsonOpt` 复刻 `org.json` opt* | `Json { isLenient=true; ignoreUnknownKeys=true }`；`optString` 取 `JsonPrimitive.content`（数字 fs_id/size 保字面量）；`optInt/optLong` 用 `toIntOrNull()/toLongOrNull()` 回退默认；`optBoolean` 兼容 `"true"`/`"false"`；`has(key)` = `key in obj`；`compactJsonArray` 输出 `[123,456]` 无空格 |
| 4 | 夸克语义零漂移 | UA 三档与 `DOWNLOAD_UAS` 顺序；`absorbSetCookie` 仅变更回调；`refreshSignature()` 剔除 `__puus` 保留 `__pus`，一次 `downloadUrls` 最多一次；取链前锁定 Cookie 快照；`BatchResult.urls/ua/cookie` 经 `absorb()` 覆盖所有成功分支；批量=5、23018、坏 fid 隔离、reason 优先级 3/2/1（批内归属、全局只升不降）；fid 精确匹配优先、仅缺 fid 项且 `data.length()==batch.size && !orderMismatch` 才下标回退；`list()` 200/页 maxPages=100；`scan()` maxDepth=8、`bookId="quark:$fid"` |
| 5 | 百度语义零漂移 | 接口仅 `WEB_UA`、播放仅 `PAN_UA`；`headers()` 五头含 `X-Requested-With: XMLHttpRequest`；`CLIENT_PARAMS="web=5&origin=dlna"`；`LOGIN_ERRORS=(-3,110)` 写 reason 不写 limitedFids；`api/filemetas?fsids=${encode(compactJsonArray)}&dlink=1&web=5&origin=dlna`；主解析 `info[]`，`list[]` 兜底；`norm()` 过滤空/"0"/"null"，精确 key 匹配 + 严格顺序回退，绝不按位置猜集；`fsIdToPath` 只写不读，删除 |
| 6 | WebDAV 语义零漂移 | `Authorization: Basic`（ISO-8859-1）；`PROPFIND` + `Depth` + 空 body；xmlutil 按 `localName` 且 `namespaceUri=="DAV:"`，遇 `DOCTYPE` 直接终止解析（防 XXE/SSRF）；`+` 是文件名字符（先 `replace("+","%2B")` 再 `decodeURLPart(plusIsSpace=false)`）；非法 `%` 仅跳单条；`href` 尾 `/` 判目录；`maxDepth=6`、`webdav:__root__` 置顶；`isWebDavAudio` 不含 mp4/m4v |
| 7 | `RemoteLinkProbe` | Range `bytes=0-4095`；魔数分类优先于 Content-Type；BAIDU **强制覆盖 UA=pan.baidu.com**（即使传 `uaOverride`）；`headHex` 纯 Kotlin 大写十六进制；`parseWmaTag` ASF 对象遍历 + 全头兜底扫描 |
| 8 | `RemoteProfile` | UA 规则 BAIDU→`pan.baidu.com`、QUARK→`quark-cloud-drive/2.5.20`、其余→`WEB_UA`；`headers()` 默认参数每次调用动态读 `PlatformBridge.credentialsProvider().current()`，禁止启动快照；`cookieOverride` 优先于 Provider；androidMain 适配以 `AndroidBridge` 注册钩子实现（禁止静态 import `com.tingbook.app.*`） |
| 9 | `WmaHeader` | ASF GUID / `codecNameForTag` / `parse` / `declaredHeaderSize` / `probeRemote`（64KB；若 64KB<declared≤4MB 再取 0-(declared-1)）/ `probeLocal` 全在 commonMain；`readFilePrefix` 与 `logPlaybackDiagnostics` 走 expect/`PlatformBridge`；专用超时 6s/8s |
| 10 | 凭据/缓存 | `SettingsStore`/`BookCache`/`ListeningProgress`/`DownloadLinkCache`/`PlaybackCredentials` P2 全留 androidMain；仅抽 `RemoteConfig`/`RemoteCredentials`；既有 key `progress_json`、`track_positions_json`、`completed_tracks_json`、`tingbook_playback_credentials`、`book_snapshot.json`（SCHEMA_VERSION=5）与 `DownloadLinkCache` 30min TTL、`baidu:` 前缀必须保持 |
| 11 | iOS 预留 | `ktor-client-darwin` 引擎、`Set-Cookie` 逗号串归一、`NSHTTPCookieStorage` 自动注入屏蔽、全量 MobileVLCKit 复用 `VlcOptions`（详见 §6） |

### 5.1 URL 构造特别注意（Ktor vs OkHttp）

- 已编码的查询参数（如百度 `fsids=${encode(compactJsonArray)}`）**必须以完整 URL 字符串传给 `client.get(urlString)` / `client.post(urlString)`**，禁止再走 `URLBuilder.parameters.append(...)`，否则 `%5B`/`%2C` 会被二次编码。单测中需断言 `request.url.toString()` 与 Android 原拼接值一致。
- `headers()` 中的 Cookie 必须用原始 `header("Cookie", snapshot)` 设置，禁止拼进 `URLBuilder` 或用 `HttpCookies` 插件代管。
- `QuarkSource` 请求体 JSON 应使用 `setBody(JsonOpt.compactJsonArray(batch).let { """{"fids":$it}""" })` + `contentType(ContentType.Application.Json.withParameter("charset", "utf-8"))`，与原端 `JSONObject().put("fids", arr).toString()` 字节等价。

---

## 6. iOS 决策落地约束（只写约束，不含 iOS 工程代码）

### 6.1 iOS 14 ~ iOS 16（TrollStore 支持区间 14.0β2–16.6.1；16.7.x 除 RC 不支持）

1. 新增 `iosArm64` / `iosSimulatorArm64` target 时 `deploymentTarget = 14.0`；`iosMain` 所有 actual 实现与 Ktor Darwin 配置**不得使用 iOS 15+ 独有 API**（如 `URLSession` async/await、`async let`、Swift Concurrency 特性；使用 NSURLSession delegate 回调路径）。
2. MobileVLCKit 选用与 Android `org.videolan.android:libvlc-all:3.6.5` 同代的 **3.6.x**，P5 必须核对其 podspec 的 iOS deployment target ≤ 14.0，且确认编译产物包含 `:http-user-agent` / `:http-referrer` / `:http-cookies` / `:http-forward-cookies` / `:network-caching` 选项支持；不满足则先锁版本再动工程。
3. commonMain 已禁止 `java.*`/`android.*`，新增代码同样必须通过 `iosArm64` 编译检查；`Charsets.ISO_8859_1`、`Regex`、`ByteArray` 均为 Kotlin 公共 API，可安全使用。

### 6.2 全量 MobileVLCKit（不做 AVPlayer 双引擎）

1. **`playback/VlcOptions.kt` 是唯一媒体选项来源**：P1 已验证的三个工厂（`libVlcOptions()`、`libVlcOptionsCandidates()`、`mediaOptionsForNetwork(ua, referer, cookie)`、`mediaOptionsForLocal()`）签名与输出保持锁定，iOS 不得另建选项工厂或绕过该对象直接拼 VLC option 字符串。
2. iOS 播放链路必须从 `ResolveResult.uaByFid` / `cookieByFid` 或 `Track.playUa` / `Track.playCookie` 取「取链瞬间快照」，配合 `RemoteProfile.headers()` 的 Referer，调用 `VlcOptions.mediaOptionsForNetwork`；不得改用当前 Provider 的 Cookie（夸克签名绑定取链瞬间会话）。
3. 全量 VLCKit 带来 WMA/APE/ASF 统一解码能力，因此 `WmaHeader.codecNameForTag` / `WmaHeader.parse` 在 iOS 侧只用于诊断与未来扩展，不应成为播放前置条件；但 `RemoteLinkProbe` 的 `Kind.Wma` / `Kind.Ape` 文案与 `isRecognizedAudio` 语义保持一致。
4. `WebDAV` 的 `Authorization: Basic` 无法通过 `VlcOptions.mediaOptionsForNetwork` 的三个头部字段直接传递，P5 需验证 MobileVLCKit 是否支持 `:http-user` / `:http-password`；若需扩展，只能在 commonMain 的 `VlcOptions` 增加新重载（并补 P1 风格单元测试），不得在 iosMain 另起工厂。

### 6.3 CI pin `macos-15` + Xcode 16.4 + Kotlin 2.2.10

1. P2 阶段仍在 Windows 用 `androidTarget + jvm` 编译与跑 `commonTest`；P5 启用 iOS target 时 CI pin `macos-15` + Xcode 16.4，Kotlin 保持 `2.2.10`（Kotlin/Native 2.2.10 支持 Xcode 16.x，无需为编译 iOS 升级 Kotlin）。
2. `macos-15` 将于 2027-08 弃用；届时再统一评估 Kotlin/Xcode/macOS runner 升级，本阶段不做任何预览版升级。
3. Ktor Darwin 引擎 (`ktor-client-darwin:3.2.3`) 与 xmlutil 0.90.3 的 `iosArm64` 产物需在 Xcode 16.4 下完成一次完整 link 验证。
4. Darwin 引擎注意事项（P5 actual 实现约束）：
   - `response.headers.getAll("Set-Cookie")` 可能将多条合并为逗号串 → 统一经 `SetCookieParser.normalize()` 再交 `CookieMerge.absorbSetCookie()`；
   - `NSURLSessionConfiguration` 必须禁用 `NSHTTPCookieStorage` 自动注入（`httpCookieStorage = null`、`httpShouldSetCookies = false`），避免覆盖手工指定的取链瞬间 Cookie 快照；
   - 全局不安装 `HttpCookies` 插件；
   - 写超时/读超时在 Darwin 引擎配置中显式设定 10s。

---

## Part B：任务分解

### 7. Required Packages（写入 `shared/build.gradle.kts`）

```kotlin
// commonMain.dependencies
implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")          // 沿用；Ktor 3.2.3 传递可能提升至 1.10.1
implementation("io.ktor:ktor-client-core:3.2.3")
implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
implementation("io.github.pdvrieze.xmlutil:core:0.90.3")

// androidMain.dependencies / jvmMain.dependencies（各自一份）
implementation("io.ktor:ktor-client-okhttp:3.2.3")

// commonTest.dependencies
implementation(kotlin("test"))
implementation("io.ktor:ktor-client-mock:3.2.3")
implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")

// P5 启用 iosMain 后追加（本阶段不添加）
// iosMain.dependencies: implementation("io.ktor:ktor-client-darwin:3.2.3")
```

> 不引入 `ktor-client-content-negotiation`、`ktor-client-http-cookies`、`ktor-serialization-kotlinx-json`，原因见 §1.1/§5 红线 1、3。

### 8. Task List（按依赖顺序，5 个批量任务）

#### T01 · 项目基础设施与跨平台原语（P0）
- **Priority**: P0 · **Dependencies**: 无
- **Source Files**（16）:
  - `shared/build.gradle.kts`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/model/RemoteModels.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/domain/NaturalCompare.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/domain/AudioExtensions.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/codec/JsonOpt.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/codec/UrlCodec.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/codec/BasicAuth.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/codec/CookieMerge.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/codec/Hex.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/net/SetCookieParser.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
  - `shared/src/androidMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
  - `shared/src/androidMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`
  - `shared/src/jvmMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
  - `shared/src/jvmMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`
- **实现要点**: 按 §3.2/§3.3 精确签名实现；`HttpClientFactory` 显式 `expectSuccess=false`、`followRedirects=true`、10s connect/read/write（写超时在平台 actual 中设置），禁 `HttpCookies`；`platformHttpEngine` 各平台 actual（OkHttp）；`SetCookieParser.normalize` 兼容 Darwin 逗号合并串；`PlatformBridge` 默认 Provider 返回空凭据、diagnostics 默认 no-op，并提供 `register*` 钩子；`JsonOpt` 严格复刻 opt* 族（含 `has`、`optJSONObject`/`optJSONArray`）与紧凑数组输出；`UrlCodec.urlEncodeUtf8` 按 §5 红线 2 的 Java `URLEncoder.encode(s, "UTF-8")` 实际行为实现（主理人 Q1 裁决覆盖、实现已按此落地并经 QA 逐字节验证）；`naturalCompare` 逐行平移 `LocalSource.kt:18-30`。
- **Android 回归验证点**: `gradle.bat :shared:jvmTest :shared:compileDebugKotlinAndroid :androidApp:compileDebugKotlin` 通过；`P1RulesTest` 14 项全绿；新增原语单测覆盖 `optString` 数字字面量、`"dir":null` 时 `has==true`、`compactJsonArray` 紧凑格式、`urlEncodeUtf8` 空格/`*`/`~`/中文/emoji/孤立代理与 Java 17 `URLEncoder` 逐字节一致（QA 已用 jshell 对全 ASCII + 中文 + emoji + 孤立代理验证通过）、`BasicAuth` 与 OkHttp `Credentials.basic` 样例逐字节一致、`absorbSetCookie` 仅变更时返回新串、`naturalCompare` 第 2 集 < 第 10 集。

#### T02 · 播放凭据规则、直链探测与 WMA 头解析（P0）
- **Priority**: P0 · **Dependencies**: T01
- **Source Files**（7）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/RemoteProfile.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/remote/RemoteLinkProbe.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/playback/WmaHeader.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/platform/PlatformFiles.kt`
  - `shared/src/androidMain/kotlin/com/tingbook/shared/platform/PlatformFiles.kt`
  - `shared/src/jvmMain/kotlin/com/tingbook/shared/platform/PlatformFiles.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P2CodecAndProbeTest.kt`
- **实现要点**: `RemoteProfile` UA 三规则 + `headers` 动态读 Provider（默认参数在调用时求值）+ `cookieOverride` 优先；`RemoteLinkProbe` Range `bytes=0-4095`、魔数优先、BAIDU 强制 `pan.baidu.com`、纯 Kotlin 大写 `headHex`、ASF 对象遍历取 `wmaTag`；`WmaHeader` 纯 Kotlin GUID 常量、`parse`/`declaredHeaderSize`/`codecNameForTag`/两段式 `probeRemote`（6s/8s 客户端，限长读后 cancel）/`probeLocal`（`readFilePrefix` expect），日志经 `PlatformBridge.logPlaybackDiagnostics("WMA探测", ...)` 且文案与 Android 一致。
- **Android 回归验证点**: `RemoteProfile.ua(BAIDU/QUARK/WEBDAV)` 与 `headers()` 三分支逐键对照 Android `RemoteProfile.kt`；Provider 注册新 Cookie 后下一次 `headers()` 立即变化（无启动快照）；`RemoteLinkProbe.probe(..., BAIDU, ..., uaOverride="其他")` 实际 UA 仍为 `pan.baidu.com`；`WmaHeader.parse` 对 WMA1/WMA2/WMA Pro/WMA Lossless 合成样本返回与原端一致的 `Info`；`probeRemote` 两段式请求在 Mock 引擎中断言第二段 `Range: bytes=0-(declared-1)` 且 declared>4MB 不触发第二段。

#### T03 · 统一源接口 + 百度源 + WebDAV 源（P0）
- **Priority**: P0 · **Dependencies**: T01
- **Source Files**（4）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/remote/RemoteSource.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/remote/BaiduSource.kt`
  - `shared/src/commonMain/kotlin/com/tingbook/shared/remote/WebDavSource.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P2BaiduWebDavTest.kt`
- **实现要点**: 定义 `ResolveResult`/`ScanResult`/`RemoteSource`；`BaiduSource` 按 §5 红线 5 实现（五头、encode、errno -3/110、`info[]` 主解析 `list[]` 兜底、`norm()`、精确 key + 严格顺序回退、不写 `fsIdToPath`、`scan` maxDepth=8、`bookId="baidu:<fsId|path>"`）；`WebDavSource` 按 §5 红线 6 实现（Basic、PROPFIND、xmlutil streaming `localName` + `namespaceUri=="DAV:"` + 遇 DOCTYPE 返回空、`decodeHref` 保 `+`、非法 % 跳单条、尾 `/` 判目录、`maxDepth=6`、`webdav:__root__` 置顶、`isWebDavAudio` 不含 mp4/m4v）；章节排序统一走 `naturalCompare`。
- **Android 回归验证点**: 与 Android 原 `BaiduSource.kt`/`WebDavSource.kt` 对照：`validate` 文案、`list` 200/页 maxPages=100、`downloadUrls` 的 `fsids` URL 编码结果、`errno=-3/110` 仅写 `reason`、响应项乱序/重复 key 不串集；WebDAV `test()` 401/404/2xx 文案、`+` 文件名保留、非法 `%ZZ` 仅跳该条、XXE DOCTYPE 被拒绝、`+` 与 `mp4/m4v` 过滤差异。

#### T04 · 夸克源（P0）
- **Priority**: P0 · **Dependencies**: T01, T03
- **Source Files**（3）:
  - `shared/src/commonMain/kotlin/com/tingbook/shared/remote/QuarkSource.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P2QuarkRulesTest.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P2QuarkHttpMockTest.kt`
- **实现要点**: 按 §5 红线 4 完整平移；所有 OkHttp 同步调用改 `suspend` + Ktor `expectSuccess=false`；`absorbSetCookie` 仅变化时回调 `onCookieUpdated`；`refreshSignature()` 3 候选 URL、剔除 `__puus` 保留 `__pus`、一次 `downloadUrls` 最多触发一次；取链前锁定 `requestCookie` 并随 `BatchResult` 经 `absorb()` 写入 `uaByFid`/`cookieByFid` 覆盖所有成功分支；`LimitException` 从 message 提取 32 位 hex fid；reason 批内优先级 3/2/1 且全局只升不降；`list` 200/页 maxPages=100；`scan` maxDepth=8、`bookId="quark:$fid"`、`isCloudAudio` 含 mp4/m4v、`naturalCompare` 排序。
- **Android 回归验证点**: 逐条对照 Android `QuarkSource.kt`：`DOWNLOAD_UAS` 顺序、404→"接口地址失效，请更新 App"、23018 续签+坏 fid 隔离、理由优先级不被后批通用错误覆盖、Cookie 快照在 `__puus` 滚动后仍为请求前值、`uaByFid`/`cookieByFid` 在整批/续签/去坏 fid/逐集隔离四条分支均非空、未知/重复 fid 不进下标回退桶、`"dir": null` 时 `isDir` 判定与 `o.has("dir")` 一致。

#### T05 · Android 薄适配门面与全量契约回归（P1）
- **Priority**: P1 · **Dependencies**: T02, T03, T04
- **Source Files**（3）:
  - `shared/src/androidMain/kotlin/com/tingbook/shared/android/AndroidBridge.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P2RegressionFixtures.kt`
  - `shared/src/commonTest/kotlin/com/tingbook/shared/P2IntegrationTest.kt`
- **实现要点**: `AndroidBridge` 提供 `bindHost(...)` 门面：接收宿主传入的 `() -> RemoteCredentials`、`onQuarkCookieUpdated: (String) -> Unit`、`(String, String) -> Unit`，内部注册到 `PlatformBridge`（**不 import `com.tingbook.app.*`，P2 不被调用、不改 `F:/tingbook-android`**；未来 P3/P4 由宿主 App 调用一次即可对齐原 `AppState` + `PlaybackCredentials` 镜像）；`P2RegressionFixtures` 提供夸克/百度响应 JSON 与 WebDAV PROPFIND XML 夹具（`d:`/`D:`/`ns0:`/无前缀、DOCTYPE 攻击样本、`+` 文件名、非法 `%`）；`P2IntegrationTest` 统一验证 `RemoteSource` 契约、`ResolveResult` 归一、`VlcOptions.mediaOptionsForNetwork` 与 `ResolveResult` 快照串联。
- **Android 回归验证点**: 执行 `F:/gradle/gradle-8.11.1/bin/gradle.bat :shared:jvmTest :shared:compileDebugKotlinAndroid :androidApp:compileDebugKotlin` BUILD SUCCESSFUL；P1 14 项 + P2 新增全部测试全绿；`F:/tingbook-android` 工作区零改动（不新增/修改/删除任何文件）；§5 红线 1–11 核对表逐项通过。

### 9. Task Dependency Graph

```mermaid
graph LR
  T01["T01 基础设施与跨平台原语<br/>build.gradle + codec + net + platform"] --> T02["T02 RemoteProfile / RemoteLinkProbe / WmaHeader"]
  T01 --> T03["T03 RemoteSource / BaiduSource / WebDavSource"]
  T01 --> T04["T04 QuarkSource"]
  T03 --> T04
  T02 --> T05["T05 AndroidBridge 门面 + 全量契约回归"]
  T03 --> T05
  T04 --> T05
```
> T02 与 T03 在 T01 完成后可并行；T04 需等 T03 的 `RemoteSource`/`ResolveResult` 契约定稿。

---

### 10. Shared Knowledge（跨任务统一约定）

1. **网络统一**：Ktor `3.2.3`，`expectSuccess = false`（务必显式写，Ktor 默认 true 会吞掉 401/403/404 的自定义解析）；connect/read/write 10s（`WmaHeader` 专用 6s/8s）；`followRedirects = true`；**全局禁止 `HttpCookies`**；Cookie 永远原始 `header("Cookie", snapshot)` + 手工 `absorbSetCookie`。
2. **编码统一**：`UrlCodec.urlEncodeUtf8` 以 **Java `URLEncoder.encode(s, "UTF-8")` 实际行为**为准（主理人 Q1 裁决覆盖、实现已按此落地并经 QA 逐字节验证）：空格→`+`、`*` 不编码、`~`→`%7E`、字母数字与 `-_.` 不编码、其余 UTF-8 大写 `%XX`；孤立代理按 Java UTF-8 编码替换为 `?`→`%3F`；`BasicAuth` = ISO-8859-1 + Base64；`Hex.toUpperHex` = 两位大写十六进制；WebDAV `encodePath` 在逐段编码后 `.replace("+", "%20")`。
3. **JSON 统一**：仅 `JsonOpt` 使用 `Json { isLenient = true; ignoreUnknownKeys = true }`；`has(key)` 按 key 存在判定而非值非空；`optString` 对数字取字面量；数组输出紧凑无空格；不引入 `ContentNegotiation`。
4. **错误与返回统一**：所有 API 返回 `kotlin.Result<T>`；错误文案与 Android 原版逐字一致（含"登录已失效，请重新登录百度网盘"、"接口地址失效，请更新 App"、"夸克下载签名未生效(code=23018)"等）；`limitedFids` 仅表达夸克 23018 语义，百度鉴权失败只写 `reason`。
5. **凭据动态性**：`RemoteProfile.headers()` 的默认参数在每次调用时读取 `PlatformBridge.credentialsProvider().current()`；夸克取链/播放必须使用 `cookieByFid`/`uaByFid` 快照，不得用 Provider 当前值覆盖。
6. **时间统一**：commonMain 一律用 `com.tingbook.shared.platform.currentTimeMillis()`，禁止 `java.util.Date`/`SimpleDateFormat`。
7. **目录/ID 规则沿用 P1**：`bookId`/`Track.id` 生成规则不变，`group`/`shortTitle` 不参与 id 与进度 key；`BookTitle.build`、`CoverMatcher.pick`、`UNGROUPED_GROUP` 直接复用。
8. **存储 key 保持**：`progress_json`、`track_positions_json`、`completed_tracks_json`、`tingbook_playback_credentials`、`book_snapshot.json`（SCHEMA_VERSION=5）与 `DownloadLinkCache` 30min TTL、`baidu:` 前缀在 P2 期间全部留 androidMain，不改 key 与结构。
9. **工程隔离**：`shared` 任何源集禁止 `import com.tingbook.app.*`；宿主适配通过 `PlatformBridge.registerCredentialsProvider` / `registerDiagnosticsSink` 注入；所有测试只写 `F:/tingbook-kmp`。
10. **Range 读取**：`RemoteLinkProbe` 与 `WmaHeader.probeRemote` 必须用 `bodyAsChannel()` 读满即 `cancel()`，防止服务端忽略 Range 导致整文件下载。

### 11. Anything UNCLEAR（需主理人/老大确认）

| # | 待明确事项 | 本设计默认假设 |
|---|---|---|
| Q1 | `UrlCodec.urlEncodeUtf8` 应按任务书逐字节规则还是 Java `URLEncoder.encode(s,"UTF-8")` 实际行为为准？ | **已裁决**：以 Java `URLEncoder.encode(s,"UTF-8")` 实际行为为准（空格→`+`、`*` 不编码、`~`→`%7E`、字母数字与 `-_.` 不编码、其余 UTF-8 大写 `%XX`）。主理人 Q1 裁决覆盖原设计假设；工程师已按此落地，QA 用 jshell 对照 Java 17 `URLEncoder` 对全 ASCII + 中文 + emoji + 孤立代理逐字节验证一致（见 §5 红线 2、§10 编码统一） |
| Q2 | `F:/tingbook-kmp` 严禁触碰 `F:/tingbook-android`，故 `shared/androidMain` 无法静态引用 `AppState`/`PlaybackCredentials`/`PlaybackDiagnostics`；确认用 `PlatformBridge` 注入门面替代？ | **采用注入门面**（§3.1/§3.4），P2 androidMain 用空默认实现保证独立编译；未来 P3/P4 宿主 App 在启动时调用 `AndroidBridge.bindHost(...)` 一行接线；设计文档给出接线语义但 P2 不改老工程 |
| Q3 | Ktor 3.2.3 传递依赖可能将 `kotlinx-coroutines-core` 从 1.9.0 提升到 1.10.1，是否允许显式对齐到 1.10.1？ | 保留 `1.9.0` 声明，Gradle 解析到 1.10.1 时接受；若要求严格锁定再加 `resolutionStrategy` |
| Q4 | `WmaHeader.probeRemote` 超时沿用原端 6s/8s 还是统一 10s？ | **保留 6s/8s 专用客户端**（`HttpClientFactory.create(6_000, 8_000)`），避免 23018/重登场景行为回归 |
| Q5 | iOS MobileVLCKit 具体 3.6.x 版本是否满足 iOS 14 deployment target 且支持 `:http-cookies`，以及 WebDAV Basic Auth 在 VLCKit 下的注入方式？ | P5 真机/CI 验证项；本阶段只锁定 `VlcOptions` 为唯一选项来源，必要时在 commonMain 增重载，不在 iosMain 分叉 |
| Q6 | 构建机/CI 能否访问 Maven Central 拉取 Ktor 3.2.3、serialization 1.8.1、xmlutil 0.90.3？ | 默认可访问；若离线需提前缓存三套制品及其 KMP 变体，否则 T01 首次解析会失败 |

---

### 12. 未来宿主接线契约（仅示意，P2 不写入任何代码、不改 `F:/tingbook-android`）

```
启动阶段（P3/P4 由宿主 App 调用一次）：
  AndroidBridge.bindHost(
      credentials = { RemoteCredentials(AppState.quarkCookie, AppState.baiduCookie,
                                        AppState.webDavAuth?.let { WebDavAuth(it.first, it.second) }) },
      onQuarkCookieUpdated = { PlaybackCredentials.updateQuarkCookie(context, it) },
      diagnostics = { tag, msg -> PlaybackDiagnostics.log(tag, msg) }
  )
效果：RemoteProfile.headers() 每次请求动态读 AppState/mirror → 与现状零差异；
      QuarkSource 仅在 __puus 实际变化时回调 updateQuarkCookie → 与现状零差异。
```
