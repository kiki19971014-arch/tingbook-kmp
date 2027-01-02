import SwiftUI
import TingBookShared

@main
struct iosAppApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate

    init() {
        DarwinBootstrap.shared.register()
    }

    var body: some Scene {
        WindowGroup {
            AppRootView()
        }
    }
}

/// 后台/终止时泵 FlushProgress，由 P4 PlaybackCoordinator 经 P3 ProgressStore 落盘。
final class AppDelegate: NSObject, UIApplicationDelegate {
    func applicationDidEnterBackground(_ application: UIApplication) {
        DarwinBootstrap.shared.flushProgress()
    }

    func applicationWillTerminate(_ application: UIApplication) {
        DarwinBootstrap.shared.flushProgress()
    }
}
