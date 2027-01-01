# 听书 App KMP 重构 · P5 增量架构设计与有序任务分解

> 作者：高见远（架构师） · 工程：`F:/tingbook-kmp` · 阶段：P5（iOS 工程与 GitHub 云端出包链路）
> 硬约束：**只写本设计文档，不改任何业务代码**；`F:/tingbook-android` 继续零改动；P0–P4 生产代码仅允许改 `shared/build.gradle.kts` + `gradle.properties`（+ 补齐缺失的 Gradle Wrapper）。本机 Windows，**iOS target / iosApp 只能靠 GitHub Actions macOS runner 编译验证**。
> 契约基线：`docs/p2-architecture.md` §3/§5/§6/§10、`docs/p3-architecture.md` §3/§5/§6/§10、`docs/p4-architecture.md` §3/§5/§6/§10。

---

## 0. 范围、基线与老大决策

### 0.1 P0–P4 已验证基线（本机不得受影响）

- Kotlin `2.2.10` / AGP `8.7.3` / Gradle `8.11.1`；`shared` 当前仅 `androidTarget` + `jvm`；**154/154 测试全绿**。
- P1：`ResumeRules`/`SkipRules`/`VlcOptions`/`PlatformClock`。
- P2：Ktor `3.2.3` + `kotlinx-serialization-json:1.8.1` + `xmlutil:0.90.3`；`codec/*`、`remote/*`、`playback/{RemoteProfile,WmaHeader}`、`expect object PlatformBridge`（P2 4 成员）、`expect fun platformHttpEngine`、`codec/SetCookieParser`、`PlatformFiles`。
- P3：`KeyValueStore`/`FileGateway`/`InMemoryStorage`、`PlatformBridge(+6 存储成员)`、`storage/*` 8 文件。
- P4：`playback/decision/*` 纯状态机 + `EngineSink` + `PlaybackCoordinator` + `SharedPlaybackServices`。

### 0.2 老大决策与账号事实

| 项 | 决策/事实 |
|---|---|
| iOS 版本 | **iOS 14 ~ iOS 16**（TrollStore 支持 14.0β2–16.6.1、16.7 RC、17.0；16.7.x 除 RC 与 17.0.1+ 不支持） |
| 播放内核 | **全量 MobileVLCKit**（不做 AVPlayer 双引擎）；`VlcOptions` 为唯一媒体选项来源 |
| CI 工具链 | `macos-15` + `DEVELOPER_DIR=/Applications/Xcode_16.4.app/Contents/Developer` + **Kotlin 2.2.10 不动** |
| 安装方式 | TrollStore（巨魔）安装，不关心 7 天期限；默认保持沙盒，不申请 `platform-application` |
| GitHub 账号 | `kiki19971014-arch`，当前 0 仓库；公开仓库标准 macOS runner 免费不限量；私有仓库 GitHub Free 每月 $12 额度，macOS $0.062/分钟 ≈ **193 分钟/月** |

### 0.3 调研关键结论（设计输入）

1. Kotlin 2.2.10 首个支持 Xcode 26 的是 2.2.21；`macos-latest` 已切 `macos-26`（Xcode 26.4.1）→ 必须锁 `macos-15` + Xcode 16.4；`macos-15` 于 **2027-08-02 弃用、2027-11-29 下线**，留后续统一升级路径。
2. Swift Export 暂不启用，使用默认 ObjC 互操作；顶层函数与 `Long`/`List`/`Map`/`sealed` 映射需避坑，建议 `@ObjCName`，`Flow`/`suspend` 用回调桥接（不引入 KMP-NativeCoroutines）。
3. iOS 无前台 Service，暂停后进程易挂起；进度必须在每次 tick/暂停/切集同步落盘（P3 `ProgressStore` 由 P4 `PlaybackCoordinator` 自动执行）；TrollStore 不能 spawn launch daemon。
4. WKWebView 的 `WKHTTPCookieStore` 与 URLSession/`HTTPCookieStorage` 不共享；`setCookiePolicy(.all)` 仅 iOS 17+，14–16 禁用；`__puus` 跨站域下发，须 Observer + 延迟重试 + 手动按钮兜底。
5. 本地文件夹用 `UIDocumentPickerViewController` + security-scoped bookmarkData（`.withSecurityScope`），重启 resolve + `startAccessingSecurityScopedResource()`。
6. **`F:/tingbook-kmp` 目前缺失 `gradlew` / `gradlew.bat` / `gradle/wrapper/gradle-wrapper.jar`**（仅有 `gradle-wrapper.properties`）→ P5 T01 必须先用本机 `F:/gradle/gradle-8.11.1/bin/gradle.bat wrapper` 补齐，否则 CI 的 `./gradlew` 直接失败。

---

## Part A：增量架构

### 1. Implementation Approach（难点与选型）

#### 1.1 核心难点

1. **Windows 本机零影响 vs macOS 编译 iOS**：用 `gradle.properties` 开关 `tingbook.iosEnabled=false`（默认关闭），`shared/build.gradle.kts` 仅在 `true` 时声明 `iosArm64()`/`iosSimulatorArm64()` 与 `iosMain.dependencies`。本机 Windows 恒跑 `androidTarget + jvm` 与 154 项测试；CI 通过 `-Ptingbook.iosEnabled=true` 打开。Kotlin Gradle Plugin 2.2.10 `providers.gradleProperty` 支持 `-P` 覆盖 `gradle.properties`。
2. **`shared/iosMain` 完整落地 4 个 expect + 平台注册**：现有 commonMain 的 expect 恰好 4 处（`currentTimeMillis`、`PlatformBridge`、`readFilePrefix`、`platformHttpEngine`），逐一给 iOS actual；另加 `DarwinKeyValueStore`、`SandboxFileGateway`、`SwiftBridges` 三个非 expect 类完成存储注册与 Swift 互操作。`SetCookieParser` 已在 commonMain，Darwin 逗号合并兼容无需新 expect。
3. **ObjC 互操作纪律**：Kotlin `Long`→Swift `Int64`、`List`/`Map`→`NSArray`/`NSDictionary`、顶层 expect 函数不导出到 ObjC、`Flow`/`suspend` 不直接可用 → `iosMain/bridge/SwiftBridges.kt` 提供 `@ObjCName` 同步门面（注册平台、构造 `PlaybackCoordinator`、提供 `CoroutineScope`、把 `SettingsStore` 的 Flow 转成回调），Swift 只调用这些同步入口。
4. **P4 状态机直连单引擎**：Swift 侧 `VlcKitEngineSink` 实现 Kotlin `EngineSink` 协议（ObjC protocol），把命令翻译为 `VLCMediaPlayer`/`VLCMedia` 操作；回调统一在主线程泵入 `PlaybackCoordinator.onEvent`（同步方法，无 suspend 桥接），所有媒体选项仅来自 `VlcOptions`。
5. **云端 unsigned IPA + TrollStore 伪签**：CI 用 `CODE_SIGNING_ALLOWED=NO ... archive` 产出无签名 `.app`，保留 `Payload/iosApp.app/Frameworks` 内嵌框架，**遍历 Payload 内全部 Mach-O** 先 `codesign --remove-signature` 再 `ldid -S`（空 entitlements，保持沙盒），最后 zip 成 IPA 并 `upload-artifact@v4`。
6. **CI 分钟数预算**：私有仓库仅 ~193 分钟/月 → 触发策略以 `workflow_dispatch` 为主、`push` 加路径过滤 + `concurrency` 取消在跑任务 + 缓存 Gradle/CocoaPods/DerivedData；公开仓库免费不限量可放开 `push`。

