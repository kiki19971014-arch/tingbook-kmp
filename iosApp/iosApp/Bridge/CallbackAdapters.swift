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
