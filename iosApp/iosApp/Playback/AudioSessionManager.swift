import AVFoundation
import Foundation
import TingBookShared

/// 后台播放与音频独占（iOS 14+）：
/// - audioFocusEnabled=true → .playback 独占；false → .mixWithOthers
/// - VLCKit 初始化后必须重新 setCategory(.playback)
/// - 来电中断结束按播放意愿恢复；耳机拔出 → 泵 PauseActive
final class AudioSessionManager {
    private let session = AVAudioSession.sharedInstance()
    private var audioFocusEnabled = true
    private var interruptionShouldResume = false

    init() {
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleInterruption(_:)),
            name: AVAudioSession.interruptionNotification,
            object: session
        )
        NotificationCenter.default.addObserver(
            self,
            selector: #selector(handleRouteChange(_:)),
            name: AVAudioSession.routeChangeNotification,
            object: session
        )
    }

    deinit {
        NotificationCenter.default.removeObserver(self)
    }

    func configure(audioFocusEnabled: Bool) {
        self.audioFocusEnabled = audioFocusEnabled
        applyCategory()
    }

    func reapplyAfterVlcInit() {
        applyCategory()
    }

    private func applyCategory() {
        let options: AVAudioSession.CategoryOptions = audioFocusEnabled ? [] : [.mixWithOthers]
        do {
            try session.setCategory(.playback, mode: .default, options: options)
            try session.setActive(true, options: [])
        } catch {
            DarwinPlatformRegistration.shared.logDiagnostics(
                tag: "AudioSession",
                message: "setCategory/activate failed: \(error.localizedDescription)"
            )
        }
    }

    @objc private func handleInterruption(_ notification: Notification) {
        guard let raw = notification.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt,
              let type = AVAudioSession.InterruptionType(rawValue: raw) else { return }
        switch type {
        case .began:
            interruptionShouldResume = (DarwinBootstrap.shared.sink?.isPlaying ?? false)
        case .ended:
            if interruptionShouldResume {
                interruptionShouldResume = false
                DarwinBootstrap.shared.sink?.resumeAfterInterruption()
            }
        @unknown default:
            break
        }
    }

    @objc private func handleRouteChange(_ notification: Notification) {
        guard let raw = notification.userInfo?[AVAudioSessionRouteChangeReasonKey] as? UInt,
              let reason = AVAudioSession.RouteChangeReason(rawValue: raw) else { return }
        if reason == .oldDeviceUnavailable {
            pumpOnMain(SharedEvents.shared.pauseActive())
        }
    }
}
