import SwiftUI
import TingBookShared

/// P6 §4.3 单一 ZStack 覆盖层渲染 + 三 Tab + 迷你播放条 + 全局刷新提示（iOS 14 兼容）
struct AppRootView: View {
    @StateObject private var root = RootCoordinator()
    @StateObject private var playback = PlaybackStateStore()
    @StateObject private var theme = ThemePalette()
    @State private var showAlert = false

    var body: some View {
        ZStack(alignment: .bottom) {
            TabView(selection: Binding(
                get: { root.baseTab },
                set: { root.switchTab($0) }
            )) {
                NavigationView { LibraryView() }
                    .tabItem { Image(systemName: "books.vertical"); Text("书架") }
                    .tag(AppRoute.library)
                NavigationView { RecentView() }
                    .tabItem { Image(systemName: "clock"); Text("最近播放") }
                    .tag(AppRoute.recent)
                NavigationView { SettingsView() }
                    .tabItem { Image(systemName: "gear"); Text("设置") }
                    .tag(AppRoute.settings)
            }

            ForEach(Array(root.overlays.enumerated()), id: \.offset) { index, route in
                overlay(for: route)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .background(theme.background.ignoresSafeArea())
                    .zIndex(Double(index + 1))
                    .transition(.move(edge: .trailing))
                    .simultaneousGesture(
                        DragGesture(minimumDistance: 20).onEnded { value in
                            // 全局任意位置右滑返回：横向主导，避免与列表纵向滚动冲突；一次只回退一页
                            if value.translation.width > 100 &&
                                value.translation.width > abs(value.translation.height) * 1.5 {
                                root.pop()
                            }
                        }
                    )
            }

            if root.isAtRoot && root.miniBarVisible && playback.hasTrack {
                MiniPlayerView()
                    .padding(.bottom, 49)
                    .zIndex(50)
            }
        }
        .background(theme.background.edgesIgnoringSafeArea(.all))
        .environmentObject(root)
        .environmentObject(playback)
        .environmentObject(theme)
        .preferredColorScheme(theme.colorScheme)
        .accentColor(theme.accent)
        .alert(isPresented: $showAlert) {
            Alert(
                title: Text("书单刷新"),
                message: Text(root.errorSummary),
                dismissButton: .default(Text("知道了")) {
                    root.errorSummary = ""
                }
            )
        }
        .onChange(of: root.errorSummary) { value in
            showAlert = !value.isEmpty
        }
        .onAppear {
            showAlert = !root.errorSummary.isEmpty
        }
    }

    @ViewBuilder
    private func overlay(for route: AppRoute) -> some View {
        switch route {
        case .folder(let groupId):
            NavigationView { LibraryView(flatGroupId: groupId) }
        case .sourceImport:
            SourceImportView()
        case .bookDetail(let bookId):
            NavigationView { BookDetailView(bookId: bookId) }
        case .player:
            FullPlayerView()
        default:
            EmptyView()
        }
    }
}
