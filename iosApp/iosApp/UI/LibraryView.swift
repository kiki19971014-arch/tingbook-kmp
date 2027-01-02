import SwiftUI
import TingBookShared

/// P6 T03 书架页：3 源 Tab（默认夸克，无「全部」）+ 3 列网格 + 搜索 + 手动刷新 + flat 子书架模式
struct LibraryView: View {
    @EnvironmentObject private var root: RootCoordinator
    @State private var flatGroupId: String?
    @State private var source = "QUARK"
    @State private var query = ""
    @State private var searching = false
    @State private var items: [DarwinLibraryItem] = []
    @State private var groupIds: [String] = []

    private let sources: [(id: String, title: String)] = [
        ("QUARK", "夸克网盘"),
        ("BAIDU", "百度网盘"),
        ("LOCAL", "本地/其它")
    ]

    init(flatGroupId: String? = nil) {
        _flatGroupId = State(initialValue: flatGroupId)
    }

    var body: some View {
        NavigationView {
            VStack(spacing: 0) {
                if flatGroupId == nil {
                    HStack(spacing: 0) {
                        ForEach(sources, id: \.id) { entry in
                            Button(action: {
                                source = entry.id
                                load()
                            }) {
                                VStack(spacing: 4) {
                                    Text(entry.title)
                                        .font(.subheadline)
                                        .foregroundColor(source == entry.id ? .orange : .secondary)
                                    Rectangle()
                                        .fill(source == entry.id ? Color.orange : Color.clear)
                                        .frame(height: 2)
                                }
                                .frame(maxWidth: .infinity)
                            }
                            .buttonStyle(PlainButtonStyle())
                        }
                    }
                    .background(Color(UIColor.systemBackground))

                    if searching {
                        HStack(spacing: 6) {
                            Image(systemName: "magnifyingglass").foregroundColor(.secondary)
                            TextField("搜索书名", text: $query)
                                .textFieldStyle(PlainTextFieldStyle())
                            if !query.isEmpty {
                                Button("清空") { query = "" }
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                            }
                        }
                        .padding(.horizontal, 12)
                        .padding(.vertical, 8)
                        .background(Color(UIColor.secondarySystemBackground))
                    }
                }

                if items.isEmpty {
                    VStack(spacing: 12) {
                        Image(systemName: "books.vertical")
                            .font(.system(size: 56))
                            .foregroundColor(.orange.opacity(0.5))
                        Text("书架空空的").font(.title3)
                        Text("在「设置」里配置本地目录、夸克或百度网盘，然后点右上角刷新即可导入书单。")
                            .font(.footnote)
                            .foregroundColor(.secondary)
                            .multilineTextAlignment(.center)
                            .padding(.horizontal, 32)
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                } else {
                    ScrollView {
                        LazyVGrid(
                            columns: [GridItem](repeating: GridItem(.flexible(), spacing: 8), count: 3),
                            spacing: 8
                        ) {
                            ForEach(items, id: uniqueId) { item in
                                LibraryCardView(
                                    item: item,
                                    accent: .orange,
                                    onTap: { open(item) },
                                    onContinue: { play(item) }
                                )
                            }
                        }
                        .padding(10)
                    }
                    .gesture(
                        DragGesture(minimumDistance: 24).onEnded { value in
                            root.onListScroll(delta: -value.translation.height)
                        }
                    )
                }
            }
            .navigationBarTitle(flatGroupId == nil ? "书架" : "子书架", displayMode: .large)
            .navigationBarItems(
                leading: flatGroupId == nil ? AnyView(EmptyView()) : AnyView(
                    Button("返回") { root.pop() }
                ),
                trailing: flatGroupId == nil ? AnyView(
                    HStack(spacing: 14) {
                        Button(action: {
                            searching.toggle()
                            if !searching { query = "" }
                        }) {
                            Image(systemName: searching ? "xmark" : "magnifyingglass")
                        }
                        Button(action: { root.refreshBooks() }) {
                            if root.refreshing {
                                ProgressView()
                            } else {
                                Image(systemName: "arrow.clockwise")
                            }
                        }
                        .disabled(root.refreshing)
                    }
                ) : AnyView(EmptyView())
            )
            .onAppear(perform: load)
            .onChange(of: root.refreshTick) { _ in load() }
            .onChange(of: query) { _ in load() }
            .onChange(of: source) { _ in load() }
        }
    }

    private func uniqueId(_ item: DarwinLibraryItem) -> String {
        item.isFolder ? "folder:\(item.groupId)" : "book:\(item.bookId)"
    }

    private func load() {
        let progress = SharedBookStore.shared.loadProgressMap()
        if let gid = flatGroupId {
            items = SharedLibraryScanner.shared.folderItems(groupId: gid, progressMap: progress)
            groupIds = []
        } else {
            let snapshot = SharedLibraryScanner.shared.libraryItems(
                sourceName: source,
                query: searching ? query : "",
                progressMap: progress
            )
            items = snapshot.items
            groupIds = snapshot.groupIds
        }
    }

    private func open(_ item: DarwinLibraryItem) {
        if item.isFolder {
            root.push(.folder(groupId: item.groupId))
        } else {
            root.push(.bookDetail(bookId: item.bookId))
        }
    }

    private func play(_ item: DarwinLibraryItem) {
        let bookId: String
        if item.isFolder {
            guard let book = SharedLibraryScanner.shared.groupRecentBook(groupId: item.groupId) else { return }
            bookId = book.id
        } else {
            bookId = item.bookId
        }
        guard !bookId.isEmpty else { return }
        let tracks = SharedLibraryScanner.shared.cachedTracks(bookId: bookId)
        guard !tracks.isEmpty else { return }
        let progress = SharedBookStore.shared.loadProgressMap()[bookId]
        let startIndex = max(0, min(Int(progress?.trackIndex ?? 0), tracks.count - 1))
        pumpOnMain(SharedEvents.shared.playBook(
            tracks: tracks,
            startIndex: Int32(startIndex),
            startFromProgress: true,
            manualPick: false
        ))
        root.push(.player)
    }
}
