import SwiftUI
import TingBookShared

/// P6 T02/T05 设置页：移除 WebDAV 表单，书源导入收进总入口，对齐 Android SettingsScreen。
struct SettingsView: View {
    @EnvironmentObject private var root: RootCoordinator
    @EnvironmentObject private var theme: ThemePalette
    @State private var audioFocus = true
    @State private var introEnabled = true
    @State private var introSeconds = 45
    @State private var outroEnabled = true
    @State private var outroSeconds = 30
    @State private var prefetchWifi = true
    @State private var statusSummary = "未配置"
    @State private var showThemePicker = false
    @State private var showPalettePicker = false
    @State private var showDiagnostics = false
    @State private var showHelp = false
    @State private var showVersion = false
    @State private var toast = ""

    var body: some View {
        Form {
            Section {
                Button(action: { root.push(.sourceImport) }) {
                    HStack(spacing: 12) {
                        Image(systemName: "externaldrive.badge.person.crop")
                            .font(.title2)
                            .foregroundColor(theme.accent)
                        VStack(alignment: .leading, spacing: 3) {
                            Text("书源导入").font(.headline).foregroundColor(.primary)
                            Text(statusSummary).font(.caption).foregroundColor(.secondary)
                        }
                        Spacer()
                        Image(systemName: "chevron.right").font(.caption).foregroundColor(.secondary)
                    }
                    .padding(.vertical, 4)
                }
            }

            Section(header: Text("外观与播放")) {
                Button(action: { showThemePicker = true }) {
                    HStack {
                        Image(systemName: "moon.circle.fill").foregroundColor(theme.accent)
                        Text("深色模式")
                        Spacer()
                        Text(themeModeLabel(theme.mode)).font(.caption).foregroundColor(.secondary)
                        Image(systemName: "chevron.right").font(.caption).foregroundColor(.secondary)
                    }
                }
                Button(action: { showPalettePicker = true }) {
                    HStack {
                        Image(systemName: "paintpalette.fill").foregroundColor(theme.accent)
                        Text("主题配色")
                        Spacer()
                        Text(paletteName(theme.paletteId)).font(.caption).foregroundColor(.secondary)
                        Image(systemName: "chevron.right").font(.caption).foregroundColor(.secondary)
                    }
                }
                Toggle("音频独占", isOn: $audioFocus)
                    .onChange(of: audioFocus) { value in
                        DarwinPlatformRegistration.shared.putSettingsBoolean(
                            key: "audio_focus", value: value, commit: true
                        )
                        pumpOnMain(SharedEvents.shared.audioFocus(enabled: value))
                    }
            }

            Section(header: Text("跳过片头片尾")) {
                Toggle("跳过片头", isOn: $introEnabled)
                Stepper("片头 \(introSeconds) 秒", value: $introSeconds, in: 0...300, step: 5)
                Toggle("跳过片尾", isOn: $outroEnabled)
                Stepper("片尾 \(outroSeconds) 秒", value: $outroSeconds, in: 0...300, step: 5)
                Button("保存跳过设置") { saveSkip() }
            }

            Section(header: Text("缓存与诊断")) {
                Button("刷新书单") { root.refreshBooks() }
                    .disabled(root.refreshing)
                Button("清空书单缓存") { clearBookCache() }
                Button("播放诊断日志") { showDiagnostics = true }
                if !toast.isEmpty {
                    Text(toast).font(.caption).foregroundColor(.secondary)
                }
            }

            Section(header: Text("关于")) {
                Button("使用说明") { showHelp = true }
                Button("版本与更新说明") { showVersion = true }
                HStack {
                    Text("版本")
                    Spacer()
                    Text("v1.0（对齐 Android v5.53）").font(.caption).foregroundColor(.secondary)
                }
            }
        }
        .navigationBarTitle("设置", displayMode: .large)
        .accentColor(theme.accent)
        .onAppear(perform: load)
        .onChange(of: root.refreshTick) { _ in statusSummary = SharedLibraryScanner.shared.sourceStatusSummary() }
        .actionSheet(isPresented: $showThemePicker) {
            ActionSheet(
                title: Text("深色模式"),
                buttons: [
                    .default(Text("跟随系统")) { setTheme("system") },
                    .default(Text("深色")) { setTheme("dark") },
                    .default(Text("浅色")) { setTheme("light") },
                    .cancel(Text("取消"))
                ]
            )
        }
        .actionSheet(isPresented: $showPalettePicker) {
            let items: [ActionSheet.Button] = ThemePalette.paletteNames.map { entry in
                ActionSheet.Button.default(Text(entry.name)) { setPalette(entry.id) }
            }
            return ActionSheet(
                title: Text("主题配色"),
                buttons: items + [.cancel(Text("取消"))]
            )
        }
        .alert(isPresented: $showHelp) {
            Alert(
                title: Text("使用说明"),
                message: Text("在「设置 → 书源导入」配置夸克网盘、百度网盘或本地音频目录，选好听书文件夹后回书架点右上角刷新即可导入书单。"),
                dismissButton: .default(Text("知道了"))
            )
        }
        .alert(isPresented: $showVersion) {
            Alert(
                title: Text("v1.0（对齐 Android v5.53）"),
                message: Text("iOS 14 兼容版本：书源导入、书夹分组、完整播放界面、后台播放与锁屏控制。"),
                dismissButton: .default(Text("知道了"))
            )
        }
        .alert(isPresented: $showDiagnostics) {
            Alert(
                title: Text("播放诊断"),
                message: Text("诊断日志已输出到系统控制台（tag: TingBook）。若播放失败，可在播放页点「重试换链」。"),
                dismissButton: .default(Text("知道了"))
            )
        }
    }

