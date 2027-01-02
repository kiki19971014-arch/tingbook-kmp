import SwiftUI
import UIKit

/// P6 T03 1:1 封面：有可直取图片则展示，否则用 accent 渐变 + 文件夹/耳机图标（对齐 Android BookCover）
struct BookCoverView: View {
    let coverPath: String
    let isFolder: Bool
    let accent: Color
    @State private var image: UIImage?

    var body: some View {
        ZStack {
            if let loaded = image {
                Image(uiImage: loaded)
                    .resizable()
                    .scaledToFill()
            } else {
                LinearGradient(
                    gradient: Gradient(colors: [accent, accent.opacity(0.55)]),
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                Image(systemName: isFolder ? "folder.fill" : "headphones")
                    .font(.system(size: 28, weight: .medium))
                    .foregroundColor(.white)
            }
        }
        .clipped()
        .cornerRadius(8)
        .aspectRatio(1, contentMode: .fit)
        .onAppear(perform: loadCover)
    }

    private func loadCover() {
        guard image == nil,
              coverPath.hasPrefix("http://") || coverPath.hasPrefix("https://") || coverPath.hasPrefix("file://"),
              let url = URL(string: coverPath) else { return }
        DispatchQueue.global(qos: .utility).async {
            let loaded = (try? Data(contentsOf: url)).flatMap { UIImage(data: $0) }
            DispatchQueue.main.async {
                self.image = loaded
            }
        }
    }
}
