import Foundation
import SwiftUI
import TingBookShared

/// P6 §5.2 播放状态双通道订阅：snapshot 驱动整页，tick 仅驱动进度条/播放键局部刷新。
final class PlaybackStateStore: ObservableObject {
    @Published var snapshot: DarwinPlaybackSnapshot = DarwinPlaybackBridge.shared.currentSnapshot()
    @Published var positionMs: Int64 = 0
    @Published var durationMs: Int64 = 0
    @Published var isPlaying: Bool = false
    @Published var loading: Bool = false
    @Published var error: String? = nil
    @Published var sleepModeName: String = "OFF"
    @Published var sleepEpisodesLeft: Int32 = 0
    @Published var sleepRemainingMs: Int64 = 0

    private var snapshotCancel: CancelHandle?
    private var tickCancel: CancelHandle?
    private var snapshotAdapter: DarwinPlaybackSnapshotCallbackAdapter?
    private var tickAdapter: DarwinPlaybackTickCallbackAdapter?

    init() {
        let initial = DarwinPlaybackBridge.shared.currentSnapshot()
        snapshot = initial
        positionMs = initial.positionMs
        durationMs = initial.durationMs
        isPlaying = initial.isPlaying
        loading = initial.loading
        error = initial.error
        sleepModeName = initial.sleepModeName
        sleepEpisodesLeft = initial.sleepEpisodesLeft
        sleepRemainingMs = initial.sleepRemainingMs

        let snap = DarwinPlaybackSnapshotCallbackAdapter { [weak self] value in
            DispatchQueue.main.async {
                self?.applySnapshot(value)
            }
        }
        let tick = DarwinPlaybackTickCallbackAdapter { pos, dur, playing, isLoading, err, mode, eps, remain in
            DispatchQueue.main.async {
                guard let self = self else { return }
                self.positionMs = pos
                self.durationMs = dur
                self.isPlaying = playing
                self.loading = isLoading
                self.error = err
                self.sleepModeName = mode
                self.sleepEpisodesLeft = eps
                self.sleepRemainingMs = remain
            }
        }
        snapshotAdapter = snap
        tickAdapter = tick
        snapshotCancel = DarwinPlaybackBridge.shared.subscribeSnapshot(callback: snap)
        tickCancel = DarwinPlaybackBridge.shared.subscribeTick(callback: tick)
    }

    deinit {
        snapshotCancel?.cancel()
        tickCancel?.cancel()
    }

    private func applySnapshot(_ value: DarwinPlaybackSnapshot) {
        snapshot = value
        positionMs = value.positionMs
        durationMs = value.durationMs
        isPlaying = value.isPlaying
        loading = value.loading
        error = value.error
        sleepModeName = value.sleepModeName
        sleepEpisodesLeft = value.sleepEpisodesLeft
        sleepRemainingMs = value.sleepRemainingMs
    }

    var currentTrack: Track? { snapshot.currentTrack }
    var currentIndex: Int { Int(snapshot.currentIndex) }
    var playlist: [Track] { snapshot.playlist }
    var speed: Float { snapshot.speed }
    var hasTrack: Bool { snapshot.currentTrack != nil }
    var sleepText: String {
        switch sleepModeName {
        case "EPISODES": return "剩 \(sleepEpisodesLeft) 集"
        case "MINUTES": return "剩 \(max(0, (sleepRemainingMs + 999) / 1000 / 60)) 分钟"
        case "CURRENT_EPISODE": return "本集结束"
        default: return "定时"
        }
    }
}
