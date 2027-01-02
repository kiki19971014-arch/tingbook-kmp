import Foundation
import TingBookShared

/// 动态凭据 Provider：每次 current() 从 Keychain + P3 PlaybackCredentials 镜像实时读取，禁止启动快照。
final class DarwinCredentialsProvider: NSObject, RemoteCredentialsProvider {
    func current() -> RemoteCredentials {
        let kc = KeychainStore.shared
        let quark = kc.string(for: "quark_cookie") ?? ""
        let baidu = kc.string(for: "baidu_cookie") ?? ""
        let user = kc.string(for: "webdav_user") ?? ""
        let pass = kc.string(for: "webdav_pass") ?? ""
        return DarwinPlatformRegistration.shared.makeRemoteCredentials(
            quarkCookie: quark,
            baiduCookie: baidu,
            webDavUser: user,
            webDavPass: pass
        )
    }

    func updateQuarkCookie(cookie: String) {
        guard !cookie.isEmpty else { return }
        KeychainStore.shared.set(cookie, for: "quark_cookie")
        DarwinPlatformRegistration.shared.updateQuarkCookieMirror(cookie: cookie)
    }
}

/// App 级启动引导：注册 6 个存储 namespace、FileGateway、凭据 Provider 并构造 P4 协调器。
final class DarwinBootstrap {
    static let shared = DarwinBootstrap()

    private(set) var coordinator: PlaybackCoordinator?
    private(set) var sink: VlcKitEngineSink?
    private(set) var audioSession = AudioSessionManager()
    private(set) var nowPlaying = NowPlayingController()
    private var settingsCancel: SharedCancelHandle?

    private init() {}

    func register() {
        DarwinPlatformRegistration.shared.register()
        DarwinPlatformRegistration.shared.registerCredentialsProvider(provider: DarwinCredentialsProvider())

        // Keychain → P3 镜像同步（动态 Provider 为唯一读取来源）
        let kc = KeychainStore.shared
        DarwinPlatformRegistration.shared.saveCredentialSnapshot(
            quarkCookie: kc.string(for: "quark_cookie") ?? "",
            baiduCookie: kc.string(for: "baidu_cookie") ?? ""
        )

        let engineSink = VlcKitEngineSink()
        sink = engineSink
        let playbackCoordinator = DarwinPlatformRegistration.shared.createPlaybackCoordinator(sink: engineSink)
        coordinator = playbackCoordinator
        engineSink.coordinator = playbackCoordinator

        audioSession.configure(audioFocusEnabled: DarwinPlatformRegistration.shared.settingsBoolean(
            key: "audio_focus",
            default: true
        ))

        let callback = SettingsSnapshotCallbackAdapter { [weak self] _, _, audioFocus, _, _, _, _, _ in
            self?.audioSession.configure(audioFocusEnabled: audioFocus)
        }
        settingsCancel = DarwinPlatformRegistration.shared.observeSettingsFlows(callback: callback)
    }

    func flushProgress() {
        pumpOnMain(SharedEvents.shared.flushProgress())
    }
}
