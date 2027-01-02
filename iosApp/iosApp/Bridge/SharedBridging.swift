import Foundation
import TingBookShared

/// Swift 侧统一别名：隔离 Kotlin/Native 导出符号。
/// 注意：-Xobjc-class-name=TBS 只影响 ObjC 类名，Swift 侧由 NS_SWIFT_NAME 去掉 TBS 前缀；
/// 带 @ObjCName 显式命名的门面（Darwin* / SettingsSnapshotCallback / CancelHandle 等）保持原名。
typealias SharedRegistration = DarwinPlatformRegistration
typealias SharedEvents = DarwinPlaybackEvents
typealias SharedCommands = DarwinCommandReaders
typealias SharedBookStore = DarwinBookStoreFacade
typealias SharedRemote = DarwinRemoteListing
typealias SharedSettingsCallback = SettingsSnapshotCallback
typealias SharedCancelHandle = CancelHandle
typealias SharedFileItem = DarwinFileItem
typealias SharedLibraryScanner = DarwinLibraryScanner
typealias SharedPlaybackBridge = DarwinPlaybackBridge
typealias SharedLibraryItem = DarwinLibraryItem
typealias SharedLibrarySnapshot = DarwinLibrarySnapshot
typealias SharedRecentItem = DarwinRecentItem
typealias SharedLocalAudioEntry = DarwinLocalAudioEntry
typealias SharedPlaybackSnapshot = DarwinPlaybackSnapshot

/// 全局安全主线程泵：所有 PlaybackCoordinator.onEvent 均在主线程经 DarwinPlaybackBridge 分级广播。
func pumpOnMain(_ event: PlaybackEvent) {
    let pump = {
        DarwinPlaybackBridge.shared.pump(event: event)
    }
    if Thread.isMainThread {
        pump()
    } else {
        DispatchQueue.main.async(execute: pump)
    }
}

/// Kotlin enum SourceType → 大写名称（与 SourceType.valueOf 对齐）
func sourceTypeName(_ source: SourceType) -> String {
    switch source {
    case .local: return "LOCAL"
    case .webdav: return "WEBDAV"
    case .quark: return "QUARK"
    case .baidu: return "BAIDU"
    default: return "LOCAL"
    }
}

/// Kotlin 媒体选项唯一来源 VlcOptions 的 Swift 门面封装；严禁在 Swift 拼接 ":http-*"。
func vlcNetworkOptions(track: Track) -> [String] {
    let sourceName = sourceTypeName(track.source)
    let ua = track.playUa.isEmpty
        ? DarwinPlatformRegistration.shared.remoteProfileUa(sourceName: sourceName)
        : track.playUa
    let headers = DarwinPlatformRegistration.shared.remoteProfileHeaders(sourceName: sourceName, cookieOverride: nil)
    let referer = headers["Referer"] ?? ""
    let cookie = track.playCookie.isEmpty ? (headers["Cookie"] ?? "") : track.playCookie
    return DarwinPlatformRegistration.shared.mediaOptionsForNetwork(ua: ua, referer: referer, cookie: cookie)
}

func vlcLocalOptions() -> [String] {
    DarwinPlatformRegistration.shared.mediaOptionsForLocal()
}

/// 登录 WKWebView 统一桌面 UA，单一事实来源为 Kotlin RemoteProfile.WEB_UA。
/// RemoteProfile.ua 映射：QUARK -> QUARK_CLIENT_UA、BAIDU -> PAN_UA、其余 -> WEB_UA，
/// 因此以 "LOCAL" 命中 else 分支取得 WEB_UA，避免在 Swift 侧重复硬编码 Chrome UA。
let loginWebViewUA = DarwinPlatformRegistration.shared.remoteProfileUa(sourceName: "LOCAL")

/// 书架网格条目统一标识（Folder 与 BookItem 共用同一 SwiftUI ForEach）
extension DarwinLibraryItem: Identifiable {
    public var id: String {
        isFolder ? "folder:\(groupId)" : "book:\(bookId)"
    }
}
