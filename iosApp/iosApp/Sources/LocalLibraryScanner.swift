import Foundation
import TingBookShared

/// P6 §3.5 本地授权目录递归枚举 → [DarwinLocalAudioEntry] → DarwinLibraryScanner.setLocalEntries。
/// 与 Android AudioExtensions.CLOUD_AUDIO_EXT 对齐，章节自然排序复用 Kotlin commonMain naturalCompare。
final class LocalLibraryScanner {
    static let shared = LocalLibraryScanner()

    private let audioExt: Set<String> = [
        "mp3", "m4a", "m4b", "aac", "flac", "wav", "ogg", "opus", "wma", "ape", "mp4", "m4v"
    ]

    private init() {}

    /// 在授权目录内枚举音频并触发一次书单刷新；回调在主线程执行。
    func scan(url: URL, onDone: @escaping () -> Void) {
        let didStartAccess = url.startAccessingSecurityScopedResource()
        let rootPath = url.path
        DispatchQueue.global(qos: .userInitiated).async {
            let entries = self.collect(rootPath: rootPath)
            DispatchQueue.main.async {
                SharedLibraryScanner.shared.setLocalEntries(entries: entries)
                SharedLibraryScanner.shared.saveLocalRoot(path: rootPath)
                if didStartAccess { url.stopAccessingSecurityScopedResource() }
                onDone()
            }
        }
    }

    /// 同步枚举（供调试与重启恢复场景复用）
    func collect(rootPath: String) -> [DarwinLocalAudioEntry] {
        let fm = FileManager.default
        guard let subpaths = fm.subpaths(atPath: rootPath), !subpaths.isEmpty else { return [] }
        var groups: [String: [(title: String, path: String, size: Int64, ext: String)]] = [:]

        for sub in subpaths {
            let ext = (sub as NSString).pathExtension.lowercased()
            guard audioExt.contains(ext) else { continue }
            let fullPath = (rootPath as NSString).appendingPathComponent(sub)
            var isDir: ObjCBool = false
            guard fm.fileExists(atPath: fullPath, isDirectory: &isDir), !isDir.boolValue else { continue }
            let parent = (fullPath as NSString).deletingLastPathComponent
            let bookKey = parent == rootPath ? "__root__" : parent
            let filename = (fullPath as NSString).lastPathComponent
            let title = (filename as NSString).deletingPathExtension
            let size = (try? fm.attributesOfItem(atPath: fullPath)[.size] as? NSNumber)?.int64Value ?? 0
            groups[bookKey, default: []].append((title: title, path: fullPath, size: size, ext: ext))
        }

        var result: [DarwinLocalAudioEntry] = []
        for (bookKey, rawTracks) in groups {
            let sorted = rawTracks.sorted { a, b in
                SharedLibraryScanner.shared.naturalCompare(a: a.title, b: b.title) < 0
            }
            let parentDir = bookKey == "__root__" ? rootPath : bookKey
            let folderName = (parentDir as NSString).lastPathComponent
            let displayName = bookKey == "__root__" ? "默认书单" : folderName
            let relativeGroup = bookKey == "__root__"
                ? ""
                : String(parentDir.dropFirst(rootPath.count)).trimmingCharacters(in: CharacterSet(charactersIn: "/"))
            let group = relativeGroup
            for (idx, track) in sorted.enumerated() {
                result.append(DarwinLocalAudioEntry(
                    bookKey: bookKey,
                    bookTitle: displayName,
                    shortTitle: displayName,
                    group: group,
                    trackPath: track.path,
                    trackTitle: track.title,
                    index: Int32(idx),
                    size: KotlinLong(value: track.size),
                    ext: track.ext
                ))
            }
        }
        return result
    }
}
