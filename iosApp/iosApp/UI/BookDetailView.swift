import SwiftUI
import TingBookShared

/// P6 T05 章节目录页：搜索 + 锚点定位当前集上方留 3 集 + 播放全部 + 已听完重播/未听完恢复
struct BookDetailView: View {
    @EnvironmentObject private var root: RootCoordinator
    @EnvironmentObject private var playback: PlaybackStateStore
    @EnvironmentObject private var theme: ThemePalette
    let bookId: String
    @State private var tracks: [Track] = []
    @State private var title = ""
    @State private var query = ""
    @State private var searching = false
    @State private var lastAutoAnchor = -1

    private var shownTracks: [Track] {
        let kw = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return kw.isEmpty
            ? tracks
            : tracks.filter { $0.title.localizedCaseInsensitiveContains(kw) }
    }

    /// 仅当当前播的是本书时返回 tracks 内的集号，否则 -1（不抢其它书的滚动位置）
    private var currentIndex: Int {
        guard let playing = playback.currentTrack, playing.bookId == bookId else { return -1 }
        return tracks.firstIndex { $0.id == playing.id } ?? -1
    }

    /// 当前集上方留 3 集；按锚点集 id 在过滤后列表取位置，缺失回落 0
    private var anchorTrackId: String? {
        let anchor = max(0, currentIndex - 3)
        guard tracks.indices.contains(anchor) else { return shownTracks.first?.id }
        let anchorId = tracks[anchor].id
        return shownTracks.first { $0.id == anchorId }?.id ?? shownTracks.first?.id
    }

    var body: some View {
        VStack(spacing: 0) {
            if searching { searchBar }
            if tracks.isEmpty {
                Text("未找到章节")
                    .foregroundColor(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if shownTracks.isEmpty {
                Text("没有匹配的章节")
                    .foregroundColor(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 8) {
                            Button("播放全部（\(tracks.count) 集）") { playAll() }
                                .buttonStyle(PrimaryP6ButtonStyle())
                                .padding(.horizontal, 12)
                                .padding(.top, 8)

                            ForEach(Array(shownTracks.enumerated()), id: \.element.id) { _, track in
                                chapterRow(track: track)
                                    .id(track.id)
                            }
                        }
                        .padding(.bottom, 16)
                    }
                    .onAppear {
                        // 延后到 load() 填充 tracks 之后再无动画定位，避免与同级 .onAppear(perform: load) 顺序竞争
                        DispatchQueue.main.async {
                            if let id = anchorTrackId { proxy.scrollTo(id, anchor: .top) }
                        }
                    }
                    .onChange(of: currentIndex) { index in
                        if index < 0 {
                            lastAutoAnchor = -1
                        } else if index != lastAutoAnchor, let id = anchorTrackId {
                            lastAutoAnchor = index
                            proxy.scrollTo(id, anchor: .top)
                        }
                    }
                    .onChange(of: query) { value in
                        if !value.isEmpty {
                            if let first = shownTracks.first { proxy.scrollTo(first.id, anchor: .top) }
                        } else if let id = anchorTrackId {
                            proxy.scrollTo(id, anchor: .top)
                        }
                    }
                }
            }
        }
        .background(theme.background.edgesIgnoringSafeArea(.bottom))
        .navigationBarTitle(title, displayMode: .inline)
        .navigationBarItems(
            leading: Button("返回") { root.pop() },
            trailing: HStack(spacing: 12) {
                Button(action: {
                    searching.toggle()
                    if !searching { query = "" }
                }) {
                    Image(systemName: searching ? "xmark" : "magnifyingglass")
                }
                Button("播放全部") { playAll() }
            }
        )
        .onAppear(perform: load)
    }

    private var searchBar: some View {
        HStack(spacing: 6) {
            Image(systemName: "magnifyingglass").foregroundColor(.secondary)
            TextField("搜索章节名", text: $query)
                .textFieldStyle(PlainTextFieldStyle())
            if !query.isEmpty {
                Button("清空") { query = "" }
                    .font(.caption)
                    .foregroundColor(.secondary)
            }
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 8)
        .background(theme.surface)
    }

    private func chapterRow(track: Track) -> some View {
        let state = playback.snapshot.trackStates[track.id]
        let isCurrent = playback.currentTrack?.id == track.id
        let completed = state?.completed == true
        return Button(action: { select(track: track) }) {
            HStack(spacing: 10) {
                Image(systemName: completed ? "checkmark.circle.fill" : (isCurrent ? "play.circle.fill" : "music.note"))
                    .foregroundColor(completed ? .green : (isCurrent ? theme.accent : .secondary))
                VStack(alignment: .leading, spacing: 3) {
                    Text(track.title)
                        .font(.subheadline)
                        .foregroundColor(isCurrent ? theme.accent : .primary)
                        .lineLimit(2)
                    Text(statusText(track.id))
                        .font(.caption2)
                        .foregroundColor(completed ? .green : .secondary)
                }
                Spacer()
            }
            .padding(10)
            .background(isCurrent ? theme.accent.opacity(0.1) : theme.surface)
            .cornerRadius(8)
        }
        .buttonStyle(PlainButtonStyle())
    }

    private func load() {
        tracks = SharedLibraryScanner.shared.cachedTracks(bookId: bookId)
        title = tracks.first?.bookTitle ?? (SharedLibraryScanner.shared.cachedBooks()
            .first { $0.id == bookId }?.title ?? "章节目录")
    }

    private func statusText(_ trackId: String) -> String {
        guard let state = playback.snapshot.trackStates[trackId] else { return "未听过" }
        if state.completed { return "已听完" }
        if state.positionMs > 0 {
            return "听到 \(formatPlayerTime(state.positionMs))"
        }
        return "未听过"
    }

    private func playAll() {
        pumpOnMain(SharedEvents.shared.playBook(
            tracks: tracks,
            startIndex: 0,
            startFromProgress: true,
            manualPick: false
        ))
        root.push(.player)
    }

    private func select(track: Track) {
        if playback.snapshot.currentBookId == bookId && !playback.playlist.isEmpty {
            let index = playback.playlist.firstIndex { $0.id == track.id }
                ?? tracks.firstIndex { $0.id == track.id }
                ?? 0
            pumpOnMain(SharedEvents.shared.seekToIndex(index: Int32(index)))
        } else {
            let index = max(0, tracks.firstIndex { $0.id == track.id } ?? 0)
            // manualPick=true 走 P4 pickResumeMs：已听完归零从头重播，未听完恢复进度
            pumpOnMain(SharedEvents.shared.playBook(
                tracks: tracks,
                startIndex: Int32(index),
                startFromProgress: false,
                manualPick: true
            ))
        }
        root.push(.player)
    }
}
