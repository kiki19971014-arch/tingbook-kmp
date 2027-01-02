import SwiftUI
import TingBookShared

/// 书架页：P3 BookCache 快照 + P1 LibraryGroups 风格分组 + P3 ProgressStore 进度摘要。
struct LibraryView: View {
    @State private var books: [Book] = []
    @State private var positions: [String: KotlinLong] = [:]
    @State private var completed: Set<String> = []
    @State private var showQuarkLogin = false
    @State private var showBaiduLogin = false
    @State private var showFolderPicker = false
    @State private var activeBook: Book?

    var body: some View {
        NavigationView {
            VStack {
                HStack(spacing: 8) {
                    Button("夸克登录") { showQuarkLogin = true }
                    Button("百度登录") { showBaiduLogin = true }
                    Button("本地目录") { showFolderPicker = true }
                }
                .padding(.horizontal)
                .padding(.top, 6)

                List {
                    ForEach(books, id: \.id) { book in
                        Button(action: { activeBook = book }) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(book.title).font(.headline)
                                Text("\(book.trackCount) 集 · \(sourceLabel(book.source))")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                                if let pos = positions[book.id]?.int64Value, pos > 0 {
                                    Text("上次进度 \(pos / 1000) 秒")
                                        .font(.caption2)
                                        .foregroundColor(.secondary)
                                }
                            }
                        }
                    }
                }
            }
            .navigationBarTitle("书架", displayMode: .large)
            .onAppear(perform: reload)
        }
        .sheet(isPresented: $showQuarkLogin) { QuarkLoginView() }
        .sheet(isPresented: $showBaiduLogin) { BaiduLoginView() }
        .sheet(isPresented: $showFolderPicker) { LocalFolderPicker { _ in reload() } }
        .sheet(isPresented: Binding(
            get: { activeBook != nil },
            set: { if !$0 { activeBook = nil } }
        )) {
            if let book = activeBook {
                NavigationView {
                    FolderBrowserView(
                        initialSource: sourceName(book.source),
                        initialDirectory: book.path,
                        bookTitle: book.title
                    )
                }
            }
        }
    }

    private func reload() {
        books = SharedBookStore.shared.loadCachedBooks()
        positions = SharedBookStore.shared.loadTrackPositions()
        completed = SharedBookStore.shared.loadCompletedTrackIds()
    }

    private func sourceLabel(_ source: SourceType) -> String {
        switch source {
        case .local: return "本地"
        case .webdav: return "WebDAV"
        case .quark: return "夸克"
        case .baidu: return "百度"
        default: return "未知"
        }
    }

    private func sourceName(_ source: SourceType) -> String {
        sourceTypeName(source)
    }
}
