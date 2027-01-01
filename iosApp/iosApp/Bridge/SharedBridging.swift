import Foundation
import TingBookShared

/// Swift 侧统一别名：隔离 Kotlin/Native ObjC 导出符号（-Xobjc-class-name=TBS）。
typealias SharedRegistration = DarwinPlatformRegistration
typealias SharedEvents = DarwinPlaybackEvents
typealias SharedCommands = DarwinCommandReaders
typealias SharedBookStore = DarwinBookStoreFacade
typealias SharedRemote = DarwinRemoteListing
typealias SharedSettingsCallback = SettingsSnapshotCallback
typealias SharedCancelHandle = CancelHandle
typealias SharedFileItem = DarwinFileItem

/// 全局安全主线程泵：所有 PlaybackCoordinator.onEvent 均在主线程调用。
func pumpOnMain(_ event: TBSPlaybackEvent) {
    let pump = {
        _ = DarwinBootstrap.shared.coordinator?.onEvent(event)
    }
    if Thread.isMainThread {
        pump()
    } else {
        DispatchQueue.main.async(execute: pump)
    }
}

/// Kotlin enum SourceType → 大写名称（与 SourceType.valueOf 对齐）
func sourceTypeName(_ source: TBSSourceType) -> String {
    switch source {
    case .local: return "LOCAL"
    case .webdav: return "WEBDAV"
    case .quark: return "QUARK"
    case .baidu: return "BAIDU"
    @unknown default: return "LOCAL"
    }
}

/// Kotlin 媒体选项唯一来源 VlcOptions 的 Swift 门面封装；严禁在 Swift 拼接 ":http-*"。
func vlcNetworkOptions(track: TBSTrack) -> [String] {
    let sourceName = sourceTypeName(track.source)
    let ua = track.playUa.isEmpty
        ? DarwinPlatformRegistration.remoteProfileUa(sourceName: sourceName)
        : track.playUa
    let headers = DarwinPlatformRegistration.remoteProfileHeaders(sourceName: sourceName, cookieOverride: nil)
    let referer = headers["Referer"] ?? ""
    let cookie = track.playCookie.isEmpty ? (headers["Cookie"] ?? "") : track.playCookie
    return DarwinPlatformRegistration.mediaOptionsForNetwork(ua: ua, referer: referer, cookie: cookie)
}

func vlcLocalOptions() -> [String] {
    DarwinPlatformRegistration.mediaOptionsForLocal()
}
