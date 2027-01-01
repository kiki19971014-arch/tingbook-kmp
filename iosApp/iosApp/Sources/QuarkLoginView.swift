import SwiftUI
import WebKit

/// 夸克网盘登录页：WKWebView + CookieExtractor + Keychain + P3 镜像同步。
/// iOS 14 兼容：无 .task / .refreshable / AsyncImage / NavigationStack / setCookiePolicy(.all)。
struct QuarkLoginView: View {
    @Environment(\.presentationMode) private var presentation
    @State private var cookieText = ""
    @State private var status = "请在 WebView 中登录夸克网盘"
    private let webView = WKWebView(frame: .zero)
    private var extractor: CookieExtractor?

    var body: some View {
        VStack(spacing: 8) {
            HStack {
                Button("返回") { presentation.wrappedValue.dismiss() }
                Spacer()
                Button("读取 Cookie") { readManually() }
            }
            .padding(.horizontal)

            Text(status)
                .font(.footnote)
                .foregroundColor(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal)

            QuarkWebViewContainer(webView: webView, onFinish: { [weak self] in
                self?.extractor?.scheduleExtraction()
            })

            ScrollView {
                Text(cookieText.isEmpty ? "尚未提取到 Cookie" : cookieText)
                    .font(.caption2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding()
            }
            .frame(height: 120)

            Button("保存并启用夸克 Cookie") {
                saveCookie(cookieText)
            }
            .disabled(cookieText.isEmpty)
            .padding()
        }
        .navigationBarTitle("夸克登录", displayMode: .inline)
        .onAppear { attachExtractor() }
    }

    private func attachExtractor() {
        guard extractor == nil else { return }
        let extractor = CookieExtractor(webView: webView) { header in
            DispatchQueue.main.async {
                self.cookieText = header
                if CookieExtractor.hasAuthCookie(header, source: "QUARK") {
                    self.status = "已检测到 __puus，可保存"
                }
            }
        }
        self.extractor = extractor
        if let url = URL(string: "https://pan.quark.cn/") {
            webView.load(URLRequest(url: url))
        }
    }

    private func readManually() {
        extractor?.extractNow()
    }

    private func saveCookie(_ cookie: String) {
        guard !cookie.isEmpty else { return }
        KeychainStore.shared.set(cookie, for: "quark_cookie")
        DarwinPlatformRegistration.putSettingsString(key: "quark_cookie", value: cookie, commit: true)
        DarwinPlatformRegistration.updateQuarkCookieMirror(cookie: cookie)
        status = "已保存到 Keychain 与 P3 镜像"
        presentation.wrappedValue.dismiss()
    }
}

/// UIViewRepresentable 包装 WKWebView（iOS 14 可用）
struct QuarkWebViewContainer: UIViewRepresentable {
    let webView: WKWebView
    let onFinish: () -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onFinish: onFinish) }

    func makeUIView(context: Context) -> WKWebView {
        webView.navigationDelegate = context.coordinator
        return webView
    }

    func updateUIView(_ uiView: WKWebView, context: Context) {}

    final class Coordinator: NSObject, WKNavigationDelegate {
        let onFinish: () -> Void
        init(onFinish: @escaping () -> Void) { self.onFinish = onFinish }

        func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
            onFinish()
        }
    }
}
