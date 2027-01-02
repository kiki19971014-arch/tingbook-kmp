import Foundation
import SwiftUI
import TingBookShared
import UIKit
import UniformTypeIdentifiers

/// 本地文件夹授权（iOS 14.0+）：
/// UIDocumentPickerViewController(forOpeningContentTypes: [.folder], asCopy: false) +
/// security-scoped bookmark（iOS 下隐式安全域，不使用 macOS-only .withSecurityScope）+ startAccessingSecurityScopedResource()。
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
                options: [],
                includingResourceValuesForKeys: nil,
                relativeTo: nil
            )
            UserDefaults.standard.set(data, forKey: key)
            DarwinPlatformRegistration.shared.putSettingsString(key: "local_root", value: url.path, commit: true)
        } catch {
            DarwinPlatformRegistration.shared.logDiagnostics(tag: "Bookmark", message: "save failed: \(error)")
        }
    }

    func resolveBookmark() -> URL? {
        guard let data = UserDefaults.standard.data(forKey: key) else { return nil }
        var stale = false
        guard let url = try? URL(
            resolvingBookmarkData: data,
            options: [],
            relativeTo: nil,
            bookmarkDataIsStale: &stale
        ) else { return nil }
        return url.startAccessingSecurityScopedResource() ? url : nil
    }

    func clear() {
        UserDefaults.standard.removeObject(forKey: key)
        DarwinPlatformRegistration.shared.removeSetting(key: "local_root")
    }
}
