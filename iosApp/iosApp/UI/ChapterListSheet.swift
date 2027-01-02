import SwiftUI
import TingBookShared

/// P6 T04 固定高度贴底章节弹窗：搜索 + 锚点定位当前集（上方留 3 集）+ 已听完/听到 mm:ss
struct ChapterListSheet: View {
    @EnvironmentObject private var playback: PlaybackStateStore
    let onDismiss: () -> Void
    @State private var query = ""

    private var playlist: [Track] { playback.playlist }

    private var filtered: [(index: Int, track: Track)] {
        let kw = query.trimmingCharacters(in: .whitespacesAndNewlines)
        return playlist.enumerated().filter { pair in
            kw.isEmpty || pair.element.title.localizedCaseInsensitiveContains(kw)
        }.map { (index: $0.offset, track: $0.element) }
    }

    private var anchorId: String? {
        let current = playback.currentIndex
        let anchor = max(0, current - 3)
        if let match = filtered.first(where: { $0.index == anchor }) { return match.track.id }
        return filtered.first?.track.id
    }

    private var currentId: String? {
        let idx = playback.currentIndex
        return filtered.first(where: { $0.index == idx })?.track.id
    }

    var body: some View {
        ZStack(alignment: .bottom) {
            Color.black.opacity(0.4)
                .edgesIgnoringSafeArea(.all)
                .onTapGesture(perform: onDismiss)

            VStack(spacing: 0) {
                HStack(spacing: 8) {
                    Text("选集（\(playlist.count) 集）").font(.headline)
                    Spacer()
                    Button("定位当前") {
                        if let id = currentId {
                            withAnimation { chapterProxy?.scrollTo(id, anchor: .top) }
                        }
                    }
                    .font(.caption)
                    Button("关闭") { onDismiss() }
                }
                .padding(.horizontal)

                HStack(spacing: 6) {
                    Image(systemName: "magnifyingglass").foregroundColor(.secondary)
                    TextField("搜索章节名", text: $query)
                        .textFieldStyle(PlainTextFieldStyle())
                    if !query.isEmpty {
                        Button("清空") { query = "" }.font(.caption).foregroundColor(.secondary)
                    }
                }
                .padding(.horizontal)
                .padding(.vertical, 8)
                .background(Color(UIColor.secondarySystemBackground))

                ScrollViewReader { proxy in
                    ScrollView {
                        LazyVStack(spacing: 6) {
                            ForEach(filtered, id: \.track.id) { entry in
                                chapterRow(index: entry.index, track: entry.track)
                            }
                        }
                        .padding(.horizontal)
                        .padding(.vertical, 8)
                    }
                    .onAppear {
                        chapterProxy = proxy
                        if let id = anchorId {
                            DispatchQueue.main.async {
                                proxy.scrollTo(id, anchor: .top)
                            }
                        }
                    }
                }
            }
            .frame(height: UIScreen.main.bounds.height * 0.62)
            .background(Color(UIColor.systemBackground))
            .cornerRadius(16, corners: [.topLeft, .topRight])
        }
        .edgesIgnoringSafeArea(.bottom)
    }

    @State private var chapterProxy: ScrollViewProxy?

    private func chapterRow(index: Int, track: Track) -> some View {
        let state = playback.snapshot.trackStates[track.id]
        let isCurrent = index == playback.currentIndex
        let status: String = {
            if state?.completed == true { return "已听完" }
            if let pos = state?.positionMs.int64Value, pos > 0 {
                return "听到 \(formatPlayerTime(pos))"
            }
            return "未听过"
        }()
        return Button(action: {
            pumpOnMain(SharedEvents.shared.seekToIndex(index: Int32(index)))
            onDismiss()
        }) {
            HStack(spacing: 10) {
                Image(systemName: isCurrent ? "play.circle.fill" : "music.note")
                    .foregroundColor(isCurrent ? .orange : .secondary)
                VStack(alignment: .leading, spacing: 2) {
                    Text("\(index + 1). \(track.title)")
                        .font(.subheadline)
                        .foregroundColor(isCurrent ? .orange : .primary)
                        .lineLimit(2)
                    Text(status)
                        .font(.caption2)
                        .foregroundColor(state?.completed == true ? .green : .secondary)
                }
                Spacer()
            }
            .padding(10)
            .background(isCurrent ? Color.orange.opacity(0.1) : Color(UIColor.secondarySystemBackground))
            .cornerRadius(8)
        }
        .buttonStyle(PlainButtonStyle())
    }
}

extension View {
    func cornerRadius(_ radius: CGFloat, corners: UIRectCorner) -> some View {
        clipShape(RoundedCorner(radius: radius, corners: corners))
    }
}

struct RoundedCorner: Shape {
    var radius: CGFloat = 12
    var corners: UIRectCorner = .allCorners

    func path(in rect: CGRect) -> Path {
        let path = UIBezierPath(
            roundedRect: rect,
            byRoundingCorners: corners,
            cornerRadii: CGSize(width: radius, height: radius)
        )
        return Path(path.cgPath)
    }
}
