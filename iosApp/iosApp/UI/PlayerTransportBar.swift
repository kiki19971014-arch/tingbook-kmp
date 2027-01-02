import SwiftUI
import TingBookShared

/// P6 T04 五键控制 + 进度条：内部局部订阅 playback.tick，避免整页随 400ms tick 重组。
struct PlayerTransportBar: View {
    @EnvironmentObject private var playback: PlaybackStateStore
    @EnvironmentObject private var theme: ThemePalette

    var body: some View {
        VStack(spacing: 12) {
            PlayerProgressBar()

            HStack(spacing: 0) {
                Button(action: {
                    pumpOnMain(SharedEvents.shared.seekTo(ms: playback.positionMs - 15_000))
                }) {
                    Image(systemName: "gobackward.15").font(.system(size: 26))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                Button(action: { pumpOnMain(SharedEvents.shared.previous()) }) {
                    Image(systemName: "backward.end.fill").font(.system(size: 24))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                Button(action: { pumpOnMain(SharedEvents.shared.togglePlay()) }) {
                    Image(systemName: playback.isPlaying ? "pause.fill" : "play.fill")
                        .font(.system(size: 28))
                        .foregroundColor(.white)
                        .frame(width: 60, height: 60)
                        .background(theme.accent)
                        .clipShape(Circle())
                }
                Button(action: { pumpOnMain(SharedEvents.shared.next()) }) {
                    Image(systemName: "forward.end.fill").font(.system(size: 24))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                Button(action: {
                    pumpOnMain(SharedEvents.shared.seekTo(ms: playback.positionMs + 15_000))
                }) {
                    Image(systemName: "goforward.15").font(.system(size: 26))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
            }
            .foregroundColor(.primary)
        }
    }
}
