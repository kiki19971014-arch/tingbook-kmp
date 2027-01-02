import SwiftUI

/// P6 T04 兼容壳：旧播放页入口统一转发到 FullPlayerView，避免残留引用指向占位 UI。
struct PlayerView: View {
    var body: some View {
        FullPlayerView()
    }
}
