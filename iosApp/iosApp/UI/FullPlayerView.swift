import SwiftUI
import TingBookShared

/// P6 T04 全屏播放界面：封面顶组合书名 + 固定 28pt 定时徽标 + 封面 + 章节名 + 五键 + 五项功能条
/// 对齐 Android FullPlayerScreen；所有事件经 pumpOnMain，媒体选项仅经 VlcOptions 门面。
struct FullPlayerView: View {
    @EnvironmentObject private var root: RootCoordinator
    @EnvironmentObject private var playback: PlaybackStateStore
    @EnvironmentObject private var theme: ThemePalette
    @State private var showChapters = false
    @State private var showSleep = false
    @State private var showSkip = false
    @State private var showSpeed = false
    @State private var showErrorAlert = false

    private let speeds: [Float] = [0.75, 1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0]

    private var currentTrack: Track? { playback.currentTrack }
    private var coverBookTitle: String {
        guard let track = currentTrack else { return "" }
        if let book = SharedLibraryScanner.shared.cachedBooks().first(where: { $0.id == track.bookId }),
           !book.title.isEmpty {
            return book.title
        }
        return track.bookTitle
    }
    private var coverPath: String {
        guard let track = currentTrack else { return "" }
        return SharedLibraryScanner.shared.cachedBooks()
            .first(where: { $0.id == track.bookId })?.cover ?? ""
    }
    private var speedText: String {
        let s = playback.speed
        return s == floor(s) ? String(format: "%.0fx", s) : String(format: "%.2gx", s)
    }

    var body: some View {
        NavigationView {
            ZStack {
                VStack(alignment: .center, spacing: 8) {
                    Text(coverBookTitle)
                        .font(.headline)
                        .lineLimit(2)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity, minHeight: 40)

                    // 固定 28pt 占位：开关定时不引起布局跳动
                    Rectangle()
                        .fill(Color.clear)
                        .frame(height: 28)
                        .overlay(
                            Group {
                                if playback.sleepModeName != "OFF" {
                                    HStack(spacing: 4) {
                                        Image(systemName: "bed.double.fill").font(.system(size: 11))
                                        Text(sleepBadgeText).font(.caption2).lineLimit(1)
                                    }
                                    .foregroundColor(theme.accent)
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 4)
                                    .background(theme.accent.opacity(0.12))
                                    .clipShape(Capsule())
                                }
                            }
                        )

                    BookCoverView(coverPath: coverPath, isFolder: false, accent: theme.accent)
                        .frame(width: min(UIScreen.main.bounds.width - 72, 220),
                               height: min(UIScreen.main.bounds.width - 72, 220))
                        .padding(.bottom, 4)

                    Text(currentTrack?.title ?? "未播放")
                        .font(.headline)
                        .lineLimit(2)
                        .multilineTextAlignment(.center)
                        .frame(maxWidth: .infinity, minHeight: 44)

                    PlayerTransportBar()
                        .padding(.horizontal, 8)

                    HStack(spacing: 0) {
                        playerTool(icon: nil, label: "倍速", value: speedText) { showSpeed = true }
                        playerTool(icon: "timer", label: "定时", value: nil) { showSleep = true }
                        playerTool(icon: "forward.end.alt", label: "跳头尾", value: nil) { showSkip = true }
                        playerTool(icon: "arrow.counterclockwise", label: "重播", value: nil) {
                            pumpOnMain(SharedEvents.shared.replayCurrent())
                        }
                        playerTool(icon: "list.bullet", label: "选集", value: nil) { showChapters = true }
                    }
                    .padding(.vertical, 10)
                    .background(theme.surface)
                    .cornerRadius(18)
                }
                .padding(.horizontal, 20)
                .padding(.vertical, 12)

                if playback.loading && playback.error == nil {
                    VStack(spacing: 10) {
                        ProgressView()
                        Text("正在准备播放地址…").font(.caption).foregroundColor(.secondary)
                    }
                    .padding(20)
                    .background(theme.surface)
                    .cornerRadius(12)
                }
            }
            .navigationBarTitle("播放", displayMode: .inline)
            .navigationBarItems(trailing: Button("收起") { root.pop() })
        }
        .actionSheet(isPresented: $showSpeed) {
            let items: [ActionSheet.Button] = speeds.map { value in
                ActionSheet.Button.default(Text(speedLabel(value))) {
                    pumpOnMain(SharedEvents.shared.speed(speed: value))
                }
            }
            return ActionSheet(
                title: Text("倍速"),
                buttons: items + [.cancel(Text("取消"))]
            )
        }
        .alert(isPresented: $showErrorAlert) {
            Alert(
                title: Text("播放失败"),
                message: Text(playback.error ?? ""),
                primaryButton: .default(Text("重试换链")) {
                    pumpOnMain(SharedEvents.shared.retryResolve())
                },
                secondaryButton: .default(Text("知道了")) {
                    pumpOnMain(SharedEvents.shared.clearError())
                }
            )
        }
        .onChange(of: playback.error) { value in
            showErrorAlert = value != nil && !value!.isEmpty
        }
        .onAppear {
            showErrorAlert = playback.error != nil && !(playback.error ?? "").isEmpty
        }
        .overlay(
            Group {
                if showChapters {
                    ChapterListSheet { showChapters = false }
                }
                if showSleep {
                    SleepTimerDialog { showSleep = false }
                }
                if showSkip {
                    SkipMenuSheet { showSkip = false }
                }
            }
        )
    }

    private var sleepBadgeText: String {
        switch playback.sleepModeName {
        case "EPISODES": return "再听 \(playback.sleepEpisodesLeft) 集后暂停"
        case "MINUTES": return "剩余 \(formatPlayerTime(playback.sleepRemainingMs)) 关闭"
        case "CURRENT_EPISODE": return "播完本集后停止"
        default: return ""
        }
    }

    private func speedLabel(_ value: Float) -> String {
        value == floor(value) ? String(format: "%.0fx", value) : String(format: "%.2gx", value)
    }

    private func playerTool(
        icon: String?,
        label: String,
        value: String?,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            VStack(spacing: 4) {
                if let icon = icon {
                    Image(systemName: icon).font(.system(size: 18))
                } else {
                    Text(value ?? "").font(.system(size: 15, weight: .medium))
                }
                Text(label).font(.caption2)
            }
            .foregroundColor(.primary)
            .frame(maxWidth: .infinity, minHeight: 48)
            .contentShape(Rectangle())
        }
        .buttonStyle(PlainButtonStyle())
    }
}
