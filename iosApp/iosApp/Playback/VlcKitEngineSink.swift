import Foundation
import MobileVLCKit
import TingBookShared

/// P4 EngineSink 的 iOS 单引擎实现（全量 MobileVLCKit，无 AVPlayer）。
/// - 媒体选项唯一来源：P1 VlcOptions（经 DarwinPlatformRegistration 门面），Swift 绝不拼 ":http-*"
/// - 所有引擎回调主线程泵入 PlaybackCoordinator.onEvent
/// - 错误只泵 EngineError / 日志，不自动重试、不清登录缓存
final class VlcKitEngineSink: NSObject, EngineSink {
    private let player: VLCMediaPlayer
    private var tracks: [Track] = []
    private var currentIndex: Int = 0
    private var pollTimer: Timer?
    private var wantsPlayback = false
    private var lastError = ""
    weak var coordinator: PlaybackCoordinator?

    override init() {
        self.player = VLCMediaPlayer(options: DarwinPlatformRegistration.shared.libVlcOptions())
        super.init()
        registerNotifications()
        startPolling()
        DarwinBootstrap.shared.audioSession.reapplyAfterVlcInit()
        DarwinBootstrap.shared.nowPlaying.register()
    }

    deinit {
        pollTimer?.invalidate()
        NotificationCenter.default.removeObserver(self)
        player.stop()
    }

    var isPlaying: Bool {
        player.state == .playing || wantsPlayback
    }

    func resumeAfterInterruption() {
        play()
    }

    // MARK: - EngineSink

    func loadPlaylist(command: PlaybackCommandLoadPlaylist) {
        tracks = SharedCommands.shared.loadPlaylistTracks(command: command)
        let start = Int(SharedCommands.shared.loadPlaylistStartIndex(command: command))
        let resumeMs = SharedCommands.shared.loadPlaylistResumeMs(command: command)
        let keepPlaying = SharedCommands.shared.loadPlaylistKeepPlaying(command: command)
        currentIndex = tracks.isEmpty ? 0 : max(0, min(start, tracks.count - 1))
        loadCurrent(resumeMs: resumeMs, autoPlay: keepPlaying)
        if currentIndex < tracks.count {
            pumpOnMain(SharedEvents.shared.transition(newIndex: Int32(currentIndex)))
            pumpOnMain(SharedEvents.shared.ready(positionMs: resumeMs, durationMs: currentDurationMs()))
        }
    }

    func seekTo(command: PlaybackCommandSeekTo) {
        let positionMs = SharedCommands.shared.seekToPositionMs(command: command)
        seekInternal(ms: positionMs)
        let keepPlaying = SharedCommands.shared.seekToKeepPlaying(command: command)
        if keepPlaying { play() }
    }

    func replaceItems(command: PlaybackCommandReplaceItems) {
        let indices = SharedCommands.shared.replaceItemsIndices(command: command)
        let newTracks = SharedCommands.shared.replaceItemsTracks(command: command)
        for (offset, index) in indices.enumerated() {
            guard offset < newTracks.count, tracks.indices.contains(Int(truncating: index)) else { continue }
            tracks[Int(truncating: index)] = newTracks[offset]
        }
        if tracks.indices.contains(currentIndex) && indices.contains(where: { $0.intValue == Int32(currentIndex) }) {
            let current = tracks[currentIndex]
            loadCurrent(resumeMs: 0, autoPlay: wantsPlayback)
            DarwinPlatformRegistration.shared.logDiagnostics(tag: "VLC", message: "replaced current \(current.title)")
        }
    }

    func pause(reason: PlaybackCommandPauseReason) {
        wantsPlayback = false
        player.pause()
        let name = SharedCommands.shared.pauseReasonName(reason: reason)
        DarwinPlatformRegistration.shared.logDiagnostics(tag: "VLC", message: "pause reason=\(name)")
    }

    func play() {
        wantsPlayback = true
        if player.media == nil && tracks.indices.contains(currentIndex) {
            loadCurrent(resumeMs: 0, autoPlay: true)
        } else {
            player.play()
        }
        DarwinBootstrap.shared.audioSession.reapplyAfterVlcInit()
        pumpOnMain(SharedEvents.shared.playingChanged(isPlaying: true))
    }

    func setSpeed(speed: Float) {
        player.rate = speed
    }

