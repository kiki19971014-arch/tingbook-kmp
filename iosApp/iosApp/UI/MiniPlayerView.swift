import SwiftUI
import TingBookShared

/// P6 T03 迷你播放条：当前章节名 / 书名 + 上一集 / 播放暂停 / 下一集，点击推入全屏播放器
struct MiniPlayerView: View {
    @EnvironmentObject private var root: RootCoordinator
    @EnvironmentObject private var playback: PlaybackStateStore
    @EnvironmentObject private var theme: ThemePalette

    var body: some View {
        HStack(spacing: 10) {
            Button(action: { root.push(.player) }) {
                HStack(spacing: 8) {
                    Image(systemName: "headphones.circle.fill")
                        .font(.title2)
                        .foregroundColor(theme.accent)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(playback.currentTrack?.title ?? "正在播放")
                            .font(.subheadline)
                            .lineLimit(1)
                        Text(playback.currentTrack?.bookTitle ?? "")
                            .font(.caption2)
                            .foregroundColor(.secondary)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(PlainButtonStyle())

            Button(action: { pumpOnMain(SharedEvents.shared.previous()) }) {
                Image(systemName: "backward.end.fill").font(.system(size: 18))
            }
            Button(action: { pumpOnMain(SharedEvents.shared.togglePlay()) }) {
                Image(systemName: playback.isPlaying ? "pause.circle.fill" : "play.circle.fill")
                    .font(.system(size: 26))
                    .foregroundColor(theme.accent)
            }
            Button(action: { pumpOnMain(SharedEvents.shared.next()) }) {
                Image(systemName: "forward.end.fill").font(.system(size: 18))
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(theme.surface)
        .overlay(Rectangle().fill(Color.gray.opacity(0.2)).frame(height: 0.5), alignment: .top)
    }
}
