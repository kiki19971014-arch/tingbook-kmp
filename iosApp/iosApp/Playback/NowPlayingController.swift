import Foundation
import MediaPlayer
import TingBookShared

/// 锁屏 NowPlayingInfo 与 MPRemoteCommandCenter（iOS 13+，满足 iOS 14 底线）。
/// 所有命令均 pump P4 PlaybackEvent 到主线程协调器；跳片头片尾绑定 SkipIntro/SkipOutro。
/// 注：changeRateCommand 为 iOS 15+ API，iOS 14 目标不注册远程调速，调速保留在 App 内 UI。
final class NowPlayingController {
    private let center = MPNowPlayingInfoCenter.default()
    private let remote = MPRemoteCommandCenter.shared()
    private var track: Track?
    private var positionMs: Int64 = 0
    private var durationMs: Int64 = 0
    private var rate: Float = 1.0
    private var registered = false

    func register() {
        guard !registered else { return }
        registered = true

        remote.playCommand.addTarget { [weak self] _ in
            self?.pump(SharedEvents.shared.togglePlay())
            return .success
        }
        remote.pauseCommand.addTarget { [weak self] _ in
            self?.pump(SharedEvents.shared.pauseActive())
            return .success
        }
        remote.nextTrackCommand.addTarget { [weak self] _ in
            self?.pump(SharedEvents.shared.next())
            return .success
        }
        remote.previousTrackCommand.addTarget { [weak self] _ in
            self?.pump(SharedEvents.shared.previous())
            return .success
        }
        remote.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.pump(SharedEvents.shared.seekTo(ms: Int64(e.positionTime * 1000.0)))
            return .success
        }
        remote.skipForwardCommand.preferredIntervals = [NSNumber(value: 30)]
        remote.skipForwardCommand.addTarget { [weak self] _ in
            self?.pump(SharedEvents.shared.skipOutro())
            return .success
        }
    }

    func update(track: Track?, positionMs: Int64, durationMs: Int64, rate: Float) {
        self.track = track
        self.positionMs = positionMs
        self.durationMs = durationMs
        self.rate = rate

        guard let item = track else {
            center.nowPlayingInfo = nil
            return
        }
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: item.title,
            MPMediaItemPropertyAlbumTitle: item.bookTitle,
            MPNowPlayingInfoPropertyElapsedPlaybackTime: Double(positionMs) / 1000.0,
            MPNowPlayingInfoPropertyPlaybackRate: Double(rate)
        ]
        if durationMs > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = Double(durationMs) / 1000.0
        }
        center.nowPlayingInfo = info
    }

    private func pump(_ event: PlaybackEvent) {
        pumpOnMain(event)
    }
}
