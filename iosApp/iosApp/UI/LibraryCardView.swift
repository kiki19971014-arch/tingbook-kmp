import SwiftUI
import TingBookShared

/// P6 T03 书架卡片：书夹与书共用一套 3 列网格布局（对齐 LibraryScreen.FolderCard / BookCard）
struct LibraryCardView: View {
    let item: DarwinLibraryItem
    let accent: Color
    let onTap: () -> Void
    let onContinue: () -> Void

    var body: some View {
        ZStack(alignment: .bottom) {
            VStack(alignment: .leading, spacing: 3) {
                ZStack(alignment: .bottomTrailing) {
                    BookCoverView(coverPath: item.coverPath, isFolder: item.isFolder, accent: accent)
                    if item.isFolder {
                        HStack(spacing: 2) {
                            Image(systemName: "folder.fill").font(.system(size: 8))
                            Text("\(item.bookCount) 册").font(.system(size: 9))
                        }
                        .foregroundColor(.white)
                        .padding(.horizontal, 5)
                        .padding(.vertical, 2)
                        .background(Color.black.opacity(0.55))
                        .cornerRadius(6)
                        .padding(4)
                    }
                }

                Text(item.title)
                    .font(.system(size: 11, weight: .regular))
                    .lineLimit(2)
                    .frame(maxWidth: .infinity, minHeight: 28, alignment: .topLeading)

                Text(item.subtitle)
                    .font(.system(size: 9))
                    .foregroundColor(.secondary)
                    .lineLimit(1)

                Text(item.progressText)
                    .font(.system(size: 9))
                    .foregroundColor(item.hasProgress ? accent : .secondary.opacity(0.75))
                    .lineLimit(1)

                GeometryReader { geo in
                    ZStack(alignment: .leading) {
                        Rectangle()
                            .fill(accent.opacity(0.15))
                            .frame(height: 2)
                        Rectangle()
                            .fill(accent)
                            .frame(width: geo.size.width * CGFloat(min(max(item.progressFraction, 0), 1)), height: 2)
                    }
                    .cornerRadius(1)
                }
                .frame(height: 2)

                Spacer(minLength: 28)
            }
            .padding(.all, 6)
            .contentShape(Rectangle())
            .onTapGesture(perform: onTap)

            Button(action: onContinue) {
                HStack(spacing: 3) {
                    Image(systemName: "play.fill").font(.system(size: 9))
                    Text(item.hasProgress ? "继续" : "播放").font(.system(size: 9))
                }
                .frame(maxWidth: .infinity, minHeight: 24)
                .background(accent.opacity(0.15))
                .foregroundColor(accent)
                .cornerRadius(12)
            }
            .buttonStyle(PlainButtonStyle())
            .padding(EdgeInsets(top: 0, leading: 6, bottom: 6, trailing: 6))
        }
        .background(Color(UIColor.secondarySystemBackground))
        .cornerRadius(10)
    }
}
