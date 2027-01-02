import SwiftUI
import TingBookShared
import WebKit

/// 夸克网盘登录页：WKWebView + CookieExtractor + Keychain + P3 镜像同步。
/// iOS 14 兼容：无 .task / .refreshable / AsyncImage / NavigationStack / setCookiePolicy(.all)。
/// WKWebView 与 CookieExtractor 由 class 控制器持有，避免 SwiftUI struct 无法赋值/weak self。
final class QuarkLoginController: NSObject, ObservableObject {
    let webView: WKWebView = {
        let view = WKWebView(frame: .zero)
        view.customUserAgent = loginWebViewUA
        return view
    }()
    var onCookies: ((String) -> Void)?
    private var extractor: CookieExtractor?

    /// 控制器自持有的弱引用回调，避免 webView → delegate → closure → controller 循环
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
        if let url = URL(string: "https://pan.quark.cn/") {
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

struct QuarkLoginView: View {
    @Environment(\.presentationMode) private var presentation
    @StateObject private var controller = QuarkLoginController()
    @State private var cookieText = ""
    @State private var status = "请在 WebView 中登录夸克网盘，登录后自动读取；若未自动读取，等两秒再点『读取 Cookie』"
    @State private var saving = false
    @State private var onSaved: ((String) -> Void)?

    init(onSaved: ((String) -> Void)? = nil) {
        _onSaved = State(initialValue: onSaved)
    }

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

            QuarkWebViewContainer(webView: controller.webView, onFinish: controller.finishHandler)

            ScrollView {
                Text(cookieText.isEmpty ? "尚未提取到 Cookie" : cookieText)
                    .font(.caption2)
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .padding()
            }
            .frame(height: 120)

            Button(saving ? "正在校验…" : "保存并启用夸克 Cookie") {
                saveCookie(cookieText)
            }
            .disabled(cookieText.isEmpty || saving)
            .padding()
        }
        .navigationBarTitle("夸克登录", displayMode: .inline)
        .onAppear { attachExtractor() }
    }

    private func attachExtractor() {
        let cookieBinding = $cookieText
        let statusBinding = $status
        controller.onCookies = { (header: String) in
            cookieBinding.wrappedValue = header
            if CookieExtractor.hasAuthCookie(header, source: "QUARK") {
                statusBinding.wrappedValue = "已检测到登录态与下载签名，可保存"
            }
        }
        controller.attach()
    }

    private func saveCookie(_ cookie: String) {
        guard !cookie.isEmpty, !saving else { return }
        saving = true
        status = "正在校验夸克登录态与下载签名…"
        let savingBinding = $saving
        let statusBinding = $status
        let presentationBinding = $presentation
        let onSavedCopy = onSaved
        let adapter = DarwinValidateCallbackAdapter { finalCookie, error in
            DispatchQueue.main.async {
                savingBinding.wrappedValue = false
                if !error.isEmpty {
                    statusBinding.wrappedValue = "登录失败：\(error)"
                    return
                }
                let accepted = finalCookie.isEmpty ? cookie : finalCookie
                KeychainStore.shared.set(accepted, for: "quark_cookie")
                DarwinPlatformRegistration.shared.putSettingsString(
                    key: "quark_cookie", value: accepted, commit: true
                )
                DarwinPlatformRegistration.shared.saveCredentialSnapshot(
                    quarkCookie: accepted,
                    baiduCookie: KeychainStore.shared.string(for: "baidu_cookie") ?? ""
                )
                DarwinPlatformRegistration.shared.updateQuarkCookieMirror(cookie: accepted)
                presentationBinding.wrappedValue.dismiss()
                onSavedCopy?(accepted)
            }
        }
        SharedLibraryScanner.shared.validateCookie(sourceName: "QUARK", cookie: cookie, callback: adapter)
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
