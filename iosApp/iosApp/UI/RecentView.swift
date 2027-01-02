import SwiftUI
import TingBookShared

/// P6 基线最近播放页（T05 将补齐左滑删除与更细样式）：按 updatedAt 降序续播。
struct RecentView: View {
    @EnvironmentObject private var root: RootCoordinator
    @State private var items: [DarwinRecentItem] = []

    var body: some View {
        List {
            if items.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "clock").font(.system(size: 48)).foregroundColor(.orange.opacity(0.5))
                    Text("还没有收听记录").foregroundColor(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 40)
            } else {
                ForEach(items, id: \.book.id) { item in
                    HStack(spacing: 10) {
                        Button(action: { root.push(.bookDetail(bookId: item.book.id)) }) {
                            VStack(alignment: .leading, spacing: 4) {
                                Text(item.book.title).font(.subheadline).lineLimit(2)
                                Text("\(item.trackTitle) · \(item.sourceLabel)")
                                    .font(.caption)
                                    .foregroundColor(.secondary)
                                    .lineLimit(1)
                                Text("第 \(item.progress.trackIndex + 1) 集 · \(formatPlayerTime(item.progress.positionMs))")
                                    .font(.caption2)
                                    .foregroundColor(.orange)
                            }
                        }
                        .buttonStyle(PlainButtonStyle())
                        Spacer()
                        Button("继续") { play(item.book.id, progress: item.progress) }
                            .font(.caption)
                            .buttonStyle(PrimaryP6ButtonStyle())
                    }
                    .padding(.vertical, 4)
                }
            }
        }
        .navigationBarTitle("最近播放", displayMode: .large)
        .onAppear(perform: load)
        .onChange(of: root.refreshTick) { _ in load() }
    }

    private func load() {
        items = SharedLibraryScanner.shared.recentItems(
            progressMap: SharedBookStore.shared.loadProgressMap()
        )
    }

    private func play(_ bookId: String, progress: ListenProgress) {
        let tracks = SharedLibraryScanner.shared.cachedTracks(bookId: bookId)
        guard !tracks.isEmpty else { return }
        let startIndex = max(0, min(Int(progress.trackIndex), tracks.count - 1))
        pumpOnMain(SharedEvents.shared.playBook(
            tracks: tracks,
            startIndex: Int32(startIndex),
            startFromProgress: true,
            manualPick: false
        ))
        root.push(.player)
    }
}
