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
            RootTabView()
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

struct RootTabView: View {
    var body: some View {
        TabView {
            NavigationView { LibraryView() }
                .tabItem { Image(systemName: "books.vertical"); Text("书架") }
            NavigationView {
                FolderBrowserView(initialSource: "QUARK", initialDirectory: "0", bookTitle: "目录浏览")
            }
            .tabItem { Image(systemName: "folder"); Text("网盘") }
            SettingsView()
                .tabItem { Image(systemName: "gear"); Text("设置") }
        }
    }
}