#### 1.2 依赖与包清单

| 位置 | 依赖 | 版本 | 说明 |
|---|---|---|---|
| `shared/build.gradle.kts`（仅 `iosEnabled=true` 时 `iosMain.dependencies`） | `io.ktor:ktor-client-darwin` | `3.2.3` | 与 P2 `ktor-client-core:3.2.3` 严格同版本 |
| `iosApp/Podfile` | `MobileVLCKit` | `~> 3.6.0` | 预编译 XCFramework ~200MB，LGPLv2.1+；`IPHONEOS_DEPLOYMENT_TARGET=14.0` |
| 其余 | 无新增 Kotlin/Java 依赖 | — | 复用 P1–P4 全部依赖；Swift 侧仅 Apple 系统框架（SwiftUI/AVFoundation/MediaPlayer/WebKit/UniformTypeIdentifiers/Security） |

> **不引入**：CocoaPods/SPM 发布 `TingBookShared`、Swift Export、KMP-NativeCoroutines、XcodeGen。

#### 1.3 模块与包结构图

```mermaid
graph TB
  subgraph KMP["F:/tingbook-kmp"]
    subgraph SHARED[":shared"]
      CM["commonMain (P1–P4 不动)<br/>expect ×4 + PlatformBridge + 全部业务"]
      IM["iosMain (P5 新, 仅 iosEnabled=true)<br/>platform/PlatformClock.kt (actual)<br/>platform/PlatformFiles.kt (actual)<br/>platform/PlatformBridge.kt (actual)<br/>platform/DarwinKeyValueStore.kt<br/>platform/SandboxFileGateway.kt<br/>net/HttpClientFactory.kt (Darwin actual)<br/>bridge/SwiftBridges.kt (@ObjCName 门面)"]
      AM["androidMain / jvmMain (不动)"]
      CM --> IM
      CM --> AM
    end
    subgraph IOSAPP["iosApp/ (SwiftUI + CocoaPods)"]
      BOOT["Bootstrap/<br/>DarwinBootstrap · KeychainStore"]
      PLAY["Playback/<br/>VlcKitEngineSink · AudioSessionManager · NowPlayingController"]
      SRC["Sources/<br/>CookieExtractor · QuarkLoginView · BaiduLoginView · LocalFolderPicker"]
      UI["UI/<br/>LibraryView · FolderBrowserView · PlayerView · SettingsView"]
      BR["Bridge/<br/>SharedBridging · SettingsObserveBridge"]
      CFG["Podfile (MobileVLCKit ~> 3.6.0)<br/>Info.plist (UIBackgroundModes=[audio])<br/>iosApp.xcodeproj (直接链接 XCFramework)"]
    end
    subgraph CI[".github/workflows"]
      WF["ios-ipa.yml (macos-15 + Xcode 16.4)"]
      SC["iosApp/Scripts/<br/>build_xcframework.sh · fake_sign.sh"]
    end
    IM -.TingBookShared.xcframework.-> BOOT
    IM -.EngineSink / PlaybackCoordinator / VlcOptions.-> PLAY
    IM -.SettingsStore / ProgressStore / PlatformBridge.-> BR
    BOOT --> UI
    PLAY --> UI
    SRC --> UI
    WF --> SC
    WF -.生成 XCFramework.-> SHARED
    WF -.pod install + xcodebuild archive + ldid -S.-> IOSAPP
    WF -.upload-artifact@v4 TingBook.ipa.-> ART["GitHub Actions Artifact (14天)"]
  end
  LEGACY["F:/tingbook-android (零改动)"] -.禁止任何依赖.-> KMP
```

### 2. File List（相对 `F:/tingbook-kmp`）

**修改（2）**
- `gradle.properties`（新增 `tingbook.iosEnabled=false`）
- `shared/build.gradle.kts`（条件声明 iOS target + `iosMain` Darwin 依赖）

**新增 · 构建基础设施（3）**
- `gradlew`
- `gradlew.bat`
- `gradle/wrapper/gradle-wrapper.jar`

