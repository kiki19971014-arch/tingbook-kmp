import Foundation
import WebKit

/// WKWebView Cookie 提取器（iOS 11+）：
/// WKHTTPCookieStore 与 URLSession/HTTPCookieStorage 不共享，必须按 domain/path 手工拼 Cookie 头；
/// 禁用 setCookiePolicy(.all)（iOS 17+ only）；__puus 常由跨站域下发，使用 Observer + 延迟重试 + 手动按钮兜底。
final class CookieExtractor: NSObject, WKHTTPCookieStoreObserver {
    private let webView: WKWebView
    private let onCookies: (String) -> Void
    private var retryWorkItems: [DispatchWorkItem] = []
    private var lastCookieHeader = ""

    init(webView: WKWebView, onCookies: @escaping (String) -> Void) {
        self.webView = webView
        self.onCookies = onCookies
        super.init()
        webView.configuration.websiteDataStore.httpCookieStore.add(self)
    }

    deinit {
        webView.configuration.websiteDataStore.httpCookieStore.remove(self)
        retryWorkItems.forEach { $0.cancel() }
    }

    func cookiesDidChange(in cookieStore: WKHTTPCookieStore) {
        scheduleExtraction(delays: [0.5, 1.5, 3.0])
    }

    /// 立即读取（供手动「读取 Cookie」按钮兜底）
    func extractNow() {
        readAllCookies { [weak self] header in
            guard let self = self, !header.isEmpty else { return }
            self.onCookies(header)
        }
    }

    func scheduleExtraction(delays: [TimeInterval] = [0.5, 1.5, 3.0]) {
        retryWorkItems.forEach { $0.cancel() }
        retryWorkItems.removeAll()
        for delay in delays {
            let work = DispatchWorkItem { [weak self] in
                self?.extractNow()
            }
            retryWorkItems.append(work)
            DispatchQueue.main.asyncAfter(deadline: .now() + delay, execute: work)
        }
    }

    func readAllCookies(completion: @escaping (String) -> Void) {
        webView.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies in
            let header = Self.cookieHeader(from: cookies)
            completion(header)
        }
    }

    /// 按 domain/path 筛选合并成原始 Cookie 头字符串（不依赖 iOS 17 setCookiePolicy）
    static func cookieHeader(from cookies: [HTTPCookie], matchingDomain suffix: String? = nil) -> String {
        let sorted = cookies
            .filter { cookie in
                guard let domain = cookie.domain.lowercased() as String? else { return false }
                if let suffix = suffix, !domain.contains(suffix.lowercased()) { return false }
                return true
            }
            .sorted { lhs, rhs in
                if lhs.domain != rhs.domain { return lhs.domain < rhs.domain }
                return lhs.path < rhs.path
            }
        var seen = Set<String>()
        var parts: [String] = []
        for cookie in sorted where !cookie.isSessionOnly || cookie.expiresDate != nil {
            let pair = "\(cookie.name)=\(cookie.value)"
            if seen.insert(cookie.name).inserted {
                parts.append(pair)
            }
        }
        return parts.joined(separator: "; ")
    }

    /// 判断是否已拿到夸克 __puus 或百度 BDUSS 关键 Cookie
    static func hasAuthCookie(_ header: String, source: String) -> Bool {
        if source.uppercased() == "BAIDU" { return header.contains("BDUSS=") }
        return header.contains("__puus=")
    }
}
