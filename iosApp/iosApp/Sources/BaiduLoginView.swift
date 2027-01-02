import SwiftUI
import TingBookShared
import WebKit

/// 百度网盘登录页：提取 BDUSS Cookie 并持久化到 Keychain + P3 镜像。
/// WKWebView 与 CookieExtractor 由 class 控制器持有，避免 SwiftUI struct 无法赋值/weak self。
final class BaiduLoginController: NSObject, ObservableObject {
    let webView: WKWebView = {
        let view = WKWebView(frame: .zero)
        view.customUserAgent = loginWebViewUA
        return view
    }()
    var onCookies: ((String) -> Void)?
    private var extractor: CookieExtractor?

    lazy var finishHandler: () -> Void = { [weak self] in
        self?.scheduleExtraction()
    }

    func attach() {
        guard extractor == nil else { return }
        let extractor = CookieExtractor(webView: webView) { [weak self] header in
            DispatchQueue.main.async {
                self?.onCookies?(header)
            }
        }
        self.extractor = extractor
        if let url = URL(string: "https://pan.baidu.com/") {
            webView.load(URLRequest(url: url))
        }
    }

    func scheduleExtraction() {
        extractor?.scheduleExtraction()
    }

    func extractNow() {
        extractor?.extractNow()
    }
}

struct BaiduLoginView: View {
    @Environment(\.presentationMode) private var presentation
    @StateObject private var controller = BaiduLoginController()
    @State private var cookieText = ""
    @State private var status = "请在 WebView 中登录百度网盘"

    var body: some View {
        VStack(spacing: 8) {
            HStack {
                Button("返回") { presentation.wrappedValue.dismiss() }
                Spacer()
                Button("读取 Cookie") { controller.extractNow() }
            }
            .padding(.horizontal)

            Text(status)
                .font(.footnote)
                .foregroundColor(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal)

            BaiduWebViewContainer(webView: controller.webView, onFinish: controller.finishHandler)

            ScrollView {
                Text(cookieText.isEmpty ? "尚未提取到 Cookie" : cookieText)
                    .font(.caption2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding()
            }
            .frame(height: 120)

            Button("保存并启用百度 Cookie") { saveCookie(cookieText) }
                .disabled(cookieText.isEmpty)
                .padding()
        }
        .navigationBarTitle("百度登录", displayMode: .inline)
        .onAppear { attachExtractor() }
    }

    private func attachExtractor() {
        let cookieBinding = $cookieText
        let statusBinding = $status
        controller.onCookies = { (header: String) in
            cookieBinding.wrappedValue = header
            if CookieExtractor.hasAuthCookie(header, source: "BAIDU") {
                statusBinding.wrappedValue = "已检测到 BDUSS，可保存"
            }
        }
        controller.attach()
    }

    private func saveCookie(_ cookie: String) {
        guard !cookie.isEmpty else { return }
        KeychainStore.shared.set(cookie, for: "baidu_cookie")
        DarwinPlatformRegistration.shared.putSettingsString(key: "baidu_cookie", value: cookie, commit: true)
        DarwinPlatformRegistration.shared.saveCredentialSnapshot(
            quarkCookie: KeychainStore.shared.string(for: "quark_cookie") ?? "",
            baiduCookie: cookie
        )
        status = "已保存到 Keychain 与 P3 镜像"
        presentation.wrappedValue.dismiss()
    }
}

struct BaiduWebViewContainer: UIViewRepresentable {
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
