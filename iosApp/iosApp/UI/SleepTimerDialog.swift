import SwiftUI
import TingBookShared

/// P6 T04 定时关闭弹窗：按集数 1–10 / 按时间 5–180 分钟 / 本集结束 / 取消定时
struct SleepTimerDialog: View {
    let onDismiss: () -> Void
    @State private var episodes: Int = 3
    @State private var minutes: Int = 30

    var body: some View {
        ZStack {
            Color.black.opacity(0.45)
                .edgesIgnoringSafeArea(.all)
                .onTapGesture(perform: onDismiss)
            VStack(alignment: .leading, spacing: 14) {
                Text("定时关闭").font(.headline)
                Divider()

                HStack {
                    Stepper("按集数：\(episodes) 集", value: $episodes, in: 1...10)
                }
                Button("按集数定时") {
                    pumpOnMain(SharedEvents.shared.sleepEpisodes(n: Int32(episodes)))
                    onDismiss()
                }
                .buttonStyle(PrimaryP6ButtonStyle())

                Divider()
                HStack {
                    Stepper("按时间：\(minutes) 分钟", value: $minutes, in: 5...180, step: 5)
                }
                Button("按时间定时") {
                    let now = Int64(Date().timeIntervalSince1970 * 1000.0)
                    pumpOnMain(SharedEvents.shared.sleepMinutes(minutes: Int32(minutes), nowMs: now))
                    onDismiss()
                }
                .buttonStyle(PrimaryP6ButtonStyle())

                Divider()
                HStack(spacing: 10) {
                    Button("播完本集停止") {
                        pumpOnMain(SharedEvents.shared.sleepCurrentEpisode())
                        onDismiss()
                    }
                    Spacer()
                    Button("取消定时") {
                        pumpOnMain(SharedEvents.shared.cancelSleep())
                        onDismiss()
                    }
                    .foregroundColor(.red)
                }
                Button("关闭", action: onDismiss)
                    .frame(maxWidth: .infinity)
            }
            .padding()
            .background(Color(UIColor.systemBackground))
            .cornerRadius(14)
            .padding(.horizontal, 28)
        }
    }
}
