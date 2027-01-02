import SwiftUI
import TingBookShared

/// P6 T02 网盘目录选择器同构实现：面包屑 + 返回上级 + 仅文件夹 + 「选这个文件夹」
struct CloudDirPickerView: View {
    @EnvironmentObject private var theme: ThemePalette
    let sourceName: String
    let cookie: String
    let onPick: (String, String) -> Void
    let onDismiss: () -> Void

    @State private var trail: [(name: String, path: String)] = []
    @State private var items: [DarwinFileItem] = []
    @State private var error = ""
    @State private var loading = false

    init(
        sourceName: String,
        cookie: String,
        onPick: @escaping (String, String) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.sourceName = sourceName
        self.cookie = cookie
        self.onPick = onPick
        self.onDismiss = onDismiss
        _trail = State(initialValue: [(sourceName == "QUARK" ? "根目录" : "全部文件", sourceName == "QUARK" ? "0" : "/")])
    }

    private var currentPath: String { trail.last?.path ?? "0" }
    private var currentName: String { trail.last?.name ?? "根目录" }

    var body: some View {
        NavigationView {
            VStack(spacing: 0) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 6) {
                        ForEach(Array(trail.enumerated()), id: \.offset) { index, crumb in
                            Button(crumb.name) {
                                trail = Array(trail.prefix(index + 1))
                                load()
                            }
                            .font(.caption)
                            .foregroundColor(index == trail.count - 1 ? theme.accent : .primary)
                            if index < trail.count - 1 {
                                Image(systemName: "chevron.right").font(.caption2).foregroundColor(.secondary)
                            }
                        }
                    }
                    .padding(.horizontal)
                    .padding(.vertical, 8)
                }

                if !error.isEmpty {
                    Text(error)
                        .font(.footnote)
                        .foregroundColor(.red)
                        .padding(.horizontal)
                }

                ZStack {
                    List(items, id: \.path) { item in
                        Button(action: {
                            trail.append((item.name, item.path))
                            load()
                        }) {
                            HStack {
                                Image(systemName: "folder.fill").foregroundColor(theme.accent)
                                Text(item.name).lineLimit(1)
                                Spacer()
                                Image(systemName: "chevron.right").font(.caption).foregroundColor(.secondary)
                            }
                        }
                    }
                    if loading {
                        ProgressView().padding()
                    }
                }

                VStack(spacing: 8) {
                    if trail.count > 1 {
                        Button("返回上级") {
                            trail.removeLast()
                            load()
                        }
                        .frame(maxWidth: .infinity)
                    }
                    Button("选这个文件夹（\(currentName)）") {
                        onPick(currentPath, currentName)
                    }
                    .buttonStyle(PrimaryP6ButtonStyle())
                }
                .padding()
            }
            .navigationBarTitle("选择听书文件夹", displayMode: .inline)
            .navigationBarItems(leading: Button("取消") { onDismiss() })
        }
        .onAppear(perform: load)
    }

    private func load() {
        loading = true
        error = ""
        let loadingBinding = $loading
        let errorBinding = $error
        let itemsBinding = $items
        let callback = DarwinFileListCallbackAdapter { result, err in
            DispatchQueue.main.async {
                loadingBinding.wrappedValue = false
                errorBinding.wrappedValue = err
                itemsBinding.wrappedValue = result.filter { $0.isFolder }
            }
        }
        SharedRemote.shared.listDirectory(
            sourceName: sourceName,
            directory: currentPath,
            cookie: cookie,
            callback: callback
        )
    }
}

/// 夸克目录选择器（path 即 fid，根为 "0"）
struct QuarkDirPickerView: View {
    let cookie: String
    let onPick: (String, String) -> Void
    var onDismiss: (() -> Void)? = nil

    var body: some View {
        CloudDirPickerView(
            sourceName: "QUARK",
            cookie: cookie,
            onPick: onPick,
            onDismiss: { onDismiss?() }
        )
    }
}

/// 百度目录选择器（path 即完整路径，根为 "/"）
struct BaiduDirPickerView: View {
    let cookie: String
    let onPick: (String, String) -> Void
    var onDismiss: (() -> Void)? = nil

    var body: some View {
        CloudDirPickerView(
            sourceName: "BAIDU",
            cookie: cookie,
            onPick: onPick,
            onDismiss: { onDismiss?() }
        )
    }
}
