import Foundation
import TingBookShared

/// 动态凭据 Provider：每次 current() 从 Keychain + P3 PlaybackCredentials 镜像实时读取，禁止启动快照。
final class DarwinCredentialsProvider: NSObject, TBSRemoteCredentialsProvider {
    func current() -> TBSRemoteCredentials {
        let kc = KeychainStore.shared
        let quark = kc.string(for: "quark_cookie") ?? ""
        let baidu = kc.string(for: "baidu_cookie") ?? ""
        let user = kc.string(for: "webdav_user") ?? ""
        let pass = kc.string(for: "webdav_pass") ?? ""
        return DarwinPlatformRegistration.makeRemoteCredentials(
            quarkCookie: quark,
            baiduCookie: baidu,
            webDavUser: user,
            webDavPass: pass
        )
    }

    func updateQuarkCookie(_ cookie: String) {
        guard !cookie.isEmpty else { return }
        KeychainStore.shared.set(cookie, for: "quark_cookie")
        DarwinPlatformRegistration.updateQuarkCookieMirror(cookie: cookie)
    }
}

/// App 级启动引导：注册 6 个存储 namespace、FileGateway、凭据 Provider 并构造 P4 协调器。
final class DarwinBootstrap {
    static let shared = DarwinBootstrap()

    private(set) var coordinator: TBSPlaybackCoordinator?
    private(set) var sink: VlcKitEngineSink?
    private(set) var audioSession = AudioSessionManager()
    private(set) var nowPlaying = NowPlayingController()
    private var settingsCancel: SharedCancelHandle?

    private init() {}

    func register() {
        DarwinPlatformRegistration.register()
        DarwinPlatformRegistration.registerCredentialsProvider(DarwinCredentialsProvider())

        // Keychain → P3 镜像同步（动态 Provider 为唯一读取来源）
        let kc = KeychainStore.shared
        DarwinPlatformRegistration.saveCredentialSnapshot(
            quarkCookie: kc.string(for: "quark_cookie") ?? "",
            baiduCookie: kc.string(for: "baidu_cookie") ?? ""
        )

        let engineSink = VlcKitEngineSink()
        sink = engineSink
        let playbackCoordinator = DarwinPlatformRegistration.createPlaybackCoordinator(sink: engineSink)
        coordinator = playbackCoordinator
        engineSink.coordinator = playbackCoordinator

        audioSession.configure(audioFocusEnabled: DarwinPlatformRegistration.settingsBoolean(
            key: "audio_focus",
            default: true,
            commit: false
        ))

        settingsCancel = DarwinPlatformRegistration.observeSettingsFlows { [weak self] _, _, audioFocus, _, _, _, _, _ in
            self?.audioSession.configure(audioFocusEnabled: audioFocus)
        }
    }

    func flushProgress() {
        pumpOnMain(SharedEvents.flushProgress())
    }
}
