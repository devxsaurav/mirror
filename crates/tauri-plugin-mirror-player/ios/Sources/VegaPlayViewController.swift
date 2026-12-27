import UIKit
import WebKit

/// Full-screen player for vegaplay.im.
///
/// The page is untrusted: it gets its own `WKWebView` with a non-persistent data store, no script
/// message handlers or injected scripts, and therefore no route into Tauri or the app.
final class VegaPlayViewController: UIViewController, WKNavigationDelegate, WKUIDelegate {
  static let allowedHost = "vegaplay.im"

  static func isAllowedTopLevel(_ url: URL) -> Bool {
    url.scheme?.lowercased() == "https"
      && url.host?.lowercased() == allowedHost
      && (url.port == nil || url.port == 443)
      && url.user == nil
      && url.password == nil
  }

  private let pageURL: URL
  private let onClose: () -> Void
  private var webView: WKWebView?
  private var hasCommitted = false
  private let spinner = UIActivityIndicatorView(style: .large)
  private let errorStack = UIStackView()
  private let errorLabel = UILabel()

  init(url: URL, onClose: @escaping () -> Void) {
    self.pageURL = url
    self.onClose = onClose
    super.init(nibName: nil, bundle: nil)
  }

  @available(*, unavailable)
  required init?(coder: NSCoder) {
    fatalError("init(coder:) is not supported")
  }

  override var preferredStatusBarStyle: UIStatusBarStyle { .lightContent }

