import Foundation
import TingBookShared

/// Kotlin fun interface 在 Swift 侧导出为协议（非 @objc block），
/// 通过 NSObject 适配器把 Swift 闭包转发给 Kotlin 回调协议。
/// 保留闭包引用由 Kotlin 侧订阅/请求持有；调用方闭包需自行捕获弱引用避免循环。

/// SettingsStore Flow 快照回调适配器（对应 SwiftBridges.kt SettingsSnapshotCallback）
final class SettingsSnapshotCallbackAdapter: NSObject, SettingsSnapshotCallback {
    private let onSnapshot: (
        String, String, Bool, Bool, Int32, Bool, Int32, Bool
    ) -> Void

    init(onSnapshot: @escaping (
        String, String, Bool, Bool, Int32, Bool, Int32, Bool
    ) -> Void) {
        self.onSnapshot = onSnapshot
        super.init()
    }

    func invoke(
        themeMode: String,
        colorPalette: String,
        audioFocus: Bool,
        introEnabled: Bool,
        introSeconds: Int32,
        outroEnabled: Bool,
        outroSeconds: Int32,
        durationPrefetchOnWifi: Bool
    ) {
        onSnapshot(
            themeMode,
            colorPalette,
            audioFocus,
            introEnabled,
            introSeconds,
            outroEnabled,
            outroSeconds,
            durationPrefetchOnWifi
        )
    }
}

/// 远程列目录回调适配器（对应 SwiftBridges.kt DarwinFileListCallback）
final class DarwinFileListCallbackAdapter: NSObject, DarwinFileListCallback {
    private let onResult: ([DarwinFileItem], String) -> Void

    init(onResult: @escaping ([DarwinFileItem], String) -> Void) {
        self.onResult = onResult
        super.init()
    }

    func invoke(items: [DarwinFileItem], error: String) {
        onResult(items, error)
    }
}

/// 书单刷新完成回调适配器（对应 DarwinRefreshCallback）
final class DarwinRefreshCallbackAdapter: NSObject, DarwinRefreshCallback {
    private let onComplete: (String) -> Void

    init(onComplete: @escaping (String) -> Void) {
        self.onComplete = onComplete
        super.init()
    }

    func invoke(errorSummary: String) {
        onComplete(errorSummary)
    }
}

/// Cookie 校验回调适配器（对应 DarwinValidateCallback）
final class DarwinValidateCallbackAdapter: NSObject, DarwinValidateCallback {
    private let onResult: (String, String) -> Void

    init(onResult: @escaping (String, String) -> Void) {
        self.onResult = onResult
        super.init()
    }

    func invoke(finalCookie: String, error: String) {
        onResult(finalCookie, error)
    }
}

/// 播放快照订阅适配器（对应 DarwinPlaybackSnapshotCallback）
final class DarwinPlaybackSnapshotCallbackAdapter: NSObject, DarwinPlaybackSnapshotCallback {
    private let onSnapshot: (DarwinPlaybackSnapshot) -> Void

    init(onSnapshot: @escaping (DarwinPlaybackSnapshot) -> Void) {
        self.onSnapshot = onSnapshot
        super.init()
    }

    func invoke(snapshot: DarwinPlaybackSnapshot) {
        onSnapshot(snapshot)
    }
}

/// 播放 tick 订阅适配器（对应 DarwinPlaybackTickCallback）
final class DarwinPlaybackTickCallbackAdapter: NSObject, DarwinPlaybackTickCallback {
    private let onTick: (
        Int64, Int64, Bool, Bool, String?, String, Int32, Int64
    ) -> Void

    init(onTick: @escaping (
        Int64, Int64, Bool, Bool, String?, String, Int32, Int64
    ) -> Void) {
        self.onTick = onTick
        super.init()
    }

    func invoke(
        positionMs: Int64,
        durationMs: Int64,
        isPlaying: Bool,
        loading: Bool,
        error: String?,
        sleepModeName: String,
        sleepEpisodesLeft: Int32,
        sleepRemainingMs: Int64
    ) {
        onTick(
            positionMs, durationMs, isPlaying, loading, error,
            sleepModeName, sleepEpisodesLeft, sleepRemainingMs
        )
    }
}