**新增 · shared/iosMain（7）**
- `shared/src/iosMain/kotlin/com/tingbook/shared/platform/PlatformClock.kt`
- `shared/src/iosMain/kotlin/com/tingbook/shared/platform/PlatformFiles.kt`
- `shared/src/iosMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
- `shared/src/iosMain/kotlin/com/tingbook/shared/platform/DarwinKeyValueStore.kt`
- `shared/src/iosMain/kotlin/com/tingbook/shared/platform/SandboxFileGateway.kt`
- `shared/src/iosMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`
- `shared/src/iosMain/kotlin/com/tingbook/shared/bridge/SwiftBridges.kt`

**新增 · iosApp 工程与代码（19）**
- `iosApp/Podfile`
- `iosApp/iosApp.xcodeproj/project.pbxproj`
- `iosApp/iosApp/Info.plist`
- `iosApp/iosApp/iosAppApp.swift`
- `iosApp/iosApp/Bootstrap/DarwinBootstrap.swift`
- `iosApp/iosApp/Bootstrap/KeychainStore.swift`
- `iosApp/iosApp/Playback/VlcKitEngineSink.swift`
- `iosApp/iosApp/Playback/AudioSessionManager.swift`
- `iosApp/iosApp/Playback/NowPlayingController.swift`
- `iosApp/iosApp/Sources/CookieExtractor.swift`
- `iosApp/iosApp/Sources/QuarkLoginView.swift`
- `iosApp/iosApp/Sources/BaiduLoginView.swift`
- `iosApp/iosApp/Sources/LocalFolderPicker.swift`
- `iosApp/iosApp/UI/LibraryView.swift`
- `iosApp/iosApp/UI/FolderBrowserView.swift`
- `iosApp/iosApp/UI/PlayerView.swift`
- `iosApp/iosApp/UI/SettingsView.swift`
- `iosApp/iosApp/Bridge/SharedBridging.swift`
- `iosApp/iosApp/Bridge/SettingsObserveBridge.swift`

**新增 · CI 与脚本（3）**
- `.github/workflows/ios-ipa.yml`
- `iosApp/Scripts/build_xcframework.sh`
- `iosApp/Scripts/fake_sign.sh`

---

### 3. shared/iosMain expect/actual 清单与精确签名

#### 3.1 四个既有 expect 的 iOS actual

| expect 声明（commonMain） | iosMain actual 文件 | 实现要点与 iOS 14 约束 |
|---|---|---|
| `expect fun currentTimeMillis(): Long` | `platform/PlatformClock.kt` | `(NSDate().timeIntervalSince1970 * 1000.0).toLong()`；Foundation iOS 2+ |
| `expect object PlatformBridge { 10 成员 }` | `platform/PlatformBridge.kt` | P2 4 成员（凭据 Provider + 诊断 sink，锁同步）+ P3 6 成员（按 name 注册/读取 `KeyValueStore`、`FileGateway`；未注册回退 `InMemoryKeyValueStore(name)`/`InMemoryFileGateway`）；默认凭据与诊断均 no-op，由 `DarwinBootstrap` 注册真实实现 |
| `expect fun readFilePrefix(path: String, maxBytes: Int): ByteArray` | `platform/PlatformFiles.kt` | `FileHandle(forReadingAtPath: path)` → `readData(ofLength: maxBytes)` → `toByteArray()`，`defer { try? handle.close() }`；仅 `WmaHeader.probeLocal` 使用 |
| `expect fun platformHttpEngine(connectTimeoutMillis, readTimeoutMillis, writeTimeoutMillis, followRedirects): HttpClientEngineFactory<*>` | `net/HttpClientFactory.kt` | `Darwin.config { ... }` + `NSURLSessionConfiguration.default`：`httpCookieStorage = null`、`httpShouldSetCookies = false`、`urlCache = null`、读/写超时 `max(read, write)/1000.0`；**禁 `HttpCookies` 插件**（commonMain 已禁）；`expectSuccess=false` 与 `followRedirects=true` 由 commonMain `HttpClientFactory.create()` 统一保证；Darwin `headerValues("Set-Cookie")` 逗号合并串统一经 commonMain `SetCookieParser.normalize()` 再交 `CookieMerge.absorbSetCookie()` |

> 实现注意：Ktor 3.2.3 Darwin 引擎自定义 `NSURLSessionConfiguration` 的具体 API 名称（`DarwinClientConfig` 的 session 配置入口）须在首次 macOS CI 构建时按 3.2.3 头文件核对；无论 API 名称如何，上述四条运行时约束不可放宽。

#### 3.2 新增 iosMain 平台实现

```kotlin
// platform/DarwinKeyValueStore.kt
/** NSUserDefaults.standard + "$name:" 键前缀隔离 namespace（iOS 无历史 Android 数据） */
class DarwinKeyValueStore(override val name: String) : KeyValueStore {
    // get*/put*/remove/contains/allKeys 均经 NSUserDefaults.standard
    // commit=true → synchronize()；commit=false → 仅内存写入（由系统合并落盘）
    // observe() → callbackFlow + NotificationCenter.default.addObserver(
    //     forName: NSUserDefaults.didChangeNotification, object: nil, queue: nil) { trySend(Unit) }
    //            + awaitClose { NotificationCenter.default.removeObserver(observer) }
}

// platform/SandboxFileGateway.kt
/** Application Support/tingbook/ 下相对文件名，拒绝 "/" 与 ".." */
class SandboxFileGateway : FileGateway {
    // exists / readText / writeText / delete；目录不存在时 createDirectory(at:withIntermediateDirectories:true)
}

// bridge/SwiftBridges.kt —— 默认 ObjC 互操作门面（Swift Export 不启用）
@ObjCName("DarwinPlatformRegistration")
object DarwinPlatformRegistration {
    fun register()                              // 注册 6 个 KeyValueStore + SandboxFileGateway
    fun createMainScope(): CoroutineScope       // Dispatchers.Main + SupervisorJob
    fun createPlaybackCoordinator(sink: EngineSink): PlaybackCoordinator
    fun makeRemoteCredentials(
        quarkCookie: String, baiduCookie: String,
        webDavUser: String, webDavPass: String
    ): RemoteCredentials
    fun observeSettingsFlows(callback: SettingsSnapshotCallback): CancelHandle
}
fun interface SettingsSnapshotCallback {
    fun invoke(themeMode: String, colorPalette: String, audioFocus: Boolean,
               introEnabled: Boolean, introSeconds: Int,
               outroEnabled: Boolean, outroSeconds: Int, durationPrefetchOnWifi: Boolean)
}
class CancelHandle { fun cancel() }
```
- 6 个注册 namespace（与 P3 §4.1 逐字一致）：`tingbook_settings`、`tingbook_progress`、`tingbook_book_skip`、`tingbook_book_speed`、`quark_download_links`、`tingbook_playback_credentials`。
- `DarwinBootstrap` 同时注册 `RemoteCredentialsProvider`：每次 `current()` 从 Keychain/P3 `PlaybackCredentials.load()` 动态读，绝不启动快照；`updateQuarkCookie(cookie)` 写 Keychain + 镜像。

#### 3.3 Gradle 开关设计（Windows 零影响）

```kotlin
// gradle.properties
tingbook.iosEnabled=false

// shared/build.gradle.kts
val iosEnabled: Boolean = providers.gradleProperty("tingbook.iosEnabled")
    .orElse("false").map { it.equals("true", ignoreCase = true) }.get()

