import SwiftUI
import TingBookShared

/// P6 T02 书源导入二级页：夸克卡 / 百度卡 / 本地音频卡 / 退出登录，对齐 Android SourceImportScreen。
struct SourceImportView: View {
    @EnvironmentObject private var root: RootCoordinator
    @EnvironmentObject private var theme: ThemePalette
    @State private var quarkCookie = ""
    @State private var quarkFid = ""
    @State private var quarkFidName = ""
    @State private var baiduCookie = ""
    @State private var baiduPath = ""
    @State private var baiduPathName = ""
    @State private var localRoot = ""
    @State private var showQuarkLogin = false
    @State private var showBaiduLogin = false
    @State private var showQuarkPicker = false
    @State private var showBaiduPicker = false
    @State private var showLocalPicker = false
    @State private var toast = ""

    var body: some View {
        NavigationView {
            ScrollView {
                VStack(alignment: .leading, spacing: 16) {
                    Text("配置一个或多个听书来源，保存后回书架刷新即可看到书。")
                        .font(.footnote)
                        .foregroundColor(.secondary)

                    // ===== 夸克网盘 =====
                    sourceCard(
                        icon: "icloud.fill",
                        title: "夸克网盘",
                        description: "点按钮打开夸克网页登录，登录后自动读取网盘里的听书文件",
                        cookie: quarkCookie,
                        dirName: quarkFidName,
                        dirReady: !quarkFid.isEmpty,
                        loginTitle: "登录夸克网盘",
                        onLogin: { showQuarkLogin = true },
                        onPickDir: { showQuarkPicker = true },
                        onLogout: { clearQuark() }
                    )

                    // ===== 百度网盘 =====
                    sourceCard(
                        icon: "cloud.fill",
                        title: "百度网盘",
                        description: "点按钮打开百度网页登录，登录后自动读取网盘里的听书文件",
                        cookie: baiduCookie,
                        dirName: baiduPathName,
                        dirReady: !baiduPath.isEmpty,
                        loginTitle: "登录百度网盘",
                        onLogin: { showBaiduLogin = true },
                        onPickDir: { showBaiduPicker = true },
                        onLogout: { clearBaidu() }
                    )

                    // ===== 本地音频 =====
                    VStack(alignment: .leading, spacing: 10) {
                        HStack(spacing: 8) {
                            Image(systemName: "folder.fill").foregroundColor(theme.accent)
                            Text("本地音频").font(.headline)
                        }
                        Text("选择授权文件夹，每个子文件夹 = 一本书")
                            .font(.footnote)
                            .foregroundColor(.secondary)
                        if localRoot.isEmpty {
                            Text("尚未选择本地目录")
                                .font(.caption)
                                .foregroundColor(.secondary)
                        } else {
                            Text("已授权：\(localRoot)")
                                .font(.caption)
                                .foregroundColor(theme.accent)
                                .lineLimit(2)
                        }
                        Button("选择本地文件夹") { showLocalPicker = true }
                            .frame(maxWidth: .infinity)
                        if !localRoot.isEmpty {
                            Button("清除本地目录授权", action: clearLocalRoot)
                                .foregroundColor(.red)
                                .font(.caption)
                        }
                    }
                    .padding()
                    .background(theme.surface)
                    .cornerRadius(12)

                    Spacer(minLength: 30)
                }
                .padding()
            }
            .navigationBarTitle("书源导入", displayMode: .inline)
            .navigationBarItems(leading: Button("返回") { root.pop() })
        }
        .sheet(isPresented: $showQuarkLogin) {
            QuarkLoginView { finalCookie in
                quarkCookie = finalCookie
                showQuarkLogin = false
                showQuarkPicker = true
            }
        }
        .sheet(isPresented: $showBaiduLogin) {
            BaiduLoginView { finalCookie in
                baiduCookie = finalCookie
                showBaiduLogin = false
                showBaiduPicker = true
            }
        }
        .sheet(isPresented: $showQuarkPicker) {
            QuarkDirPickerView(cookie: quarkCookie) { fid, name in
                SharedLibraryScanner.shared.saveQuarkDir(fid: fid, name: name)
                load()
                showQuarkPicker = false
                root.refreshBooks()
                root.switchTab(.library)
            }
        }
        .sheet(isPresented: $showBaiduPicker) {
            BaiduDirPickerView(cookie: baiduCookie) { path, name in
                SharedLibraryScanner.shared.saveBaiduDir(path: path, name: name)
                load()
                showBaiduPicker = false
                root.refreshBooks()
                root.switchTab(.library)
            }
        }
        .sheet(isPresented: $showLocalPicker) {
            LocalFolderPicker { url in
                LocalLibraryScanner.shared.scan(url: url) {
                    load()
                    showLocalPicker = false
                    root.refreshBooks()
                    root.switchTab(.library)
                }
            }
        }
        .alert(isPresented: Binding(
            get: { !toast.isEmpty },
            set: { if !$0 { toast = "" } }
        )) {
            Alert(title: Text("提示"), message: Text(toast), dismissButton: .default(Text("知道了")))
        }
        .onAppear(perform: load)
        .onChange(of: root.refreshTick) { _ in load() }
    }

