import SwiftUI
import TingBookShared

/// P6 T04 跳片头片尾设置弹窗：仅对本书生效 + 开关 + 0–300s 滑块/±1s 精调 + 保存
struct SkipMenuSheet: View {
    @EnvironmentObject private var playback: PlaybackStateStore
    let onDismiss: () -> Void

    @State private var bookOnly = true
    @State private var introEnabled = true
    @State private var introSeconds: Int = 45
    @State private var outroEnabled = true
    @State private var outroSeconds: Int = 30

    var body: some View {
        ZStack {
            Color.black.opacity(0.45)
                .edgesIgnoringSafeArea(.all)
                .onTapGesture(perform: onDismiss)
            VStack(alignment: .leading, spacing: 12) {
                Text("跳过片头片尾").font(.headline)
                Toggle("仅对本书生效", isOn: $bookOnly)

                Divider()
                Toggle("跳过片头", isOn: $introEnabled)
                HStack {
                    Text("片头 \(introSeconds) 秒").font(.subheadline)
                    Spacer()
                    Button("-1s") { introSeconds = max(0, introSeconds - 1) }
                    Button("+1s") { introSeconds = min(300, introSeconds + 1) }
                }
                Slider(value: Binding(
                    get: { Double(introSeconds) },
                    set: { introSeconds = Int($0.rounded()) }
                ), in: 0...300, step: 5)
                    .disabled(!introEnabled)

                Divider()
                Toggle("跳过片尾", isOn: $outroEnabled)
                HStack {
                    Text("片尾 \(outroSeconds) 秒").font(.subheadline)
                    Spacer()
                    Button("-1s") { outroSeconds = max(0, outroSeconds - 1) }
                    Button("+1s") { outroSeconds = min(300, outroSeconds + 1) }
                }
                Slider(value: Binding(
                    get: { Double(outroSeconds) },
                    set: { outroSeconds = Int($0.rounded()) }
                ), in: 0...300, step: 5)
                    .disabled(!outroEnabled)

                HStack(spacing: 10) {
                    Button("保存") { save() }
                        .buttonStyle(PrimaryP6ButtonStyle())
                    Button("关闭") { onDismiss() }
                }
            }
            .padding()
            .background(Color(UIColor.systemBackground))
            .cornerRadius(14)
            .padding(.horizontal, 28)
        }
        .onAppear(perform: load)
    }

    private func load() {
        let settings = bookOnly
            ? (playback.snapshot.bookSkipOverride ?? playback.snapshot.globalSkip)
            : playback.snapshot.globalSkip
        introEnabled = settings.introEnabled
        introSeconds = Int(settings.introSeconds)
        outroEnabled = settings.outroEnabled
        outroSeconds = Int(settings.outroSeconds)
    }

    private func save() {
        let settings = SkipSettings(
            introEnabled: introEnabled,
            introSeconds: Int32(introSeconds),
            outroEnabled: outroEnabled,
            outroSeconds: Int32(outroSeconds)
        )
        if bookOnly {
            pumpOnMain(SharedEvents.shared.bookSkipOverride(settings: settings))
        } else {
            pumpOnMain(SharedEvents.shared.globalSkip(settings: settings))
        }
        onDismiss()
    }
}