    private func load() {
        let reg = DarwinPlatformRegistration.shared
        audioFocus = reg.settingsBoolean(key: "audio_focus", default: true)
        introEnabled = reg.settingsBoolean(key: "intro_enabled", default: true)
        introSeconds = Int(reg.settingsInt(key: "intro_seconds", default: 45, commit: false))
        outroEnabled = reg.settingsBoolean(key: "outro_enabled", default: true)
        outroSeconds = Int(reg.settingsInt(key: "outro_seconds", default: 30, commit: false))
        prefetchWifi = reg.settingsBoolean(key: "duration_prefetch_on_wifi", default: true)
        statusSummary = SharedLibraryScanner.shared.sourceStatusSummary()
    }

    private func setTheme(_ mode: String) {
        theme.setMode(mode)
    }

    private func setPalette(_ id: String) {
        theme.setPalette(id)
    }

    private func saveSkip() {
        let reg = DarwinPlatformRegistration.shared
        reg.putSettingsBoolean(key: "intro_enabled", value: introEnabled, commit: true)
        reg.putSettingsInt(key: "intro_seconds", value: Int32(introSeconds), commit: true)
        reg.putSettingsBoolean(key: "outro_enabled", value: outroEnabled, commit: true)
        reg.putSettingsInt(key: "outro_seconds", value: Int32(outroSeconds), commit: true)
        reg.putSettingsBoolean(key: "duration_prefetch_on_wifi", value: prefetchWifi, commit: true)
        pumpOnMain(SharedEvents.shared.globalSkip(settings: SkipSettings(
            introEnabled: introEnabled,
            introSeconds: Int32(introSeconds),
            outroEnabled: outroEnabled,
            outroSeconds: Int32(outroSeconds)
        )))
        toast = "跳过设置已保存"
    }

    private func clearBookCache() {
        _ = SharedBookStore.shared.fileGateway().delete(fileName: "book_snapshot.json")
        toast = "书单缓存已清除，点「刷新书单」重新导入"
    }

    private func themeModeLabel(_ mode: String) -> String {
        switch mode {
        case "dark": return "深色"
        case "light": return "浅色"
        default: return "跟随系统"
        }
    }

    private func paletteName(_ id: String) -> String {
        ThemePalette.paletteNames.first { $0.id == id }?.name ?? "经典橙"
    }
}
