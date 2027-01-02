import SwiftUI
import TingBookShared

/// 目录浏览页：P2 QuarkSource.list / BaiduSource.list / WebDavSource.scan 回调门面。
/// iOS 14 兼容：.onAppear 触发，禁用 .task / .refreshable。
struct FolderBrowserView: View {
    let initialSource: String
    let initialDirectory: String
    let bookTitle: String

    @State private var source: String
    @State private var directory: String
    @State private var items: [SharedFileItem] = []
    @State private var errorMessage = ""
    @State private var showPlayer = false

    init(initialSource: String, initialDirectory: String, bookTitle: String) {
        self.initialSource = initialSource
        self.initialDirectory = initialDirectory
        self.bookTitle = bookTitle
        _source = State(initialValue: initialSource)
        _directory = State(initialValue: initialDirectory)
    }

    var body: some View {
        VStack {
            HStack {
                Text("源")
                Picker("源", selection: $source) {
                    Text("夸克").tag("QUARK")
                    Text("百度").tag("BAIDU")
                    Text("WebDAV").tag("WEBDAV")
                }
                .pickerStyle(SegmentedPickerStyle())
            }
            .padding(.horizontal)

            HStack {
                TextField("目录 fid / path", text: $directory)
                    .textFieldStyle(RoundedBorderTextFieldStyle())
                Button("列出") { load() }
            }
            .padding(.horizontal)

            if !errorMessage.isEmpty {
                Text(errorMessage).font(.caption).foregroundColor(.red).padding(.horizontal)
            }

            List(items, id: \.path) { item in
                Button(action: { tap(item) }) {
                    HStack {
                        Image(systemName: item.isFolder ? "folder" : "music.note")
                        VStack(alignment: .leading) {
                            Text(item.name)
                            Text(item.path).font(.caption2).foregroundColor(.secondary)
                        }
                    }
                }
            }
        }
        .navigationBarTitle(bookTitle, displayMode: .inline)
        .onAppear(perform: load)
        .sheet(isPresented: $showPlayer) { PlayerView() }
    }

    private func load() {
        let creds = DarwinPlatformRegistration.shared.currentCredentials()
        let cookie = source == "BAIDU" ? creds.baiduCookie : creds.quarkCookie
        let callback = DarwinFileListCallbackAdapter { result, error in
            DispatchQueue.main.async {
                self.items = result
                self.errorMessage = error
            }
        }
        SharedRemote.shared.listDirectory(
            sourceName: source,
            directory: directory,
            cookie: cookie,
            callback: callback
        )
    }

    private func tap(_ item: SharedFileItem) {
        if item.isFolder {
            directory = item.path
            load()
            return
        }
        let audioExts = ["mp3", "m4a", "wma", "ape", "flac", "ogg", "aac", "opus"]
        let ext = (item.name as NSString).pathExtension.lowercased()
        guard audioExts.contains(ext) else {
            errorMessage = "不支持的音频格式：\(ext)"
            return
        }
        let sourceType: SourceType
        switch source {
        case "QUARK": sourceType = .quark
        case "BAIDU": sourceType = .baidu
        default: sourceType = .webdav
        }
        let track = Track(
            id: item.path,
            title: item.name,
            bookId: bookTitle,
            bookTitle: bookTitle,
            source: sourceType,
            path: item.path,
            index: 0,
            size: item.size,
            durationMs: 0,
            playUa: "",
            playCookie: "",
            ext: ext
        )
        pumpOnMain(SharedEvents.shared.playBook(tracks: [track], startIndex: 0, startFromProgress: false, manualPick: true))
        showPlayer = true
    }
}
