import SwiftUI
import TingBookShared

/// 播放页：P4 PlaybackCoordinator 事件入口 + VlcOptions 单引擎 + 睡眠/跳片头片尾/倍速。
struct PlayerView: View {
    @Environment(\.presentationMode) private var presentation
    @State private var title = "未播放"
    @State private var bookTitle = ""
    @State private var speed: Float = 1.0
    @State private var isPlaying = false
    @State private var sleepNote = "睡眠：关闭"
    @State private var errorMessage = ""

    var body: some View {
        VStack(spacing: 16) {
            Text(title).font(.title2).lineLimit(2)
            Text(bookTitle).font(.subheadline).foregroundColor(.secondary)

            if !errorMessage.isEmpty {
                Text(errorMessage).font(.caption).foregroundColor(.red)
            }

            HStack(spacing: 20) {
                Button("上一集") { pumpOnMain(SharedEvents.shared.previous()) }
                Button(isPlaying ? "暂停" : "播放") {
                    pumpOnMain(SharedEvents.shared.togglePlay())
                    isPlaying.toggle()
                }
                Button("下一集") { pumpOnMain(SharedEvents.shared.next()) }
            }

            HStack(spacing: 12) {
                Button("跳片头") { pumpOnMain(SharedEvents.shared.skipIntro()) }
                Button("跳片尾") { pumpOnMain(SharedEvents.shared.skipOutro()) }
                Button("重播本集") { pumpOnMain(SharedEvents.shared.replayCurrent()) }
            }

            HStack {
                Text("倍速")
                ForEach([0.75, 1.0, 1.25, 1.5, 2.0], id: \.self) { value in
                    Button(String(format: "%.2g", value)) {
                        speed = Float(value)
                        pumpOnMain(SharedEvents.shared.speed(speed: speed))
                    }
                }
            }

            VStack(spacing: 8) {
                Text(sleepNote).font(.caption)
                HStack(spacing: 12) {
                    Button("本集睡") {
                        pumpOnMain(SharedEvents.shared.sleepCurrentEpisode())
                        sleepNote = "睡眠：播完本集"
                    }
                    Button("15 分钟") {
                        let now = Int64(Date().timeIntervalSince1970 * 1000.0)
                        pumpOnMain(SharedEvents.shared.sleepMinutes(minutes: 15, nowMs: now))
                        sleepNote = "睡眠：15 分钟"
                    }
                    Button("3 集") {
                        pumpOnMain(SharedEvents.shared.sleepEpisodes(n: 3))
                        sleepNote = "睡眠：3 集"
                    }
                    Button("取消") {
                        pumpOnMain(SharedEvents.shared.cancelSleep())
                        sleepNote = "睡眠：关闭"
                    }
                }
            }

            Button("换链重试") { pumpOnMain(SharedEvents.shared.retryResolve()) }
            Spacer()
        }
        .padding()
        .navigationBarTitle("播放", displayMode: .inline)
        .onAppear {
            let state = DarwinBootstrap.shared.coordinator?.state
            let index = Int(state?.currentIndex ?? 0)
            let tracks = state?.playlist ?? []
            if tracks.indices.contains(index) {
                title = tracks[index].title
                bookTitle = tracks[index].bookTitle
            }
            isPlaying = state?.isPlaying ?? false
        }
    }
}
