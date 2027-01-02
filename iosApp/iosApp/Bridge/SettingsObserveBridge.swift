import SwiftUI
import TingBookShared

/// 将 P3 SettingsStore 的 Flow 经 DarwinPlatformRegistration.shared.observeSettingsFlows
/// 转成 SwiftUI ObservableObject；主线程回调，无 Swift Concurrency / Flow 直接桥接。
final class SettingsObserveBridge: ObservableObject {
    struct Snapshot {
        var themeMode = "system"
        var colorPalette = "classic"
        var audioFocus = true
        var introEnabled = true
        var introSeconds: Int32 = 45
        var outroEnabled = true
        var outroSeconds: Int32 = 30
        var durationPrefetchOnWifi = true
    }

    @Published private(set) var snapshot = Snapshot()
    private var cancelHandle: SharedCancelHandle?

    init() {
        let callback = SettingsSnapshotCallbackAdapter { [weak self] theme, palette, focus, introOn, introSec, outroOn, outroSec, prefetch in
            DispatchQueue.main.async {
                self?.snapshot = Snapshot(
                    themeMode: theme,
                    colorPalette: palette,
                    audioFocus: focus,
                    introEnabled: introOn,
                    introSeconds: introSec,
                    outroEnabled: outroOn,
                    outroSeconds: outroSec,
                    durationPrefetchOnWifi: prefetch
                )
            }
        }
        cancelHandle = DarwinPlatformRegistration.shared.observeSettingsFlows(callback: callback)
    }

    deinit {
        cancelHandle?.cancel()
    }
}
