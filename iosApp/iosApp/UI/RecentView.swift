import SwiftUI
import TingBookShared

/// P6 T05 最近播放页：按书聚合 recentItems 降序（Kotlin 提供）+ 继续播放 + 进章节目录 + 左滑 84pt 删除进度
struct RecentView: View {
    @EnvironmentObject private var root: RootCoordinator
    @EnvironmentObject private var theme: ThemePalette
    @State private var items: [DarwinRecentItem] = []
    @State private var draggingBookId: String?
    @State private var expandedBookId: String?
    @State private var offset: CGFloat = 0
    @State private var dragBase: CGFloat = 0

    private let revealWidth: CGFloat = 84

    var body: some View {
        List {
            if items.isEmpty {
                VStack(spacing: 10) {
                    Image(systemName: "clock")
                        .font(.system(size: 48))
                        .foregroundColor(theme.accent.opacity(0.5))
                    Text("还没有收听记录").foregroundColor(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 40)
            } else {
                ForEach(items, id: \.book.id) { item in
                    recentRow(item)
                        .listRowInsets(EdgeInsets())
                        .listRowBackground(theme.background)
                }
            }
        }
        .background(theme.background.edgesIgnoringSafeArea(.all))
        .navigationBarTitle("最近播放", displayMode: .large)
        .onAppear(perform: load)
        .onChange(of: root.refreshTick) { _ in load() }
    }

    private func recentRow(_ item: DarwinRecentItem) -> some View {
        let bookId = item.book.id
        let rowOffset: CGFloat = (draggingBookId == bookId || expandedBookId == bookId) ? offset : 0
        return ZStack(alignment: .trailing) {
            Button(action: { deleteProgress(bookId) }) {
                VStack(spacing: 2) {
                    Image(systemName: "trash").font(.system(size: 15))
                    Text("删除").font(.caption2)
                }
                .foregroundColor(.white)
                .frame(width: revealWidth, height: 60)
                .background(Color.red)
                .cornerRadius(8)
            }
            .buttonStyle(PlainButtonStyle())
            .padding(.trailing, 6)

            rowContent(item)
                .background(theme.background)
                .offset(x: rowOffset)
                .simultaneousGesture(
                    DragGesture(minimumDistance: 12, coordinateSpace: .local)
                        .onChanged { value in
                            if draggingBookId != bookId {
                                draggingBookId = bookId
                                expandedBookId = nil
                                dragBase = 0
                            }
                            offset = clampOffset(dragBase + value.translation.width)
                        }
                        .onEnded { value in
                            let predicted = clampOffset(dragBase + value.predictedEndTranslation.width)
                            let target: CGFloat = predicted < -revealWidth / 2 ? -revealWidth : 0
                            withAnimation(.easeOut(duration: 0.2)) {
                                offset = target
                                expandedBookId = target < 0 ? bookId : nil
                            }
                            draggingBookId = nil
                        }
                )
        }
        .frame(height: 60)
        .clipped()
    }

    private func rowContent(_ item: DarwinRecentItem) -> some View {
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
                        .foregroundColor(theme.accent)
                }
            }
            .buttonStyle(PlainButtonStyle())
            Spacer()
            Button("继续") { play(item.book.id, progress: item.progress) }
                .font(.caption)
                .buttonStyle(PrimaryP6ButtonStyle())
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 4)
    }

    private func clampOffset(_ value: CGFloat) -> CGFloat {
        min(max(value, -revealWidth), 0)
    }

    private func load() {
        items = SharedLibraryScanner.shared.recentItems(
            progressMap: SharedBookStore.shared.loadProgressMap()
        )
    }

    private func deleteProgress(_ bookId: String) {
        let trackIds = SharedLibraryScanner.shared.cachedTracks(bookId: bookId).map { $0.id }
        pumpOnMain(SharedEvents.shared.clearBookProgress(bookId: bookId, trackIds: trackIds))
        SharedBookStore.shared.clearProgress(bookId: bookId)
        expandedBookId = nil
        offset = 0
        load()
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