kotlin {
    androidTarget { compilerOptions { jvmTarget.set(JvmTarget.JVM_17) } }
    jvm()
    if (iosEnabled) {
        iosArm64()
        iosSimulatorArm64()
    }
    sourceSets {
        commonMain.dependencies { /* P2 既有，不动 */ }
        androidMain.dependencies { /* 不动 */ }
        jvmMain.dependencies { /* 不动 */ }
        if (iosEnabled) {
            iosMain.dependencies { implementation("io.ktor:ktor-client-darwin:3.2.3") }
        }
        commonTest.dependencies { /* 不动 */ }
    }
}
```
- 本机 Windows：`./gradlew`（或本地 `gradle.bat`）默认 `false`，配置阶段完全不加载 Darwin 引擎与 iOS native 工具链 ⇒ **154/154 测试与 P0–P4 编译不变**。
- macOS CI：`-Ptingbook.iosEnabled=true` 覆盖 `gradle.properties`，启用 `iosArm64`/`iosSimulatorArm64` 与 `iosMain`。
- Gradle Wrapper：用本机 `F:/gradle/gradle-8.11.1/bin/gradle.bat wrapper --gradle-version 8.11.1 --distribution-type bin` 生成 `gradlew`、`gradlew.bat`、`gradle/wrapper/gradle-wrapper.jar`（`gradle-wrapper.properties` 已存在），提交到仓库供 CI 使用。

---

### 4. iosApp SwiftUI 工程结构与 P4 对接契约

```
iosApp/
├── Podfile                            # platform :ios, '14.0'; pod 'MobileVLCKit', '~> 3.6.0'
├── iosApp.xcodeproj/project.pbxproj   # 直接链接 ../shared/build/xcframeworks/TingBookShared.xcframework
├── iosApp/
│   ├── Info.plist                     # UIBackgroundModes=[audio], UIFileSharingEnabled, LSSupportsOpeningDocumentsInPlace
│   ├── iosAppApp.swift                # @main：DarwinBootstrap.register() → 恢复凭据 → 构造协调器
│   ├── Bootstrap/{DarwinBootstrap,KeychainStore}.swift
│   ├── Playback/{VlcKitEngineSink,AudioSessionManager,NowPlayingController}.swift
│   ├── Sources/{CookieExtractor,QuarkLoginView,BaiduLoginView,LocalFolderPicker}.swift
│   ├── UI/{LibraryView,FolderBrowserView,PlayerView,SettingsView}.swift
│   └── Bridge/{SharedBridging,SettingsObserveBridge}.swift
└── Scripts/{build_xcframework,fake_sign}.sh
```

#### 4.1 VlcKitEngineSink ↔ P4 `PlaybackCoordinator` 契约

```swift
final class VlcKitEngineSink: NSObject, EngineSink {
    private let player = VLCMediaPlayer()          // 全量 MobileVLCKit，唯一引擎（无 AVPlayer）
    private var tracks: [Track] = []
    private var currentIndex: Int = 0
    weak var coordinator: PlaybackCoordinator?     // 主线程泵入事件

    func loadPlaylist(_ command: PlaybackCommandLoadPlaylist)
    func seekTo(_ command: PlaybackCommandSeekTo)
    func replaceItems(_ command: PlaybackCommandReplaceItems)
    func pause(_ reason: PlaybackCommandPauseReason)
    func play()
    func setSpeed(_ speed: Float)
    func setAudioFocus(_ enabled: Bool)
    func clearError()
    func onError(_ message: String)
}
```
- **唯一媒体选项来源**：构造 `VLCMedia` 时只允许调用 P1 `VlcOptions.libVlcOptions()` / `mediaOptionsForLocal()` / `mediaOptionsForNetwork(ua, referer, cookie)`；Swift **不得**自行拼 `:http-*` 字符串。
  - `ua` 优先取 `Track.playUa`（即 `ResolveResult.uaByFid` 快照），为空则 `RemoteProfile.ua(source)`；
  - `referer` 取 `RemoteProfile.headers(source, creds:)["Referer"]`；
  - `cookie` 优先取 `Track.playCookie`（即 `ResolveResult.cookieByFid` 取链瞬间快照），为空才回退 `RemoteProfile.headers(source)["Cookie"]`；
  - WebDAV Basic：核验 MobileVLCKit 是否支持 `:http-user`/`:http-password`；若需扩展，**只能在 commonMain `VlcOptions` 新增重载并补 P1 风格测试**，不得在 Swift/iosMain 另起工厂（P2 §6.2.4）。
- **命令→引擎**：`LoadPlaylist` 替换 Swift `tracks` 并按 `startIndex` 建 `VLCMedia`、设置 `mediaOptions`，就绪后 seek `resumeMs/1000.0` 并泵 `EngineReady`/`MediaItemTransition(newIndex:)`；`SeekTo` → `player.currentTime = Double(positionMs)/1000.0`；`ReplaceItems` 更新 `tracks` 并在当前 index 被替换时保位重载；`pause`/`play`/`setSpeed` → `player.pause()/play()/rate = speed`；`setAudioFocus` → `AudioSessionManager`。
- **引擎→事件（全在主线程）**：VLC 位置轮询（400ms `Timer`）→ `PositionTick(positionMs, durationMs, nowMs)`（`nowMs` 用 `Int64(Date().timeIntervalSince1970 * 1000)`）；`EndReached` → `EngineCompleted(index)`（标完成）+ `MediaItemTransition(index+1)`（无 reason，对齐 P4 四入口）；`StateChanged` → `EnginePlayingChanged`；错误只泵 `EngineError`，**不自动重试、不清登录缓存**（P4 §5 红线 3）。
- **进度落盘**：无需 Swift 直接写盘；P4 `PlaybackCoordinator` 的 `PersistTrackPosition`/`PersistBookProgress` 命令自动经 P3 `ProgressStore` 落盘；`sceneDidEnterBackground`/`applicationWillTerminate` 泵 `PlaybackEvent.FlushProgress`。

#### 4.2 后台播放与锁屏

- `Info.plist`：`UIBackgroundModes = [audio]`、`UIFileSharingEnabled = true`、`LSSupportsOpeningDocumentsInPlace = true`。
- `AudioSessionManager`：`AVAudioSession.sharedInstance().setCategory(.playback, mode: .default, options: audioFocusEnabled ? [] : [.mixWithOthers])` + `setActive(true)`；**VLCKit 初始化后重新 `setCategory(.playback)`**，真机验证中断恢复；监听 `interruptionNotification`（结束中断时按播放意愿恢复）与 `routeChangeNotification`（耳机拔出 → `PauseActive`）。
- `NowPlayingController`：`MPNowPlayingInfoCenter.default().nowPlayingInfo`（title / bookTitle / rate / elapsedTime / duration）；`MPRemoteCommandCenter` 映射 `play`/`pause`/`nextTrack`/`previousTrack`/`changePlaybackPosition`/`changeRate`，并把跳片头片尾绑定到 `SkipIntro`/`SkipOutro`。
- TrollStore 约束：不 spawn launch daemon、不注入系统进程、不申请 `platform-application`；保持默认沙盒。

#### 4.3 登录 Cookie 与本地文件

- `CookieExtractor`：`WKWebView` + `configuration.websiteDataStore.httpCookieStore.getAllCookies { ... }` 异步遍历，按 `domain`/`path` 筛选合并成 `Cookie` 头字符串；`WKHTTPCookieStoreObserver` + 延迟重试（0.5s / 1.5s / 3s）+ 手动「读取 Cookie」按钮兜底（`__puus` 由跨站域下发，`didFinish` 可能早于 Set-Cookie）；**禁止 `setCookiePolicy(.all)`（iOS 17+ only）**；提取成功后写 Keychain（`kSecAttrAccessibleAfterFirstUnlock`）并同步 P3 `PlaybackCredentials`。
- `LocalFolderPicker`：`UIDocumentPickerViewController(forOpeningContentTypes: [.folder], asCopy: false)` → `url.startAccessingSecurityScopedResource()` → `bookmarkData(options: [.withSecurityScope])` 持久化；重启 `URL(resolvingBookmarkData:options:[.withSecurityScope],...)` + `startAccessing...`，结束 `stopAccessing...`；本地路径交 P1/P2 扫描与 `VlcOptions.mediaOptionsForLocal()`。
- `UI/`：书架（`P3 BookCache` 快照 + P1 `LibraryGroups`）、目录浏览（P2 `QuarkSource.list` / `BaiduSource.list` / `WebDavSource.scan`）、播放页（P4 `PlaybackCoordinator.onEvent` + `VlcOptions` 单引擎）、设置页（`SettingsStore` 19 key + 跳过/倍速/音频独占/睡眠）。

#### 4.4 类关系图

```mermaid
classDiagram
    direction LR
    class PlatformBridge {
        <<expect object / iosMain actual>>
        +credentialsProvider() RemoteCredentialsProvider
        +registerCredentialsProvider(p)
        +keyValueStore(name) KeyValueStore
        +registerKeyValueStore(name, store)
        +fileGateway() FileGateway
        +registerFileGateway(gateway)
        +logPlaybackDiagnostics(tag, msg)
    }
    class DarwinKeyValueStore {
        +String name
        +observe() Flow~Unit~
    }
    class SandboxFileGateway
    class DarwinPlatformRegistration {
        <<@ObjCName object>>
        +register()
        +createMainScope() CoroutineScope
        +createPlaybackCoordinator(sink) PlaybackCoordinator
        +makeRemoteCredentials(...) RemoteCredentials
        +observeSettingsFlows(cb) CancelHandle
    }
    class KeyValueStore {
        <<interface>>
    }
    class FileGateway {
        <<interface>>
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
        +onError(msg)
    }
    class PlaybackCoordinator {
        +onEvent(event) List~PlaybackCommand~
    }
    class VlcOptions {
        <<object · 唯一媒体选项来源>>
        +mediaOptionsForNetwork(ua, referer, cookie)
        +mediaOptionsForLocal()
    }
    class VlcKitEngineSink {
        <<Swift>>
        +VLCMediaPlayer player
        +[Track] tracks
        +loadPlaylist / seekTo / pause / play
    }
    class AudioSessionManager {
        <<Swift>>
        +configure(audioFocusEnabled)
        +reapplyAfterVlcInit()
    }
    class NowPlayingController {
        <<Swift>>
        +update(track, position, duration, rate)
    }
    class CookieExtractor {
        <<Swift>>
        +allCookies() String
    }
    class LocalFolderPicker {
        <<Swift>>
        +bookmarkData / resolveBookmark
    }

    KeyValueStore <|.. DarwinKeyValueStore
    FileGateway <|.. SandboxFileGateway
    PlatformBridge ..> DarwinKeyValueStore : registers
    PlatformBridge ..> SandboxFileGateway : registers
    DarwinPlatformRegistration ..> PlatformBridge : registers
    DarwinPlatformRegistration ..> PlaybackCoordinator : creates
    EngineSink <|.. VlcKitEngineSink
    VlcKitEngineSink --> PlaybackCoordinator : onEvent(主线程)
    VlcKitEngineSink ..> VlcOptions : 唯一来源
    VlcKitEngineSink --> AudioSessionManager
    NowPlayingController --> PlaybackCoordinator : MPRemoteCommandCenter
    CookieExtractor --> DarwinPlatformRegistration : 凭据写入
    LocalFolderPicker --> VlcKitEngineSink : 本地路径
