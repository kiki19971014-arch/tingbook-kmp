import Foundation
import SwiftUI
import TingBookShared

/// P6 §4.1 单一导航栈路由（对齐 AppRoot.kt Route）
enum AppRoute: Equatable, Hashable {
    case library
    case recent
    case settings
    case bookDetail(bookId: String)
    case folder(groupId: String)
    case sourceImport
    case player

    var isTab: Bool {
        switch self {
        case .library, .recent, .settings: return true
        default: return false
        }
    }
}

/// P6 §4.1 单一导航栈协调器（push/pop/switchTab/heal 对齐 AppRoot.kt:25-111）
final class RootCoordinator: ObservableObject {
    @Published private(set) var stack: [AppRoute] = [.library]
    @Published var miniBarVisible = true
    @Published var refreshing = false
    @Published var refreshTick: Int = 0
    @Published var errorSummary: String = ""
    @Published var toast: String = ""

    var current: AppRoute { stack.last ?? .library }
    var baseTab: AppRoute {
        for route in stack where route.isTab { return route }
        return .library
    }
    var isAtRoot: Bool { stack.count == 1 }
    var overlays: [AppRoute] { Array(stack.dropFirst()) }

    private var refreshCallback: DarwinRefreshCallbackAdapter?

    func push(_ route: AppRoute) {
        stack.append(route)
    }

    func pop() {
        guard stack.count > 1 else { return }
        stack.removeLast()
        if stack.count == 1 { miniBarVisible = true }
    }

    func switchTab(_ tab: AppRoute) {
        guard tab.isTab else { return }
        stack = [tab]
        miniBarVisible = true
    }

    func onListScroll(delta: CGFloat) {
        if delta > 0 {
            miniBarVisible = false
        } else if delta < 0 {
            miniBarVisible = true
        }
    }

    /// 栈自愈：对齐 AppRoot.kt:65-84，仅移除失效覆盖层，不写无变化 stack
    func heal(validBookIds: Set<String>, validGroupIds: Set<String>, loading: Bool) {
        guard !loading else { return }
        let kept = stack.filter { route in
            switch route {
            case .bookDetail(let id): return validBookIds.contains(id)
            case .folder(let id): return validGroupIds.contains(id)
            default: return true
            }
        }
        if kept.count != stack.count {
            stack = kept
            if stack.count == 1 { miniBarVisible = true }
        }
    }

    /// 从当前缓存计算合法 id / groupId 做栈自愈
    func healAgainstLibrary(loading: Bool) {
        guard !loading else { return }
        let progress = SharedBookStore.shared.loadProgressMap()
        var validIds = Set<String>()
        var validGroups = Set<String>()
        for source in ["QUARK", "BAIDU", "LOCAL"] {
            let snapshot = SharedLibraryScanner.shared.libraryItems(
                sourceName: source,
                query: "",
                progressMap: progress
            )
            for item in snapshot.items where !item.isFolder && !item.bookId.isEmpty {
                validIds.insert(item.bookId)
            }
            validGroups.formUnion(snapshot.groupIds)
        }
        heal(validBookIds: validIds, validGroupIds: validGroups, loading: loading)
    }

    /// 手动刷新书单：互斥由 Kotlin DarwinLibraryScanner 保证，UI 同步 refreshing 状态
    func refreshBooks() {
        guard !refreshing else { return }
        refreshing = true
        errorSummary = ""
        let adapter = DarwinRefreshCallbackAdapter { [weak self] summary in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.refreshing = false
                self.refreshTick += 1
                self.errorSummary = summary
                self.healAgainstLibrary(loading: false)
            }
        }
        refreshCallback = adapter
        SharedLibraryScanner.shared.refreshBooks(callback: adapter)
    }

    func showToast(_ message: String) {
        toast = message
    }
}