  override func viewDidLoad() {
    super.viewDidLoad()
    view.backgroundColor = .black
    navigationItem.leftBarButtonItem = UIBarButtonItem(
      barButtonSystemItem: .close, target: self, action: #selector(closeTapped))
    navigationItem.rightBarButtonItem = UIBarButtonItem(
      barButtonSystemItem: .refresh, target: self, action: #selector(retryTapped))
    navigationItem.rightBarButtonItem?.accessibilityLabel = "Retry"

    spinner.color = .white
    spinner.hidesWhenStopped = true

    errorLabel.textColor = .white
    errorLabel.numberOfLines = 0
    errorLabel.textAlignment = .center
    errorLabel.font = .preferredFont(forTextStyle: .body)
    errorLabel.adjustsFontForContentSizeCategory = true
    let retry = UIButton(type: .system)
    retry.setTitle("Retry", for: .normal)
    retry.titleLabel?.font = .preferredFont(forTextStyle: .headline)
    retry.addTarget(self, action: #selector(retryTapped), for: .touchUpInside)
    errorStack.axis = .vertical
    errorStack.spacing = 16
    errorStack.alignment = .center
    errorStack.addArrangedSubview(errorLabel)
    errorStack.addArrangedSubview(retry)
    errorStack.isHidden = true

    for subview in [spinner, errorStack] as [UIView] {
      subview.translatesAutoresizingMaskIntoConstraints = false
      view.addSubview(subview)
    }
    NSLayoutConstraint.activate([
      spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
      spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor),
      errorStack.centerYAnchor.constraint(equalTo: view.centerYAnchor),
      errorStack.leadingAnchor.constraint(equalTo: view.layoutMarginsGuide.leadingAnchor),
      errorStack.trailingAnchor.constraint(equalTo: view.layoutMarginsGuide.trailingAnchor),
    ])

    load()
  }

  /// Stops all media and drops the page. Safe to call more than once.
  func tearDown() {
    guard let webView = webView else { return }
    self.webView = nil
    if #available(iOS 15.0, *) {
      webView.pauseAllMediaPlayback(completionHandler: nil)
    }
    webView.navigationDelegate = nil
    webView.uiDelegate = nil
    webView.stopLoading()
    webView.removeFromSuperview()
  }

  /// Retry always starts from a fresh web view, which also recovers from a dead content process.
  private func load() {
    tearDown()
    hasCommitted = false
    errorStack.isHidden = true
    spinner.startAnimating()

    let configuration = WKWebViewConfiguration()
    configuration.websiteDataStore = .nonPersistent()
    configuration.allowsInlineMediaPlayback = true
    configuration.allowsPictureInPictureMediaPlayback = true
    if #available(iOS 15.4, *) {
      configuration.preferences.isElementFullscreenEnabled = true
    }

    let webView = WKWebView(frame: .zero, configuration: configuration)
    webView.navigationDelegate = self
    webView.uiDelegate = self
    webView.isOpaque = false
    webView.backgroundColor = .black
    webView.scrollView.backgroundColor = .black
    webView.translatesAutoresizingMaskIntoConstraints = false
    view.insertSubview(webView, at: 0)
    NSLayoutConstraint.activate([
      webView.topAnchor.constraint(equalTo: view.safeAreaLayoutGuide.topAnchor),
      webView.bottomAnchor.constraint(equalTo: view.bottomAnchor),
      webView.leadingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.leadingAnchor),
      webView.trailingAnchor.constraint(equalTo: view.safeAreaLayoutGuide.trailingAnchor),
    ])
    self.webView = webView
    webView.load(URLRequest(url: pageURL, timeoutInterval: 30))
  }

  private func showError(_ message: String) {
    tearDown()
    spinner.stopAnimating()
    errorLabel.text = message
    errorStack.isHidden = false
    UIAccessibility.post(notification: .screenChanged, argument: errorLabel)
  }

  @objc private func retryTapped() {
    load()
  }

  @objc private func closeTapped() {
    onClose()
  }

  override func accessibilityPerformEscape() -> Bool {
    onClose()
    return true
  }

  // MARK: - WKNavigationDelegate

  func webView(
    _ webView: WKWebView,
    decidePolicyFor navigationAction: WKNavigationAction,
    decisionHandler: @escaping (WKNavigationActionPolicy) -> Void
  ) {
    // No target frame means a new window: popups are never opened.
    guard let target = navigationAction.targetFrame, let url = navigationAction.request.url else {
      decisionHandler(.cancel)
      return
    }
    if !target.isMainFrame {
      // The site's own embeds may live elsewhere; app-launching schemes may not.
      let scheme = url.scheme?.lowercased() ?? ""
      decisionHandler(["https", "about", "blob", "data"].contains(scheme) ? .allow : .cancel)
      return
    }
    if Self.isAllowedTopLevel(url) {
      decisionHandler(.allow)
      return
    }
    decisionHandler(.cancel)
    // Once the player page is up, a blocked redirect is just ignored.
    if !hasCommitted {
      showError("The player tried to leave vegaplay.im, so it was blocked.")
    }
  }

  func webView(
    _ webView: WKWebView,
    decidePolicyFor navigationResponse: WKNavigationResponse,
    decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void
  ) {
    // 403, 429 and 503 are left to render: browser checks use them and finish on their own.
    if navigationResponse.isForMainFrame,
      let status = (navigationResponse.response as? HTTPURLResponse)?.statusCode,
      [404, 410, 500, 502, 504].contains(status)
    {
      decisionHandler(.cancel)
      showError("vegaplay.im could not load this title (HTTP \(status)).")
      return
    }
    decisionHandler(.allow)
  }

  func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
    hasCommitted = true
    spinner.stopAnimating()
  }

  func webView(
    _ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!,
    withError error: Error
  ) {
    handleFailure(error)
  }

  func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
    handleFailure(error)
  }

  func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
    showError("The player stopped unexpectedly.")
  }

  private func handleFailure(_ error: Error) {
    let nsError = error as NSError
    // A newer navigation replacing this one, or our own policy cancel, is not a failure.
    if nsError.domain == NSURLErrorDomain && nsError.code == NSURLErrorCancelled { return }
    if nsError.domain == "WebKitErrorDomain" && nsError.code == 102 { return }
    showError("Could not load the player. \(nsError.localizedDescription)")
  }

  // MARK: - WKUIDelegate

  func webView(
    _ webView: WKWebView,
    createWebViewWith configuration: WKWebViewConfiguration,
    for navigationAction: WKNavigationAction,
    windowFeatures: WKWindowFeatures
  ) -> WKWebView? {
    nil
  }
}