```

---

### 5. iOS 14 兼容检查清单（Swift / ObjC API 最低版本）

| API / 特性 | 最低 iOS | 策略 |
|---|---|---|
| SwiftUI | 13.0 | 可用；**禁用** `NavigationStack`(16)、`.refreshable`/`.swipeActions`/`.task`/`AsyncImage`(15+) → 用 `NavigationView`、`List`+按钮、`.onAppear` |
| `URLSession` async/await、`async let`、Swift Concurrency | 15.0 | **禁用**；Ktor Darwin 走 NSURLSession delegate，Swift 用 callback/closure |
| `WKHTTPCookieStore.setCookiePolicy(.all)` | 17.0 | **禁用**；手工 `getAllCookies` + domain/path 筛选合并 |
| `UIDocumentPickerViewController(forOpeningContentTypes:asCopy:)` / `UTType.folder` | 14.0 | 可用（刚好 14.0，不得提高 deployment target） |
| `AVAudioSession.interruptionNotification` / `routeChangeNotification` | 14.0（旧常量形式更早） | 可用；若编译器提示版本差异，回退 `Notification.Name.AVAudioSessionInterruption` 形式 |
| `MPRemoteCommandCenter.changePlaybackPositionCommand` / `changeRateCommand` | 13.0 | 可用；个别 command 若提示更高版本用 `@available(iOS 14, *)` 包裹并提供降级 |
| `WKWebView` / `WKHTTPCookieStore` / `WKHTTPCookieStoreObserver` | 8 / 11 / 11 | 可用 |
| `Security` Keychain `kSecAttrAccessibleAfterFirstUnlock` | 4.0 | 可用 |
| `NSFileHandle.readData(ofLength:)`、`NSString(contentsOfFile:encoding:)`、`NSUserDefaults.didChangeNotification`、`synchronize()` | 2.0 | 可用 |
| `MobileVLCKit ~> 3.6.0` | podspec 待核验 ≤14.0 | **CI 第一步核验**，不满足则锁 3.6.x 可用版本后再动工程 |
| Xcode 16.4 Swift 语言模式 | — | 工程设 `SWIFT_VERSION = 5.0`、`SWIFT_STRICT_CONCURRENCY = minimal`，避免 Swift 6 严格并发阻断 iOS 14 代码 |
| `IPHONEOS_DEPLOYMENT_TARGET` | 14.0 | Podfile `platform :ios, '14.0'` + xcodeproj 同步设为 `14.0` |

---

### 6. GitHub Actions 云端出包链路完整设计

#### 6.1 触发与运行环境

- 文件：`.github/workflows/ios-ipa.yml`
- 触发：`workflow_dispatch`（主入口）+ `push` 限定 `paths: ['shared/**', 'iosApp/**', '.github/workflows/ios-ipa.yml', 'gradle.properties', 'build.gradle.kts', 'settings.gradle.kts']`（私有仓库建议仅保留 `workflow_dispatch` 以控额度）；`concurrency: group: ios-ipa-${{ github.ref }}, cancel-in-progress: true`。
- Runner：`runs-on: macos-15`
- 环境变量：
  - `DEVELOPER_DIR: /Applications/Xcode_16.4.app/Contents/Developer`
  - `TINGBOOK_CI: "1"`（Xcode Run Script 中跳过本地 `embedAndSignAppleFrameworkForXcode`）
  - `JAVA_HOME: ${{ env.JAVA_HOME_21_X64 }}`（或 `actions/setup-java@v4` 设 `JAVA_HOME`）
- 缓存：`actions/cache@v4` 缓存 `~/.gradle/caches`、`~/.gradle/wrapper`、`~/Library/Caches/CocoaPods`、`~/Library/Developer/Xcode/DerivedData`。

#### 6.2 步骤清单

| # | 步骤 | 命令 / Action | 产出 / 校验 |
|---|---|---|---|
| 1 | 检出 | `actions/checkout@v4` | 源码 + `gradlew` |
| 2 | JDK | `actions/setup-java@v4` (`temurin`, `21`) | Kotlin/Native 工具链要求 |
| 3 | Gradle 缓存 | `gradle/actions/setup-gradle@v4` | 依赖缓存与构建扫描 |
| 4 | 核验 Xcode | `xcodebuild -version` | 必须显示 Xcode 16.4；否则失败早退 |
| 5 | 核验 podspec | `pod ipc spec` 或读 MobileVLCKit podspec `deployment_target` | 确认 ≤14.0 与 `:http-cookies` 支持（首次构建人工/脚本核验） |
| 6 | 编译 shared iOS 双架构 | `./gradlew -Ptingbook.iosEnabled=true :shared:linkReleaseFrameworkIosArm64 :shared:linkReleaseFrameworkIosSimulatorArm64` | 两份 `TingBookShared.framework` |
| 7 | 合成 XCFramework | `xcodebuild -create-xcframework -framework shared/build/bin/iosArm64/releaseFramework/TingBookShared.framework -framework shared/build/bin/iosSimulatorArm64/releaseFramework/TingBookShared.framework -output shared/build/xcframeworks/TingBookShared.xcframework` | `TingBookShared.xcframework` |
| 8 | CocoaPods | `cd iosApp && pod install` | `iosApp.xcworkspace` + `MobileVLCKit.framework` |
| 9 | 归档（无签名） | `xcodebuild -workspace iosApp/iosApp.xcworkspace -scheme iosApp -configuration Release -sdk iphoneos -destination 'generic/platform=iOS' CODE_SIGNING_ALLOWED=NO CODE_SIGNING_REQUIRED=NO CODE_SIGN_IDENTITY="" PROVISIONING_PROFILE_SPECIFIER="" OTHER_LDFLAGS='$(inherited) -Wl,-no_adhoc_codesign' -archivePath build/iosApp.xcarchive archive` | `.xcarchive/Products/Applications/iosApp.app`（含 `Frameworks/`） |
| 10 | 组装 Payload | `mkdir -p Payload && cp -R build/iosApp.xcarchive/Products/Applications/iosApp.app Payload/` | 完整 `.app`（含内嵌 `MobileVLCKit.framework` 与 `TingBookShared.framework`） |
| 11 | 安装 ldid | `brew install ldid` | 伪签工具 |
| 12 | 遍历全部 Mach-O 伪签 | `iosApp/Scripts/fake_sign.sh Payload`（先 `codesign --remove-signature`，再 `ldid -S`；遍历 `Payload` 内所有 Mach-O，含 `.app/Frameworks` 内嵌 dylib） | 空 entitlements、默认沙盒 |
| 13 | 自检 entitlements | `ldid -e Payload/iosApp.app/iosApp` | 确认无 `platform-application` 等越权 entitlement |
| 14 | 打包 IPA | `/usr/bin/zip -qry TingBook.ipa Payload` | `TingBook.ipa` |
| 15 | 上传产物 | `actions/upload-artifact@v4`（`name: TingBook-iOS14-16-IPA`, `path: TingBook.ipa`, `retention-days: 14`） | 可下载 IPA |

#### 6.3 构建时序图

```mermaid
sequenceDiagram
    autonumber
    participant GH as GitHub Actions (macos-15, Xcode 16.4)
    participant G as Gradle 8.11.1 (JDK 21)
    participant KB as Kotlin/Native 2.2.10
    participant XB as xcodebuild
    participant Pod as CocoaPods
    participant LD as ldid / zip
    participant Art as Artifact v4

    GH->>GH: checkout + setup-java@21 + setup-gradle@v4 + cache
    GH->>GH: xcodebuild -version 校验 Xcode 16.4
    GH->>G: ./gradlew -Ptingbook.iosEnabled=true<br/>:shared:linkReleaseFrameworkIosArm64<br/>:shared:linkReleaseFrameworkIosSimulatorArm64
    G->>KB: 编译 commonMain + iosMain (Darwin 引擎)
    KB-->>G: iosArm64 / iosSimulatorArm64 framework
    G-->>GH: TingBookShared.framework ×2
    GH->>XB: -create-xcframework → TingBookShared.xcframework
    GH->>Pod: cd iosApp && pod install (MobileVLCKit ~> 3.6.0)
    Pod-->>GH: iosApp.xcworkspace + MobileVLCKit.framework
    GH->>XB: archive (CODE_SIGNING_ALLOWED=NO, -Wl,-no_adhoc_codesign)
    XB-->>GH: iosApp.app (含 Embedded Frameworks)
    GH->>GH: cp -R iosApp.app Payload/
    GH->>LD: fake_sign.sh Payload<br/>遍历所有 Mach-O：codesign --remove-signature → ldid -S<br/>ldid -e 自检
    LD-->>GH: 伪签完成 Payload
    GH->>LD: /usr/bin/zip -qry TingBook.ipa Payload
    GH->>Art: upload-artifact@v4 (retention 14 天)
