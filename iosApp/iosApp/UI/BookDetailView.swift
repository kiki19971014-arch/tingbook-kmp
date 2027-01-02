import SwiftUI
import TingBookShared

/// P6 基线章节目录页（T05 将补齐锚点定位与搜索）：整书 Track 列表 + 播放全部 + 点选续播/重播。
struct BookDetailView: View {
    @EnvironmentObject private var root: RootCoordinator
    @EnvironmentObject private var playback: PlaybackStateStore
    let bookId: String
    @State private var tracks: [Track] = []
    @State private var title = ""

    var body: some View {
        List {
            if !tracks.isEmpty {
                Section {
                    Button("播放全部（\(tracks.count) 集）") {
                        pumpOnMain(SharedEvents.shared.playBook(
                            tracks: tracks,
                            startIndex: 0,
                            startFromProgress: true,
                            manualPick: false
                        ))
                        root.push(.player)
                    }
                    .buttonStyle(PrimaryP6ButtonStyle())
                }
                Section(header: Text("章节目录")) {
                    ForEach(Array(tracks.enumerated()), id: \.element.id) { index, track in
                        Button(action: { select(index: index) }) {
                            HStack(spacing: 10) {
                                Image(systemName: index == playback.currentIndex ? "play.circle.fill" : "music.note")
                                    .foregroundColor(index == playback.currentIndex ? .orange : .secondary)
                                VStack(alignment: .leading, spacing: 3) {
                                    Text(track.title).font(.subheadline).lineLimit(2)
                                    Text(statusText(track.id))
                                        .font(.caption2)
                                        .foregroundColor(.secondary)
                                }
                                Spacer()
                            }
                        }
                        .buttonStyle(PlainButtonStyle())
                    }
                }
            } else {
                Text("未找到章节").foregroundColor(.secondary)
            }
        }
        .navigationBarTitle(title, displayMode: .inline)
        .navigationBarItems(leading: Button("返回") { root.pop() })
        .onAppear(perform: load)
    }

    private func load() {
        tracks = SharedLibraryScanner.shared.cachedTracks(bookId: bookId)
        title = tracks.first?.bookTitle ?? (SharedLibraryScanner.shared.cachedBooks()
            .first { $0.id == bookId }?.title ?? "章节目录")
    }

    private func statusText(_ trackId: String) -> String {
        guard let state = playback.snapshot.trackStates[trackId] else { return "未听过" }
        if state.completed { return "已听完" }
        if state.positionMs.int64Value > 0 {
            return "听到 \(formatPlayerTime(state.positionMs.int64Value))"
        }
        return "未听过"
    }

    private func select(index: Int) {
        if playback.snapshot.currentBookId == bookId && !playback.playlist.isEmpty {
            pumpOnMain(SharedEvents.shared.seekToIndex(index: Int32(index)))
        } else {
            pumpOnMain(SharedEvents.shared.playBook(
                tracks: tracks,
                startIndex: Int32(index),
                startFromProgress: true,
                manualPick: true
            ))
        }
        root.push(.player)
    }
}