    private func sourceCard(
        icon: String,
        title: String,
        description: String,
        cookie: String,
        dirName: String,
        dirReady: Bool,
        loginTitle: String,
        onLogin: @escaping () -> Void,
        onPickDir: @escaping () -> Void,
        onLogout: @escaping () -> Void
    ) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack(spacing: 8) {
                Image(systemName: icon).foregroundColor(theme.accent)
                Text(title).font(.headline)
            }
            Text(description).font(.footnote).foregroundColor(.secondary)

            if cookie.isEmpty {
                Button(action: onLogin) {
                    Text(loginTitle).frame(maxWidth: .infinity)
                }
                .buttonStyle(PrimaryP6ButtonStyle())
            } else {
                VStack(alignment: .leading, spacing: 4) {
                    HStack {
                        Image(systemName: "checkmark.circle.fill").foregroundColor(theme.accent)
                        Text("已登录").foregroundColor(theme.accent).font(.subheadline)
                    }
                    Text("听书目录：\(dirName.isEmpty ? "未选择" : dirName)")
                        .font(.caption)
                        .foregroundColor(.secondary)
                }
                .padding(10)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(theme.accent.opacity(0.1))
                .cornerRadius(8)

                Button(dirReady ? "更换听书文件夹" : "选择听书文件夹", action: onPickDir)
                    .frame(maxWidth: .infinity)

                Button("退出登录", action: onLogout)
                    .foregroundColor(.red)
                    .font(.caption)
            }
        }
        .padding()
        .background(theme.surface)
        .cornerRadius(12)
    }

    private func load() {
        let reg = DarwinPlatformRegistration.shared
        quarkCookie = reg.settingsString(key: "quark_cookie", default: "")
        quarkFid = reg.settingsString(key: "quark_fid", default: "")
        quarkFidName = reg.settingsString(key: "quark_fid_name", default: "")
        baiduCookie = reg.settingsString(key: "baidu_cookie", default: "")
        baiduPath = reg.settingsString(key: "baidu_path", default: "")
        baiduPathName = reg.settingsString(key: "baidu_path_name", default: "")
        localRoot = reg.settingsString(key: "local_root", default: "")
    }

    private func clearQuark() {
        KeychainStore.shared.remove(for: "quark_cookie")
        SharedLibraryScanner.shared.clearQuark()
        load()
        root.refreshBooks()
        toast = "已退出夸克登录"
    }

    private func clearBaidu() {
        KeychainStore.shared.remove(for: "baidu_cookie")
        SharedLibraryScanner.shared.clearBaidu()
        load()
        root.refreshBooks()
        toast = "已退出百度网盘登录"
    }

    private func clearLocalRoot() {
        LocalBookmarkStore.shared.clear()
        SharedLibraryScanner.shared.clearLocalEntries()
        load()
        root.refreshBooks()
        toast = "已清除本地目录授权"
    }
}

/// 主按钮样式（iOS 14 兼容）：ButtonStyle 不注入 @EnvironmentObject，
/// 使用根视图 `.accentColor(theme.accent)` 派发的 Color.accentColor 保证 13 套配色统一生效。
struct PrimaryP6ButtonStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .padding(.vertical, 10)
            .background(Color.accentColor.opacity(configuration.isPressed ? 0.75 : 1))
            .foregroundColor(.white)
            .cornerRadius(8)
    }
}
