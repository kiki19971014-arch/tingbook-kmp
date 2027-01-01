import Foundation
import MediaPlayer

/// 锁屏 NowPlayingInfo 与 MPRemoteCommandCenter（iOS 13+，满足 iOS 14 底线）。
/// 所有命令均 pump P4 PlaybackEvent 到主线程协调器；跳片头片尾绑定 SkipIntro/SkipOutro。
final class NowPlayingController {
    private let center = MPNowPlayingInfoCenter.default()
    private let remote = MPRemoteCommandCenter.shared()
    private var track: TBSTrack?
    private var positionMs: Int64 = 0
    private var durationMs: Int64 = 0
    private var rate: Float = 1.0
    private var registered = false

    func register() {
        guard !registered else { return }
        registered = true

        remote.playCommand.addTarget { [weak self] _ in
            self?.pump(.togglePlay())
            return .success
        }
        remote.pauseCommand.addTarget { [weak self] _ in
            self?.pump(.pauseActive())
            return .success
        }
        remote.nextTrackCommand.addTarget { [weak self] _ in
            self?.pump(.next())
            return .success
        }
        remote.previousTrackCommand.addTarget { [weak self] _ in
            self?.pump(.previous())
            return .success
        }
        remote.changePlaybackPositionCommand.addTarget { [weak self] event in
            guard let e = event as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.pump(.seekTo(ms: Int64(e.positionTime * 1000.0)))
            return .success
        }
        remote.changeRateCommand.addTarget { [weak self] event in
            guard let e = event as? MPChangeRateCommandEvent else { return .commandFailed }
            self?.pump(.speed(speed: e.playbackRate))
            return .success
        }
        remote.skipForwardCommand.preferredIntervals = [NSNumber(value: 30)]
        remote.skipForwardCommand.addTarget { [weak self] _ in
            self?.pump(.skipOutro())
            return .success
        }
    }

    func update(track: TBSTrack?, positionMs: Int64, durationMs: Int64, rate: Float) {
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

    private func pump(_ event: TBSPlaybackEvent) {
        pumpOnMain(event)
    }
}