```

#### 6.4 公开 / 私有仓库策略与额度提示

| 策略 | 公开仓库（推荐） | 私有仓库 |
|---|---|---|
| macOS runner 额度 | 标准 macOS runner 免费不限量 | GitHub Free 每月 $12，macOS $0.062/分钟 ≈ **193 分钟/月** |
| 触发方式 | `workflow_dispatch` + `push` 路径过滤 | **仅 `workflow_dispatch`**（避免每次 push 消耗 15–30 分钟） |
| 频率预估 | 按需 | 全量首次 ~25–30 分钟、缓存后 ~12–18 分钟 ⇒ 约 6–12 次/月 |
| 额外措施 | — | `concurrency cancel-in-progress`、四级 `actions/cache`、仅在改 iOS 文件时手动触发 |

> 仓库可见性涉及源码与个人登录流程保密，**需老大决定**（见 §9 Q1）。

#### 6.5 TrollStore 伪签脚本契约（`iosApp/Scripts/fake_sign.sh`）

- 入参：`Payload` 目录；遍历其中所有常规文件（含符号链接指向的真实 Mach-O），用 `file "$f" | grep -q 'Mach-O'` 判定（覆盖可执行主程序与 `.app/Frameworks/*.framework/*`、内嵌 dylib）。
- 每个 Mach-O：`codesign --remove-signature "$f" 2>/dev/null || true` → `ldid -S "$f"`（空 entitlements 伪签，保持默认沙盒）。
- 自检：`ldid -e Payload/iosApp.app/iosApp`，断言不含 `platform-application` / `task_for_pid-allow`。
- 禁止：注入系统进程、spawn launch daemon、给主程序加 `platform-application`；图标缓存重载后由 TrollStore Persistence Helper 重新注册。

---

## Part B：任务分解

### 7. 有序任务列表 T01–T05

#### T01 · 构建开关、Gradle Wrapper 与 CI 骨架（P0）
- **Dependencies**: 无 · **Priority**: P0
- **Source Files**（7）:
  - `gradle.properties`
  - `shared/build.gradle.kts`
  - `gradlew`、`gradlew.bat`、`gradle/wrapper/gradle-wrapper.jar`
  - `.github/workflows/ios-ipa.yml`（骨架 + 步骤 1–7）
  - `iosApp/Scripts/build_xcframework.sh`
- **实现要点**: 加 `tingbook.iosEnabled=false` 开关；仅在 `true` 时声明 `iosArm64`/`iosSimulatorArm64` 与 `iosMain` 的 `ktor-client-darwin:3.2.3`；用本机 Gradle 8.11.1 生成缺失的 Wrapper 三文件；workflow 锁 `macos-15` + `DEVELOPER_DIR=Xcode 16.4` + JDK 21、`setup-gradle@v4`、缓存；`build_xcframework.sh` 封装 Gradle 双架构 link + `xcodebuild -create-xcframework`。
- **验证方式**:
  - **本机可验证**：`F:/gradle/gradle-8.11.1/bin/gradle.bat :shared:jvmTest :shared:compileDebugKotlinAndroid :androidApp:compileDebugKotlin` 默认开关下 BUILD SUCCESSFUL、**154/154 测试全绿**；`gradlew --version` 正常；`F:/tingbook-android` 零改动。
  - **需 macOS CI 验证**：`-Ptingbook.iosEnabled=true` 下双架构 `linkReleaseFrameworkIosArm64/SimulatorArm64` 与 XCFramework 生成。

#### T02 · shared/iosMain 平台 actual 与 Swift 互操作桥（P0）
- **Dependencies**: T01 · **Priority**: P0
- **Source Files**（7）:
  - `shared/src/iosMain/kotlin/com/tingbook/shared/platform/PlatformClock.kt`
  - `shared/src/iosMain/kotlin/com/tingbook/shared/platform/PlatformFiles.kt`
  - `shared/src/iosMain/kotlin/com/tingbook/shared/platform/PlatformBridge.kt`
  - `shared/src/iosMain/kotlin/com/tingbook/shared/platform/DarwinKeyValueStore.kt`
  - `shared/src/iosMain/kotlin/com/tingbook/shared/platform/SandboxFileGateway.kt`
  - `shared/src/iosMain/kotlin/com/tingbook/shared/net/HttpClientFactory.kt`
  - `shared/src/iosMain/kotlin/com/tingbook/shared/bridge/SwiftBridges.kt`
- **实现要点**: 按 §3.1/§3.2 精确落地 4 个 expect + 6 namespace 注册 + Flow 回调桥；Darwin 引擎禁 `NSHTTPCookieStorage` 自动注入、10s 超时、Set-Cookie 逗号合并经 `SetCookieParser.normalize()`；commonMain `expectSuccess=false` 与禁 `HttpCookies` 不变；`@ObjCName` 门面避免 Swift 直接触碰顶层 expect/`Long`/`Flow`。
- **验证方式**:
  - **本机可验证**：commonMain 与 iosMain 无 `java.*`/`android.*` 静态 grep 检查；154 项测试不回退。
  - **需 macOS CI 验证**：`:shared:linkReleaseFrameworkIosArm64 :shared:linkReleaseFrameworkIosSimulatorArm64` 编译链接通过；头文件导出形状符合 SwiftBridges 契约。

#### T03 · iosApp 工程骨架、VLCKit 单引擎与后台播放（P0）
- **Dependencies**: T02 · **Priority**: P0
- **Source Files**（11）:
  - `iosApp/Podfile`
  - `iosApp/iosApp.xcodeproj/project.pbxproj`
  - `iosApp/iosApp/Info.plist`
  - `iosApp/iosApp/iosAppApp.swift`
  - `iosApp/iosApp/Bootstrap/DarwinBootstrap.swift`
  - `iosApp/iosApp/Bootstrap/KeychainStore.swift`
  - `iosApp/iosApp/Playback/VlcKitEngineSink.swift`
  - `iosApp/iosApp/Playback/AudioSessionManager.swift`
  - `iosApp/iosApp/Playback/NowPlayingController.swift`
  - `iosApp/iosApp/Bridge/SharedBridging.swift`
  - `iosApp/iosApp/Bridge/SettingsObserveBridge.swift`
- **实现要点**: `IPHONEOS_DEPLOYMENT_TARGET=14.0`；`pod 'MobileVLCKit', '~> 3.6.0'`；直接链接 XCFramework；`VlcKitEngineSink` 实现 `EngineSink` 且**只调用 `VlcOptions`**；后台播放、AVAudioSession、锁屏与 MPRemoteCommandCenter；主线程泵 `PlaybackCoordinator.onEvent`；暂停/切集/后台 flush 进度。
- **验证方式**:
  - **本机可验证**：Info.plist / Podfile / pbxproj 静态检查（`UIBackgroundModes=[audio]`、deployment target 14.0、无 iOS 15+ API、无 `:http-` 手写选项）。
  - **需 macOS CI 验证**：`pod install`、`xcodebuild archive` 编译链接通过。

#### T04 · iOS 网盘登录、本地目录与 SwiftUI 页面（P1）
- **Dependencies**: T03 · **Priority**: P1
- **Source Files**（8）:
  - `iosApp/iosApp/Sources/CookieExtractor.swift`
  - `iosApp/iosApp/Sources/QuarkLoginView.swift`
  - `iosApp/iosApp/Sources/BaiduLoginView.swift`
  - `iosApp/iosApp/Sources/LocalFolderPicker.swift`
  - `iosApp/iosApp/UI/LibraryView.swift`
  - `iosApp/iosApp/UI/FolderBrowserView.swift`
  - `iosApp/iosApp/UI/PlayerView.swift`
  - `iosApp/iosApp/UI/SettingsView.swift`
- **实现要点**: WKWebView + `getAllCookies` + Observer/延迟重试/手动兜底 + Keychain + P3 `PlaybackCredentials` 同步；UIDocumentPicker + `.withSecurityScope` bookmark；书架/目录/播放/设置四页对接 P1–P4 契约；全页禁用 iOS 15+ SwiftUI API。
- **验证方式**:
  - **本机可验证**：Swift 源码静态核查 iOS 14 API 白名单、无 `setCookiePolicy(.all)`、无 `NavigationStack`/`.task`。
  - **需 macOS CI 验证**：`xcodebuild` 全量编译通过；**真机验收**见 §9 清单。

#### T05 · GitHub Actions 出包与 TrollStore 伪签（P1）
- **Dependencies**: T03, T04 · **Priority**: P1
- **Source Files**（3）:
  - `.github/workflows/ios-ipa.yml`（补全步骤 8–15）
  - `iosApp/Scripts/fake_sign.sh`
  - `iosApp/Scripts/build_xcframework.sh`（与 T01 共用，最终定稿）
- **实现要点**: 完整 CI 链路、`Payload` 完整 `.app`、遍历 Payload 内**所有 Mach-O** 先 remove-signature 再 `ldid -S`、`ldid -e` 自检、`/usr/bin/zip -qry TingBook.ipa Payload`、`upload-artifact@v4` 14 天；公开/私有触发策略由老大决定后落定。
- **验证方式**:
  - **本机可验证**：YAML 语法与 shellcheck 静态检查、脚本只读审阅；154/154 测试不变。
  - **需 macOS CI 验证**：workflow 端到端跑通并产出可下载 `TingBook.ipa`；TrollStore 真机安装成功、启动与后台播放正常。

### 8. Task Dependency Graph

```mermaid
graph LR
  T01["T01 开关 / Wrapper / CI 骨架"] --> T02["T02 shared/iosMain actual + SwiftBridges"]
  T02 --> T03["T03 iosApp 骨架 / VlcKit 单引擎 / 后台播放"]
  T03 --> T04["T04 登录 Cookie / 本地目录 / SwiftUI 页面"]
  T03 --> T05["T05 CI 出包 + TrollStore 伪签"]
  T04 --> T05
```

---

### 9. Shared Knowledge、待明确事项与风险

#### 9.1 跨任务统一约定

1. **开关纪律**：任何本机 Windows 验证都默认 `tingbook.iosEnabled=false`；P0–P4 生产代码（除 `shared/build.gradle.kts` 条件块）零改动，154/154 测试全绿。
2. **工具链锁定**：`macos-15` + `DEVELOPER_DIR=/Applications/Xcode_16.4.app/Contents/Developer` + Temurin JDK 21 + Kotlin 2.2.10 + Gradle 8.11.1；Ktor 全栈 `3.2.3`。
3. **iOS 14 底线**：`IPHONEOS_DEPLOYMENT_TARGET=14.0`，`SWIFT_VERSION=5.0`；禁用 iOS 15+ SwiftUI/Concurrency API 与 `setCookiePolicy(.all)`。
4. **唯一媒体选项来源**：`VlcOptions`；Swift 不得拼接 `:http-*`；WebDAV Basic 若需扩展只能在 commonMain `VlcOptions` 增重载并补测试。
5. **Cookie 纪律**：`NSHTTPCookieStorage` 自动注入禁用、禁 `HttpCookies` 插件、手工 `header("Cookie", snapshot)` + `CookieMerge.absorbSetCookie` + `SetCookieParser.normalize()`；取链/播放用同一 Cookie 与 UA 快照。
6. **P4 事件泵**：所有引擎回调主线程泵入 `PlaybackCoordinator.onEvent`（同步方法）；错误不自动重试、不清登录缓存。
7. **沙盒与伪签**：默认沙盒、`ldid -S` 空 entitlements、遍历 Payload 全部 Mach-O；不加 `platform-application`、不 spawn launch daemon。

#### 9.2 待明确事项与风险

| # | 事项 / 风险 | 本设计默认与建议 | 需谁裁决 |
|---|---|---|---|
| Q1(P5) | **GitHub 仓库公开还是私有** | 推荐**公开**（macOS runner 免费不限量，无 CI 分钟焦虑）；若私有须仅 `workflow_dispatch` + 缓存控在 ~193 分钟/月内 | **老大决定** |
| Q2(P5) | **MobileVLCKit 3.6.x podspec 兼容性**：`deployment_target ≤ 14.0` 与 `:http-cookies` 支持尚未真机/编译核实 | CI 步骤 5 先核验；若 3.6.x 最低要求 >14 或未含 `:http-cookies`，锁定兼容 3.6.x 子版本或评估对 `:http-user/:http-password` 的影响，不得先改 `VlcOptions` 以外契约 | 架构+QA 首次 CI 验证 |
| Q3(P5) | **Ktor 3.2.3 Darwin 自定义 NSURLSessionConfiguration 的具体 API 名** | 实现时按 3.2.3 头文件核对；运行时四条约束（禁 CookieStorage/10s/禁 HttpCookies/expectSuccess=false）不变 | 工程师首次 CI |
| Q4(P5) | **iOS 14 模拟器运行时不可获取**：Xcode 16.4 仅提供新版 iOS simulator runtime | CI 只做编译/链接/打包验证；iOS 14–16 真机功能验收须单独安排 | 主理人排真机 |
| Q5(P5) | Gitex 忽略文件与 IPA 提交：`.gitignore` 是否需要新建以排除 `build/`、`Pods/`、`.xcworkspace` | 建议 T01 顺带加根 `.gitignore`（`build/`、`Pods/`、`.gradle/`、`.kotlin/`、`.xcuserdata/`），不提交 `Podfile.lock` 亦可（建议提交以锁 3.6.x） | 主理人确认 |
| Q6(P5) | `macos-15` 2027-08-02 弃用 / 2027-11-29 下线 | 本阶段不动；届时连同 Kotlin 2.2.10→新版 + Xcode 升级一起评估 | 后续阶段 |

#### 9.3 真机验收清单（iOS 14–16 / TrollStore）

1. TrollStore 安装 `TingBook.ipa` 成功、图标正常、冷启动无崩溃、`ldid -e` 无越权 entitlement。
2. 本地文件夹授权：`UIDocumentPicker` 选文件夹 → 播放 MP3/M4A/WMA/APE → 重启 App 后 bookmark 恢复仍可播。
3. 夸克登录：`WKWebView` Cookie 含 `__puus` → 大文件直链播放成功 → 播放 UA/Cookie 与取链快照一致（无 403/23018）。
4. 百度登录：BDUSS Cookie 持久化 → `pan.baidu.com` UA 播放 dlink 成功。
5. WebDAV：Basic 认证 + `PROPFIND` 列目录 + 播放（核验 VLCKit Basic 注入方案）。
6. 后台播放：锁屏后连续播放 30 分钟、`MPNowPlayingInfoCenter`/`MPRemoteCommandCenter` 控制有效、中断（来电/耳机拔出）恢复正确。
7. 进度同步：暂停/切集/进入后台/杀进程重开后，进度与 `completed` 标记无丢失（P3 `ProgressStore` 三 key）。
8. 续航与内存：VLCKit 单引擎下长时间连播无内存暴涨；TrollStore 默认沙盒无越权访问。
