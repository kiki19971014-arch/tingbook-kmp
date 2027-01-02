import SwiftUI
import TingBookShared

/// P6 T04 细轨道进度条：拖动期间只改本地预览不 seekTo，松手才发 seekTo + 1.5s committed 兜底。
/// 仅本视图订阅 playback.positionMs，避免 400ms tick 触发整页重组。
struct PlayerProgressBar: View {
    @EnvironmentObject private var playback: PlaybackStateStore
    @EnvironmentObject private var theme: ThemePalette
    @State private var dragFraction: CGFloat?
    @State private var committedMs: Int64?

    private let commitTimeout: TimeInterval = 1.5

    private var durationMs: Int64 { max(0, playback.durationMs) }

    var body: some View {
        VStack(spacing: 6) {
            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Rectangle()
                        .fill(Color.primary.opacity(0.12))
                        .frame(height: dragFraction == nil ? 3 : 5)
                    Rectangle()
                        .fill(theme.accent)
                        .frame(width: geo.size.width * currentFraction(width: geo.size.width),
                               height: dragFraction == nil ? 3 : 5)
                    Circle()
                        .fill(theme.accent)
                        .frame(width: 10, height: 10)
                        .offset(x: geo.size.width * currentFraction(width: geo.size.width) - 5)
                }
                .frame(height: 18)
                .contentShape(Rectangle())
                .gesture(
                    DragGesture(minimumDistance: 0)
                        .onChanged { value in
                            let width = max(1, geo.size.width)
                            dragFraction = min(max(value.location.x / width, 0), 1)
                        }
                        .onEnded { value in
                            let width = max(1, geo.size.width)
                            let frac = min(max(value.location.x / width, 0), 1)
                            dragFraction = nil
                            let target = Int64(Double(durationMs) * Double(frac))
                            committedMs = target
                            pumpOnMain(SharedEvents.shared.seekTo(ms: target))
                            DispatchQueue.main.asyncAfter(deadline: .now() + commitTimeout) {
                                if committedMs == target { committedMs = nil }
                            }
                        }
                )
            }
            .frame(height: 18)

            HStack {
                Text(formatPlayerTime(previewMs()))
                Spacer()
                Text(formatPlayerTime(durationMs))
            }
            .font(.caption2)
            .foregroundColor(.secondary)
        }
    }

    private func currentFraction(width: CGFloat) -> CGFloat {
        let w = max(1, width)
        let duration = durationMs
        if let drag = dragFraction { return drag }
        if let committed = committedMs, duration > 0 {
            return CGFloat(min(max(Double(committed) / Double(duration), 0), 1))
        }
        if duration > 0 {
            return CGFloat(min(max(Double(playback.positionMs) / Double(duration), 0), 1))
        }
        return 0
    }

    private func previewMs() -> Int64 {
        if let drag = dragFraction { return Int64(Double(durationMs) * Double(drag)) }
        if let committed = committedMs { return committed }
        return playback.positionMs
    }
}

func formatPlayerTime(_ ms: Int64) -> String {
    let total = max(0, ms / 1000)
    let hours = total / 3600
    let minutes = (total % 3600) / 60
    let seconds = total % 60
    if hours > 0 {
        return String(format: "%d:%02d:%02d", hours, minutes, seconds)
    }
    return String(format: "%02d:%02d", minutes, seconds)
}
