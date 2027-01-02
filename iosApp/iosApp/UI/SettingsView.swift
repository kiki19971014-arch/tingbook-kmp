import SwiftUI
import TingBookShared

/// 设置页：对齐 P3 SettingsKeys 19 key、跳过片头片尾、音频独占、清晰度/WiFi 预取与凭据清理。
struct SettingsView: View {
    @State private var serverUrl = ""
    @State private var username = ""
    @State private var password = ""
    @State private var rootPath = ""
    @State private var themeMode = "system"
    @State private var colorPalette = "classic"
    @State private var introEnabled = true
    @State private var introSeconds = 45
    @State private var outroEnabled = true
    @State private var outroSeconds = 30
    @State private var audioFocus = true
    @State private var prefetchWifi = true
    @State private var status = ""

    var body: some View {
        NavigationView {
            Form {
                Section(header: Text("WebDAV")) {
                    TextField("服务器地址", text: $serverUrl)
                    TextField("用户名", text: $username)
                    SecureField("密码", text: $password)
                    TextField("根路径", text: $rootPath)
                    Button("保存 WebDAV 配置") { saveWebDav() }
                }

                Section(header: Text("外观与播放")) {
                    Picker("主题", selection: $themeMode) {
                        Text("跟随系统").tag("system")
                        Text("浅色").tag("light")
                        Text("深色").tag("dark")
                    }
                    Picker("配色", selection: $colorPalette) {
                        Text("经典").tag("classic")
                        Text("森林").tag("forest")
                        Text("海洋").tag("ocean")
                    }
                    Toggle("音频独占", isOn: $audioFocus)
                    Toggle("WiFi 预取时长", isOn: $prefetchWifi)
                }

                Section(header: Text("片头片尾")) {
                    Toggle("跳过片头", isOn: $introEnabled)
                    Stepper("片头 \(introSeconds) 秒", value: $introSeconds, in: 0...300, step: 5)
                    Toggle("跳过片尾", isOn: $outroEnabled)
                    Stepper("片尾 \(outroSeconds) 秒", value: $outroSeconds, in: 0...300, step: 5)
                    Button("保存跳过设置") { saveSkip() }
                }

                Section(header: Text("凭据与缓存")) {
                    Button("清空夸克登录") {
                        KeychainStore.shared.remove(for: "quark_cookie")
                        DarwinPlatformRegistration.shared.removeSetting(key: "quark_cookie")
                        status = "已清空夸克 Cookie"
                    }
                    Button("清空百度登录") {
                        KeychainStore.shared.remove(for: "baidu_cookie")
                        DarwinPlatformRegistration.shared.removeSetting(key: "baidu_cookie")
                        status = "已清空百度 Cookie"
                    }
                    Button("重置本地目录授权") {
                        LocalBookmarkStore.shared.clear()
                        status = "已重置目录授权"
                    }
                    Text(status).font(.caption).foregroundColor(.secondary)
                }
            }
            .navigationBarTitle("设置", displayMode: .large)
            .onAppear(perform: load)
        }
    }

    private func load() {
        serverUrl = DarwinPlatformRegistration.shared.settingsString(key: "server_url", default: "")
        username = DarwinPlatformRegistration.shared.settingsString(key: "username", default: "")
        password = DarwinPlatformRegistration.shared.settingsString(key: "password", default: "")
        rootPath = DarwinPlatformRegistration.shared.settingsString(key: "root_path", default: "")
        themeMode = DarwinPlatformRegistration.shared.settingsString(key: "theme_mode", default: "system")
        colorPalette = DarwinPlatformRegistration.shared.settingsString(key: "color_palette", default: "classic")
        introEnabled = DarwinPlatformRegistration.shared.settingsBoolean(key: "intro_enabled", default: true)
        introSeconds = Int(DarwinPlatformRegistration.shared.settingsInt(key: "intro_seconds", default: 45, commit: false))
        outroEnabled = DarwinPlatformRegistration.shared.settingsBoolean(key: "outro_enabled", default: true)
        outroSeconds = Int(DarwinPlatformRegistration.shared.settingsInt(key: "outro_seconds", default: 30, commit: false))
        audioFocus = DarwinPlatformRegistration.shared.settingsBoolean(key: "audio_focus", default: true)
        prefetchWifi = DarwinPlatformRegistration.shared.settingsBoolean(
            key: "duration_prefetch_on_wifi",
            default: true
        )
    }

    private func saveWebDav() {
        DarwinPlatformRegistration.shared.putSettingsString(key: "server_url", value: serverUrl, commit: true)
        DarwinPlatformRegistration.shared.putSettingsString(key: "username", value: username, commit: true)
        DarwinPlatformRegistration.shared.putSettingsString(key: "password", value: password, commit: true)
        DarwinPlatformRegistration.shared.putSettingsString(key: "root_path", value: rootPath, commit: true)
        KeychainStore.shared.set(username, for: "webdav_user")
        KeychainStore.shared.set(password, for: "webdav_pass")
        status = "WebDAV 已保存"
    }

    private func saveSkip() {
        DarwinPlatformRegistration.shared.putSettingsBoolean(key: "intro_enabled", value: introEnabled, commit: true)
        DarwinPlatformRegistration.shared.putSettingsInt(key: "intro_seconds", value: Int32(introSeconds), commit: true)
        DarwinPlatformRegistration.shared.putSettingsBoolean(key: "outro_enabled", value: outroEnabled, commit: true)
        DarwinPlatformRegistration.shared.putSettingsInt(key: "outro_seconds", value: Int32(outroSeconds), commit: true)
        pumpOnMain(SharedEvents.shared.globalSkip(settings: SkipSettings(
            introEnabled: introEnabled,
            introSeconds: Int32(introSeconds),
            outroEnabled: outroEnabled,
            outroSeconds: Int32(outroSeconds)
        )))
        status = "跳过设置已保存"
    }
}