    func setAudioFocus(enabled: Bool) {
        DarwinBootstrap.shared.audioSession.configure(audioFocusEnabled: enabled)
    }

    func clearError() {
        lastError = ""
    }

    func onError(message: String) {
        lastError = message
        DarwinPlatformRegistration.shared.logDiagnostics(tag: "VLC", message: "engine error: \(message)")
    }

    // MARK: - VLC 引擎驱动

    private func registerNotifications() {
        let center = NotificationCenter.default
        center.addObserver(
            self,
            selector: #selector(handleStateChanged),
            name: Notification.Name(rawValue: "VLCMediaPlayerStateChanged"),
            object: player
        )
        center.addObserver(
            self,
            selector: #selector(handleEndReached),
            name: Notification.Name(rawValue: "VLCMediaPlayerEndReached"),
            object: player
        )
        center.addObserver(
            self,
            selector: #selector(handleEncounteredError),
            name: Notification.Name(rawValue: "VLCMediaPlayerEncounteredError"),
            object: player
        )
    }

    @objc private func handleStateChanged() {
        let playing = player.state == .playing
        pumpOnMain(SharedEvents.shared.playingChanged(isPlaying: playing))
    }

    @objc private func handleEndReached() {
        let oldIndex = currentIndex
        pumpOnMain(SharedEvents.shared.completed(index: Int32(oldIndex)))
        let nextIndex = oldIndex + 1
        guard tracks.indices.contains(nextIndex) else {
            wantsPlayback = false
            return
        }
        currentIndex = nextIndex
        // 无 transition reason，对齐 P4 四入口与 v5.25 修复
        pumpOnMain(SharedEvents.shared.transition(newIndex: Int32(nextIndex)))
        loadCurrent(resumeMs: 0, autoPlay: wantsPlayback)
    }

    @objc private func handleEncounteredError() {
        onError(message: "VLCMediaPlayerEncounteredError")
        pumpOnMain(SharedEvents.shared.error(message: lastError, placeholderNetworkFailure: false))
    }

    private func startPolling() {
        pollTimer = Timer.scheduledTimer(withTimeInterval: 0.4, repeats: true) { [weak self] _ in
            guard let self = self else { return }
            guard self.player.state == .playing || self.wantsPlayback else { return }
            // VLCTime.value 单位为毫秒（NSNumber）
            let pos = self.player.time.value?.int64Value ?? 0
            let dur = self.currentDurationMs()
            let now = Int64(Date().timeIntervalSince1970 * 1000.0)
            pumpOnMain(SharedEvents.shared.tick(positionMs: pos, durationMs: dur, nowMs: now))
            let current = self.tracks.indices.contains(self.currentIndex) ? self.tracks[self.currentIndex] : nil
            DarwinBootstrap.shared.nowPlaying.update(
                track: current,
                positionMs: pos,
                durationMs: dur,
                rate: self.player.rate
            )
        }
    }

    private func currentDurationMs() -> Int64 {
        Int64(player.media?.length.value?.int64Value ?? 0)
    }

    private func loadCurrent(resumeMs: Int64, autoPlay: Bool) {
        guard tracks.indices.contains(currentIndex) else {
            player.stop()
            player.media = nil
            return
        }
        let track = tracks[currentIndex]
        let url: URL? = track.path.hasPrefix("file://")
            ? URL(string: track.path)
            : (track.path.hasPrefix("/") ? URL(fileURLWithPath: track.path) : URL(string: track.path))
        guard let mediaUrl = url else {
            onError(message: "invalid track url: \(track.path)")
            pumpOnMain(SharedEvents.shared.error(message: lastError, placeholderNetworkFailure: false))
            return
        }
        let isLocal = track.source == .local || mediaUrl.isFileURL
        let options: [String] = isLocal ? vlcLocalOptions() : vlcNetworkOptions(track: track)
        let media = VLCMedia(url: mediaUrl)
        for option in options {
            media.addOption(option)
        }
        player.media = media
        if resumeMs > 0 {
            seekInternal(ms: resumeMs)
        }
        wantsPlayback = autoPlay
        if autoPlay {
            player.play()
        }
    }

    private func seekInternal(ms: Int64) {
        // VLCTime(number:) 单位为毫秒
        player.time = VLCTime(number: NSNumber(value: max(0, ms)))
    }
}
