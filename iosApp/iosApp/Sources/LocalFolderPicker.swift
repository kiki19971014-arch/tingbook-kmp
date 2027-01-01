import Foundation
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// 本地文件夹授权（iOS 14.0+）：
/// UIDocumentPickerViewController(forOpeningContentTypes: [.folder], asCopy: false) +
/// security-scoped bookmarkData(.withSecurityScope)，重启 resolve 并 startAccessingSecurityScopedResource()。
struct LocalFolderPicker: UIViewControllerRepresentable {
    let onPick: (URL) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onPick: onPick) }

    func makeUIViewController(context: Context) -> UIDocumentPickerViewController {
        let picker = UIDocumentPickerViewController(forOpeningContentTypes: [UTType.folder], asCopy: false)
        picker.allowsMultipleSelection = false
        picker.delegate = context.coordinator
        return picker
    }

    func updateUIViewController(_ uiViewController: UIDocumentPickerViewController, context: Context) {}

    final class Coordinator: NSObject, UIDocumentPickerDelegate {
        let onPick: (URL) -> Void
        init(onPick: @escaping (URL) -> Void) { self.onPick = onPick }

        func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
            guard let url = urls.first else { return }
            guard url.startAccessingSecurityScopedResource() else { return }
            defer { url.stopAccessingSecurityScopedResource() }
            LocalBookmarkStore.shared.saveBookmark(for: url)
            onPick(url)
        }
    }
}

/// security-scoped bookmark 持久化与重启恢复
final class LocalBookmarkStore {
    static let shared = LocalBookmarkStore()
    private let key = "tingbook_local_folder_bookmark"

    private init() {}

    func saveBookmark(for url: URL) {
        do {
            let data = try url.bookmarkData(
                options: [.withSecurityScope],
                includingResourceValuesForKeys: nil,
                relativeTo: nil
            )
            UserDefaults.standard.set(data, forKey: key)
            DarwinPlatformRegistration.putSettingsString(key: "local_root", value: url.path, commit: true)
        } catch {
            DarwinPlatformRegistration.logDiagnostics(tag: "Bookmark", message: "save failed: \(error)")
        }
    }

    func resolveBookmark() -> URL? {
        guard let data = UserDefaults.standard.data(forKey: key) else { return nil }
        var stale = false
        guard let url = try? URL(
            resolvingBookmarkData: data,
            options: [.withSecurityScope],
            relativeTo: nil,
            bookmarkDataIsStale: &stale
        ) else { return nil }
        return url.startAccessingSecurityScopedResource() ? url : nil
    }

    func clear() {
        UserDefaults.standard.removeObject(forKey: key)
        DarwinPlatformRegistration.removeSetting(key: "local_root")
    }
}
