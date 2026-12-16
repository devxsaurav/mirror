import AVFoundation
import AVKit
import Foundation
import MediaPlayer
import SwiftRs
import Tauri
import UIKit

private struct SkipSegmentArg: Decodable {
  let startMs: Int64
  let endMs: Int64
  let source: String?
}

private struct SkipRangesArg: Decodable {
  let intro: SkipSegmentArg?
  let outro: SkipSegmentArg?
}

private struct SetSkipRangesArgs: Decodable {
  let introStartMs: Int64?
  let introEndMs: Int64?
  let outroStartMs: Int64?
  let outroEndMs: Int64?
  let introMode: String?
  let outroMode: String?
  let skipRanges: SkipRangesArg?
}

private struct OpenPlayerArgs: Decodable {
  let url: String
  let startMs: Int64?
  let title: String
  let subtitle: String?
  let artworkUrl: String?
  let preferredAudioLang: String?
  let preferredSubLang: String?
  let ott: String?
  let animeAudioEdition: String?
  let reuseActivePlayer: Bool?
  let skipIntroStartMs: Int64?
  let skipIntroEndMs: Int64?
  let skipOutroStartMs: Int64?
  let skipOutroEndMs: Int64?
  let skipIntroMode: String?
  let skipOutroMode: String?
  let skipRanges: SkipRangesArg?
}

private struct AudioSwitchFeedbackArgs: Decodable {
  let audioEdition: String?
  let errorMessage: String?
}

private enum NativeSkipMode: String {
  case manual
  case auto
  case off

  static func parse(_ raw: String?) -> NativeSkipMode {
    switch raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
    case "auto": return .auto
    case "off": return .off
    default: return .manual
    }
  }
}

private enum ActiveSkipSegment: Equatable {
  case intro(endMs: Int64)
  case outro(endMs: Int64)

  var buttonTitle: String {
    switch self {
    case .intro: return "Skip Intro"
    case .outro: return "Skip Outro"
    }
  }

  var endMs: Int64 {
    switch self {
    case .intro(let end), .outro(let end): return end
    }
  }
}

private final class NativeSegmentSkipper {
  private var introRange: (startMs: Int64, endMs: Int64)?
  private var outroRange: (startMs: Int64, endMs: Int64)?
  private var introMode: NativeSkipMode = .manual
  private var outroMode: NativeSkipMode = .manual
  private var skippedIntro = false
  private var skippedOutro = false
  private var manualOverrideIntro = false
  private var manualOverrideOutro = false
  private var lastPosMs: Int64?

  var hasAnyRange: Bool {
    introRange != nil || outroRange != nil
  }

  func configure(
    introStartMs: Int64?,
    introEndMs: Int64?,
    outroStartMs: Int64?,
    outroEndMs: Int64?,
    introMode: String?,
    outroMode: String?,
    preserveProgress: Bool = false
  ) {
    let nextIntro: (startMs: Int64, endMs: Int64)?
    if let s = introStartMs, let e = introEndMs, s >= 0, e > s + 1000 {
      nextIntro = (s, e)
    } else {
      nextIntro = nil
    }
    let nextOutro: (startMs: Int64, endMs: Int64)?
    if let s = outroStartMs, let e = outroEndMs, s >= 0, e > s + 1000 {
      nextOutro = (s, e)
    } else {
      nextOutro = nil
    }

    let introUnchanged = preserveProgress && introRange?.startMs == nextIntro?.startMs && introRange?.endMs == nextIntro?.endMs
    let outroUnchanged = preserveProgress && outroRange?.startMs == nextOutro?.startMs && outroRange?.endMs == nextOutro?.endMs

    introRange = nextIntro
    outroRange = nextOutro
    self.introMode = NativeSkipMode.parse(introMode)
    self.outroMode = NativeSkipMode.parse(outroMode)
    if !introUnchanged {
      skippedIntro = false
      manualOverrideIntro = false
    }
    if !outroUnchanged {
      skippedOutro = false
      manualOverrideOutro = false
    }
    if !preserveProgress {
      lastPosMs = nil
    }
  }

  func reset() {
    introRange = nil
    outroRange = nil
    introMode = .manual
    outroMode = .manual
    skippedIntro = false
    skippedOutro = false
    manualOverrideIntro = false
    manualOverrideOutro = false
    lastPosMs = nil
  }

  func markSkipped(_ segment: ActiveSkipSegment) {
    switch segment {
    case .intro:
      skippedIntro = true
    case .outro:
      skippedOutro = true
    }
  }

  func evaluate(positionMs: Int64) -> (visible: ActiveSkipSegment?, autoSkipTargetMs: Int64?) {
    if let prev = lastPosMs, abs(positionMs - prev) > 2500 {
      if let intro = introRange, positionMs >= intro.startMs, positionMs < intro.endMs {
        manualOverrideIntro = true
      }
      if let outro = outroRange, positionMs >= outro.startMs, positionMs < outro.endMs {
        manualOverrideOutro = true
      }
    }
    lastPosMs = positionMs

    if let intro = introRange, introMode != .off,
       positionMs >= intro.startMs, positionMs < intro.endMs - 500 {
      let seg = ActiveSkipSegment.intro(endMs: intro.endMs)
      if introMode == .auto && !skippedIntro && !manualOverrideIntro {
        skippedIntro = true
        return (nil, intro.endMs)
      }
      return (seg, nil)
    }

    if let outro = outroRange, outroMode != .off,
       positionMs >= outro.startMs, positionMs < outro.endMs - 500 {
      let seg = ActiveSkipSegment.outro(endMs: outro.endMs)
      if outroMode == .auto && !skippedOutro && !manualOverrideOutro {
        skippedOutro = true
        return (nil, outro.endMs)
      }
      return (seg, nil)
    }

    return (nil, nil)
  }
}

private final class SkipOverlayPassthroughView: UIView {
  var interactiveButtons: [UIButton] = []

  override func hitTest(_ point: CGPoint, with event: UIEvent?) -> UIView? {
    for button in interactiveButtons {
      guard let container = button.superview,
            !container.isHidden,
            container.alpha > 0.01 else {
        continue
      }
      let converted = button.convert(point, from: self)
      if button.bounds.contains(converted) {
        return button.hitTest(converted, with: event)
      }
    }
    return nil
  }
}

private struct ProgressPayload: Encodable {
  let positionMs: Int64
  let durationMs: Int64
  let playing: Bool
  let reason: String
}

private struct EndedPayload: Encodable {
  let positionMs: Int64
  let durationMs: Int64
}

private struct ErrorPayload: Encodable {
  let message: String
  let code: String?
  let statusCode: Int?
}

private struct ClosedPayload: Encodable {
  let positionMs: Int64
  let durationMs: Int64
}

private struct AudioSwitchPayload: Encodable {
  let audioEdition: String
  let positionMs: Int64
  let durationMs: Int64
}

private final class MirrorPlayerViewController: AVPlayerViewController {
  var onDidDismiss: (() -> Void)?
  var isPictureInPictureActive = false

  override func viewDidDisappear(_ animated: Bool) {
    super.viewDidDisappear(animated)
    if (isBeingDismissed || isMovingFromParent) && !isPictureInPictureActive {
      onDidDismiss?()
    }
  }
}

private enum TrackLanguageMatcher {
  private static let iso6392To1: [String: String] = [
    "eng": "en", "hin": "hi", "tam": "ta", "tel": "te", "mal": "ml",
    "kan": "kn", "ben": "bn", "mar": "mr", "guj": "gu", "pan": "pa",
    "urd": "ur", "spa": "es", "fra": "fr", "fre": "fr", "deu": "de",
    "ger": "de", "ita": "it", "por": "pt", "rus": "ru", "jpn": "ja",
    "kor": "ko", "zho": "zh", "chi": "zh", "ara": "ar", "tur": "tr",
    "tha": "th", "vie": "vi", "ind": "id", "msa": "ms", "may": "ms",
    "nld": "nl", "dut": "nl", "pol": "pl", "swe": "sv", "nor": "no",
    "dan": "da", "fin": "fi", "ces": "cs", "cze": "cs", "ell": "el",
    "gre": "el", "heb": "he", "fas": "fa", "per": "fa", "ukr": "uk",
    "ron": "ro", "rum": "ro", "hun": "hu", "fil": "tl", "tgl": "tl",
  ]

  private static let displayNames: [String: String] = [
    "en": "english", "hi": "hindi", "ta": "tamil", "te": "telugu",
    "ml": "malayalam", "kn": "kannada", "bn": "bengali", "mr": "marathi",
    "gu": "gujarati", "pa": "punjabi", "ur": "urdu", "es": "spanish",
    "fr": "french", "de": "german", "it": "italian", "pt": "portuguese",
    "ru": "russian", "ja": "japanese", "ko": "korean", "zh": "chinese",
    "ar": "arabic", "tr": "turkish", "th": "thai", "vi": "vietnamese",
    "id": "indonesian", "ms": "malay", "nl": "dutch", "pl": "polish",
    "sv": "swedish", "no": "norwegian", "da": "danish", "fi": "finnish",
    "cs": "czech", "el": "greek", "he": "hebrew", "fa": "persian",
    "uk": "ukrainian", "ro": "romanian", "hu": "hungarian", "tl": "filipino",
  ]

  static func normalize(_ raw: String?) -> String {
    guard let raw = raw else { return "" }
    let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    if trimmed.isEmpty || trimmed == "und" || trimmed == "unknown" { return "" }
    let base = trimmed.split(whereSeparator: { $0 == "-" || $0 == "_" }).first.map(String.init) ?? ""
    if base.isEmpty || base == "und" || base == "unknown" { return "" }
    if let mapped = iso6392To1[base] { return mapped }
    if displayNames[base] != nil { return base }
    if let match = displayNames.first(where: { $0.value == trimmed || $0.value == base }) {
      return match.key
    }
    return base
  }

  static func stripNumericPrefix(_ label: String) -> String {
    let trimmed = label.trimmingCharacters(in: .whitespacesAndNewlines)
    guard let regex = try? NSRegularExpression(pattern: "^\\s*\\d+\\s*[.):\\-\\s]+\\s*") else {
      return trimmed
    }
    let range = NSRange(trimmed.startIndex..<trimmed.endIndex, in: trimmed)
    return regex.stringByReplacingMatches(in: trimmed, range: range, withTemplate: "")
      .trimmingCharacters(in: .whitespacesAndNewlines)
  }

  static func selectBestOption(
    in group: AVMediaSelectionGroup,
    preferred: String,
    excludeForced: Bool
  ) -> AVMediaSelectionOption? {
    let prefRaw = preferred
      .trimmingCharacters(in: .whitespacesAndNewlines)
      .lowercased()
      .replacingOccurrences(of: "_", with: "-")
    if prefRaw.isEmpty || prefRaw == "off" || prefRaw == "none" { return nil }

    let pools: [[AVMediaSelectionOption]]
    if excludeForced {
      let nonForced = group.options.filter { !$0.hasMediaCharacteristic(.containsOnlyForcedSubtitles) }
      pools = [nonForced, group.options]
    } else {
      pools = [group.options]
    }

    for options in pools {
      if let exact = options.first(where: { option in
        guard let tag = option.extendedLanguageTag?.lowercased().replacingOccurrences(of: "_", with: "-") else {
          return false
        }
        return tag == prefRaw || tag.hasPrefix(prefRaw + "-")
      }) {
        return exact
      }
      if let match = options.first(where: { matches(option: $0, preferred: prefRaw) }) {
        return match
      }
    }
    return nil
  }

  static func matches(option: AVMediaSelectionOption, preferred: String) -> Bool {
    let prefRaw = preferred.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    if prefRaw.isEmpty || prefRaw == "off" || prefRaw == "none" { return false }
    let prefCode = normalize(prefRaw)

    let tagCode = normalize(option.extendedLanguageTag ?? option.locale?.languageCode)
    if !prefCode.isEmpty && !tagCode.isEmpty && prefCode == tagCode {
      return true
    }

    let cleanedName = stripNumericPrefix(option.displayName).lowercased()
    if !cleanedName.isEmpty {
      if cleanedName == prefRaw { return true }
      let firstWord = cleanedName.split(whereSeparator: { " ([-/".contains($0) }).first.map(String.init) ?? ""
      let labelCode = normalize(firstWord)
      if !prefCode.isEmpty && !labelCode.isEmpty && prefCode == labelCode {
        return true
      }
      if let display = displayNames[prefCode], cleanedName.contains(display) {
        return true
      }
      if prefRaw.count >= 3 && cleanedName.contains(prefRaw) {
        return true
      }
    }
    return false
  }
}

class MirrorPlayerPlugin: Plugin, AVPlayerViewControllerDelegate {
  private var player: AVPlayer?
  private var playerItem: AVPlayerItem?
  private var playerVC: MirrorPlayerViewController?

  private var timeObserverToken: Any?
  private var skipObserverToken: Any?
  private var statusObservation: NSKeyValueObservation?
  private var durationObservation: NSKeyValueObservation?
  private var timeControlObservation: NSKeyValueObservation?
  private var endObserver: NSObjectProtocol?
  private var failObserver: NSObjectProtocol?
  private var errorLogObserver: NSObjectProtocol?
  private var backgroundObserver: NSObjectProtocol?
  private var artworkTask: URLSessionDataTask?
  private var remoteCommandTargets: [(MPRemoteCommand, Any)] = []

  private var currentTitle: String = ""
  private var currentSubtitle: String = ""
  private var currentOtt: String?
  private var currentAnimeAudioEdition: String?
  private var isSwitchingAudioEdition = false
  private var cachedArtwork: MPMediaItemArtwork?
  private var startMs: Int64 = 0
  private var preferredAudioLang: String?
  private var preferredSubLang: String?

  private let segmentSkipper = NativeSegmentSkipper()
  private var activeSkipSegment: ActiveSkipSegment?
  private var skipOverlayContainer: SkipOverlayPassthroughView?
  private var skipPillContainer: UIView?
  private var skipButton: UIButton?
  private var animeAudioPillContainer: UIView?
  private var animeAudioButton: UIButton?
  private var audioStatusBannerContainer: UIView?
  private var audioStatusBannerLabel: UILabel?
  private var audioStatusDismissWorkItem: DispatchWorkItem?

  private static let maxPresentationRetries = 6

  private var hasActiveSession = false
  private var didStartInitialSeek = false
  private var didFinishInitialSeek = false
  private var didEmitDurationReady = false
  private var didPlayToEnd = false
  private var lastEndedPositionMs: Int64 = 0
  private var lastEndedDurationMs: Int64 = 0
  private var didEmitClosed = false
  private var didEmitNoToken = false
  private var isClosingProgrammatically = false
  private var isRestoringFromPiP = false
  private var pendingOpenGeneration: UInt64 = 0

  deinit {
    removeObserversAndTasks()
    removeRemoteCommands()
  }

  @objc public func open(_ invoke: Invoke) throws {
    let args = try invoke.parseArgs(OpenPlayerArgs.self)
    let trimmedUrl = args.url.trimmingCharacters(in: .whitespacesAndNewlines)
    guard !trimmedUrl.isEmpty, let url = URL(string: trimmedUrl) else {
      invoke.reject("Invalid playback URL")
      return
    }

    DispatchQueue.main.async { [weak self] in
      guard let self = self else {
        invoke.reject("Player plugin unavailable")
        return
      }

      self.pendingOpenGeneration &+= 1
      let generation = self.pendingOpenGeneration
      if args.reuseActivePlayer == true {
        self.replaceActivePlayerStream(args: args, url: url, invoke: invoke)
      } else {
        self.presentPlayer(args: args, url: url, invoke: invoke, generation: generation)
      }
    }
  }

  @objc public func setAudioSwitchFeedback(_ invoke: Invoke) throws {
    let args = try invoke.parseArgs(AudioSwitchFeedbackArgs.self)
    DispatchQueue.main.async { [weak self] in
      guard let self = self else {
        invoke.resolve()
        return
      }
      self.isSwitchingAudioEdition = false
      if let normalized = self.normalizeAnimeAudioEdition(args.audioEdition) {
        self.currentAnimeAudioEdition = normalized
      }
      self.updateAnimeAudioControl()
      if let message = args.errorMessage?.trimmingCharacters(in: .whitespacesAndNewlines),
         !message.isEmpty {
        self.showAudioStatusBanner(message)
      }
      invoke.resolve()
    }
  }

  @objc public func close(_ invoke: Invoke) throws {
    DispatchQueue.main.async { [weak self] in
      guard let self = self else {
        invoke.resolve()
        return
      }
      self.pendingOpenGeneration &+= 1
      self.closeActivePlayer(emitEvents: true, animated: true) {
        invoke.resolve()
      }
    }
  }

  @objc public func setSkipRanges(_ invoke: Invoke) throws {
    let args = try invoke.parseArgs(SetSkipRangesArgs.self)
    DispatchQueue.main.async { [weak self] in
      guard let self = self else {
        invoke.resolve()
        return
      }
      let introStart = args.skipRanges?.intro?.startMs ?? args.introStartMs
      let introEnd = args.skipRanges?.intro?.endMs ?? args.introEndMs
      let outroStart = args.skipRanges?.outro?.startMs ?? args.outroStartMs
      let outroEnd = args.skipRanges?.outro?.endMs ?? args.outroEndMs
      self.segmentSkipper.configure(
        introStartMs: introStart,
        introEndMs: introEnd,
        outroStartMs: outroStart,
        outroEndMs: outroEnd,
        introMode: args.introMode,
        outroMode: args.outroMode,
        preserveProgress: true
      )
      self.refreshSkipObserver()
      self.evaluateSkipperNow()
      invoke.resolve()
    }
  }

  private func normalizeAnimeAudioEdition(_ raw: String?) -> String? {
    switch raw?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
    case "sub": return "sub"
    case "dub": return "dub"
    default: return nil
    }
  }

  private func replaceActivePlayerStream(args: OpenPlayerArgs, url: URL, invoke: Invoke) {
    guard hasActiveSession,
          let existingVC = playerVC,
          let existingPlayer = player,
          existingVC.presentingViewController != nil,
          !existingVC.isBeingDismissed,
          !isClosingProgrammatically else {
      invoke.reject("Player closed before audio switch completed")
      return
    }

    configureAudioSession()

    currentTitle = args.title
    currentSubtitle = args.subtitle ?? ""
    currentOtt = args.ott?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    currentAnimeAudioEdition = normalizeAnimeAudioEdition(args.animeAudioEdition)
    isSwitchingAudioEdition = false
    cachedArtwork = nil
    startMs = max(0, args.startMs ?? 0)
    preferredAudioLang = args.preferredAudioLang
    preferredSubLang = args.preferredSubLang
    segmentSkipper.configure(
      introStartMs: args.skipRanges?.intro?.startMs ?? args.skipIntroStartMs,
      introEndMs: args.skipRanges?.intro?.endMs ?? args.skipIntroEndMs,
      outroStartMs: args.skipRanges?.outro?.startMs ?? args.skipOutroStartMs,
      outroEndMs: args.skipRanges?.outro?.endMs ?? args.skipOutroEndMs,
      introMode: args.skipIntroMode,
      outroMode: args.skipOutroMode
    )
    updateSkipButtonVisibility(nil)
    hideAudioStatusBanner()

    didStartInitialSeek = false
    didFinishInitialSeek = false
    didEmitDurationReady = false
    didPlayToEnd = false
    lastEndedPositionMs = 0
    lastEndedDurationMs = 0
    didEmitNoToken = false

    removeObserversAndTasks()

    let asset = AVURLAsset(url: url)
    let item = AVPlayerItem(asset: asset)
    playerItem = item
    existingPlayer.replaceCurrentItem(with: item)

    installObservers(player: existingPlayer, item: item)
    refreshSkipObserver()
    updateAnimeAudioControl(announceSwitch: true)
    updateNowPlayingInfo()
    loadArtworkIfNeeded(urlString: args.artworkUrl)
    invoke.resolve()
  }

  private func presentPlayer(args: OpenPlayerArgs, url: URL, invoke: Invoke, generation: UInt64) {
    // Clean up any prior playback session first without emitting a stale closed event.
    if hasActiveSession || playerVC != nil || player != nil {
      closeActivePlayer(emitEvents: false, animated: false) { [weak self] in
        guard let self = self else {
          invoke.reject("Player plugin unavailable")
          return
        }
        self.presentFreshPlayer(args: args, url: url, invoke: invoke, generation: generation)
      }
    } else {
      presentFreshPlayer(args: args, url: url, invoke: invoke, generation: generation)
    }
  }

  private func keyWindowRootViewController() -> UIViewController? {
    let scenes = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
    let activeScene = scenes.first(where: { $0.activationState == .foregroundActive }) ?? scenes.first
    return activeScene?.windows.first(where: { $0.isKeyWindow })?.rootViewController
      ?? activeScene?.windows.first?.rootViewController
  }

  private func resolvePresentingViewController(from invoke: Invoke? = nil) -> UIViewController? {
    guard var top = invoke?.presentingViewController() ?? manager.viewController ?? keyWindowRootViewController() else {
      return nil
    }
    while let presented = top.presentedViewController, !presented.isBeingDismissed {
      top = presented
    }
    return top
  }

  private func presentFreshPlayer(
    args: OpenPlayerArgs,
    url: URL,
    invoke: Invoke,
    generation: UInt64,
    attempt: Int = 0
  ) {
    guard generation == pendingOpenGeneration else {
      invoke.reject("Playback launch superseded")
      return
    }
    guard let presenter = resolvePresentingViewController(from: invoke) else {
      invoke.reject("No presenting view controller available")
      return
    }

    if presenter.presentedViewController != nil || presenter.isBeingDismissed || presenter.isBeingPresented {
      guard attempt < Self.maxPresentationRetries else {
        invoke.reject("Presenting view controller is busy with another transition")
        return
      }

      var didRetry = false
      let scheduleRetry = { [weak self] in
        guard !didRetry else { return }
        didRetry = true
        DispatchQueue.main.async {
          guard let self = self else {
            invoke.reject("Player plugin unavailable")
            return
          }
          self.presentFreshPlayer(
            args: args,
            url: url,
            invoke: invoke,
            generation: generation,
            attempt: attempt + 1
          )
        }
      }

      if let coordinator = presenter.transitionCoordinator ?? presenter.presentedViewController?.transitionCoordinator {
        _ = coordinator.animate(alongsideTransition: nil) { _ in
          scheduleRetry()
        }
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) {
          scheduleRetry()
        }
      } else {
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.1) {
          scheduleRetry()
        }
      }
      return
    }

    configureAudioSession()

    currentTitle = args.title
    currentSubtitle = args.subtitle ?? ""
    currentOtt = args.ott?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
    currentAnimeAudioEdition = normalizeAnimeAudioEdition(args.animeAudioEdition)
    isSwitchingAudioEdition = false
    cachedArtwork = nil
    startMs = max(0, args.startMs ?? 0)
    preferredAudioLang = args.preferredAudioLang
    preferredSubLang = args.preferredSubLang
    segmentSkipper.configure(
      introStartMs: args.skipRanges?.intro?.startMs ?? args.skipIntroStartMs,
      introEndMs: args.skipRanges?.intro?.endMs ?? args.skipIntroEndMs,
      outroStartMs: args.skipRanges?.outro?.startMs ?? args.skipOutroStartMs,
      outroEndMs: args.skipRanges?.outro?.endMs ?? args.skipOutroEndMs,
      introMode: args.skipIntroMode,
      outroMode: args.skipOutroMode
    )
    activeSkipSegment = nil
    hasActiveSession = true
    didStartInitialSeek = false
    didFinishInitialSeek = false
    didEmitDurationReady = false
    didPlayToEnd = false
    lastEndedPositionMs = 0
    lastEndedDurationMs = 0
    didEmitClosed = false
    didEmitNoToken = false
    isClosingProgrammatically = false
    isRestoringFromPiP = false

    let asset = AVURLAsset(url: url)
    let item = AVPlayerItem(asset: asset)
    let avPlayer = AVPlayer(playerItem: item)
    avPlayer.allowsExternalPlayback = true

    let vc = MirrorPlayerViewController()
    vc.player = avPlayer
    vc.delegate = self
    vc.modalPresentationStyle = .fullScreen
    vc.allowsPictureInPicturePlayback = true
    vc.canStartPictureInPictureAutomaticallyFromInline = true
    vc.updatesNowPlayingInfoCenter = false
    vc.onDidDismiss = { [weak self] in
      self?.handleUserDismiss()
    }

    playerItem = item
    player = avPlayer
    playerVC = vc

    installObservers(player: avPlayer, item: item)
    installSkipOverlay(in: vc)
    updateAnimeAudioControl()
    refreshSkipObserver()
    installRemoteCommands()
    updateNowPlayingInfo()
    loadArtworkIfNeeded(urlString: args.artworkUrl)

    presenter.present(vc, animated: true) {
      invoke.resolve()
    }
  }

  private func configureAudioSession() {
    let session = AVAudioSession.sharedInstance()
    do {
      try session.setCategory(.playback, mode: .moviePlayback)
      try session.setActive(true)
    } catch {
      // Non-fatal: AVPlayer can still play foreground video if category setup fails on simulator.
    }
  }

  private func installObservers(player: AVPlayer, item: AVPlayerItem) {
    statusObservation = item.observe(\.status, options: [.new]) { [weak self] observedItem, _ in
      DispatchQueue.main.async {
        guard let self = self, self.playerItem === observedItem else { return }
        self.handleItemStatusChange(observedItem)
      }
    }

    durationObservation = item.observe(\.duration, options: [.new]) { [weak self] observedItem, _ in
      DispatchQueue.main.async {
        guard let self = self, self.playerItem === observedItem else { return }
        self.updateNowPlayingInfo()
        self.emitReadyDurationIfAvailable()
      }
    }

    timeControlObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] avPlayer, _ in
      DispatchQueue.main.async {
        guard let self = self, self.player === avPlayer else { return }
        self.updateNowPlayingInfo()
        if avPlayer.timeControlStatus == .paused && self.didFinishInitialSeek && !self.didPlayToEnd {
          self.emitProgress(reason: "pause")
        }
      }
    }

    let interval = CMTime(seconds: 5.0, preferredTimescale: 600)
    timeObserverToken = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self, weak player] _ in
      guard let self = self, let player = player, self.player === player else { return }
      self.updateNowPlayingInfo()
      if player.timeControlStatus == .playing && self.didFinishInitialSeek {
        self.emitProgress(reason: "periodic")
      }
    }

    let nc = NotificationCenter.default
    endObserver = nc.addObserver(
      forName: .AVPlayerItemDidPlayToEndTime,
      object: item,
      queue: .main
    ) { [weak self, weak item] _ in
      guard let self = self, let item = item, self.playerItem === item else { return }
      let (posMs, durMs) = self.currentPositionAndDurationMs()
      let finalPos = durMs > 0 ? max(posMs, durMs) : posMs
      self.didPlayToEnd = true
      self.lastEndedPositionMs = finalPos
      self.lastEndedDurationMs = durMs
      self.emitProgress(reason: "ended", positionOverrideMs: finalPos, durationOverrideMs: durMs)
      try? self.trigger("ended", data: EndedPayload(positionMs: finalPos, durationMs: durMs))
    }

    failObserver = nc.addObserver(
      forName: .AVPlayerItemFailedToPlayToEndTime,
      object: item,
      queue: .main
    ) { [weak self, weak item] note in
      guard let self = self, let item = item, self.playerItem === item else { return }
      let err = note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? NSError
      self.handlePlaybackFailure(item: item, error: err)
    }

    errorLogObserver = nc.addObserver(
      forName: .AVPlayerItemNewErrorLogEntry,
      object: item,
      queue: .main
    ) { [weak self, weak item] _ in
      guard let self = self, let item = item, self.playerItem === item else { return }
      if self.currentOtt == "anime" {
        return
      }
      if let authStatus = self.detectAuthFailureStatusCode(item: item, error: nil) {
        let comment = item.errorLog()?.events.last?.errorComment
        self.emitNoTokenError(
          message: comment ?? "Playback session expired (HTTP \(authStatus))",
          statusCode: authStatus
        )
      }
    }

    backgroundObserver = nc.addObserver(
      forName: UIApplication.didEnterBackgroundNotification,
      object: nil,
      queue: .main
    ) { [weak self] _ in
      guard let self = self, self.hasActiveSession, self.player != nil else { return }
      self.updateNowPlayingInfo()
      if self.didFinishInitialSeek && !self.didPlayToEnd {
        self.emitProgress(reason: "background")
      }
    }
  }

  private func handleItemStatusChange(_ item: AVPlayerItem) {
    switch item.status {
    case .readyToPlay:
      applyTrackPreferences(item: item)
      updateNowPlayingInfo()
      if !didStartInitialSeek {
        didStartInitialSeek = true
        if startMs > 0 {
          let targetTime = CMTime(value: startMs, timescale: 1000)
          player?.seek(to: targetTime, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self, weak item] _ in
            DispatchQueue.main.async {
              guard let self = self, let item = item, self.playerItem === item else { return }
              self.didFinishInitialSeek = true
              self.player?.play()
              self.updateNowPlayingInfo()
              self.emitReadyDurationIfAvailable()
              self.evaluateSkipperNow()
            }
          }
        } else {
          didFinishInitialSeek = true
          player?.play()
          updateNowPlayingInfo()
          emitReadyDurationIfAvailable()
          evaluateSkipperNow()
        }
      }
    case .failed:
      handlePlaybackFailure(item: item, error: item.error as NSError?)
    default:
      break
    }
  }

  private func normalizeAuthStatusCode(_ rawCode: Int) -> Int? {
    switch rawCode {
    case 401, -12937, NSURLErrorUserAuthenticationRequired:
      return 401
    case 403, -12660:
      return 403
    default:
      return nil
    }
  }

  private func detectAuthFailureStatusCode(item: AVPlayerItem, error: NSError?) -> Int? {
    if let events = item.errorLog()?.events {
      for event in events.reversed() {
        if let status = normalizeAuthStatusCode(event.errorStatusCode) {
          return status
        }
      }
    }

    var currentError = error
    while let err = currentError {
      if let status = normalizeAuthStatusCode(err.code) {
        return status
      }
      currentError = err.userInfo[NSUnderlyingErrorKey] as? NSError
    }

    if let desc = error?.localizedDescription {
      if desc.contains("NO_TOKEN") || desc.contains("401") {
        return 401
      }
      if desc.contains("403") {
        return 403
      }
    }

    return nil
  }

  private func handlePlaybackFailure(item: AVPlayerItem, error: NSError?) {
    let statusCode = item.errorLog()?.events.last?.errorStatusCode
    let message = error?.localizedDescription ?? "Playback failed"

    if currentOtt != "anime", let authStatus = detectAuthFailureStatusCode(item: item, error: error) {
      emitNoTokenError(message: message, statusCode: authStatus)
      return
    }

    try? trigger(
      "error",
      data: ErrorPayload(
        message: message,
        code: error?.domain,
        statusCode: statusCode
      )
    )
  }

  private func emitNoTokenError(message: String, statusCode: Int) {
    guard !didEmitNoToken else { return }
    didEmitNoToken = true
    player?.pause()
    if didFinishInitialSeek {
      emitProgress(reason: "pause")
    }
    try? trigger(
      "error",
      data: ErrorPayload(message: message, code: "NO_TOKEN", statusCode: statusCode)
    )
  }

  private func applyTrackPreferences(item: AVPlayerItem) {
    let asset = item.asset

    if let audioPref = preferredAudioLang,
       let audibleGroup = asset.mediaSelectionGroup(forMediaCharacteristic: .audible),
       let match = TrackLanguageMatcher.selectBestOption(in: audibleGroup, preferred: audioPref, excludeForced: false) {
      item.select(match, in: audibleGroup)
    }

    if let subPref = preferredSubLang,
       let legibleGroup = asset.mediaSelectionGroup(forMediaCharacteristic: .legible) {
      let lower = subPref.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
      if lower.isEmpty || lower == "off" || lower == "none" {
        if legibleGroup.allowsEmptySelection {
          item.select(nil, in: legibleGroup)
        }
      } else if let match = TrackLanguageMatcher.selectBestOption(in: legibleGroup, preferred: subPref, excludeForced: true) {
        item.select(match, in: legibleGroup)
      } else if let defaultOpt = legibleGroup.defaultOption {
        item.select(defaultOpt, in: legibleGroup)
      }
    }
  }

  private func installSkipOverlay(in vc: MirrorPlayerViewController) {
    removeSkipOverlay()
    let container = SkipOverlayPassthroughView()
    container.translatesAutoresizingMaskIntoConstraints = false
    container.backgroundColor = .clear
    container.accessibilityViewIsModal = false
    container.shouldGroupAccessibilityChildren = false

    let pill = UIView()
    pill.translatesAutoresizingMaskIntoConstraints = false
    pill.layer.cornerRadius = 22
    pill.layer.borderWidth = 1
    pill.layer.borderColor = UIColor.white.withAlphaComponent(0.22).cgColor
    pill.clipsToBounds = true
    pill.isHidden = true
    pill.alpha = 0

    let blur = UIVisualEffectView(effect: UIBlurEffect(style: .systemUltraThinMaterialDark))
    blur.translatesAutoresizingMaskIntoConstraints = false
    blur.isUserInteractionEnabled = false

    let button = UIButton(type: .system)
    button.translatesAutoresizingMaskIntoConstraints = false
    button.tintColor = .white
    button.setTitleColor(.white, for: .normal)
    button.titleLabel?.font = UIFontMetrics(forTextStyle: .subheadline).scaledFont(
      for: UIFont.systemFont(ofSize: 14, weight: .semibold)
    )
    button.titleLabel?.adjustsFontForContentSizeCategory = true
    button.contentEdgeInsets = UIEdgeInsets(top: 11, left: 16, bottom: 11, right: 18)
    button.imageEdgeInsets = UIEdgeInsets(top: 0, left: -6, bottom: 0, right: 6)
    if let icon = UIImage(systemName: "forward.end.fill") {
      button.setImage(icon, for: .normal)
    }
    button.addTarget(self, action: #selector(handleSkipButtonTapped), for: .touchUpInside)

    pill.addSubview(blur)
    pill.addSubview(button)
    container.addSubview(pill)

    // Accessible in-player Anime Audio (Sub / Dub) switcher pill mirrored on the leading edge
    let audioPill = UIView()
    audioPill.translatesAutoresizingMaskIntoConstraints = false
    audioPill.layer.cornerRadius = 22
    audioPill.layer.borderWidth = 1
    audioPill.layer.borderColor = UIColor.white.withAlphaComponent(0.22).cgColor
    audioPill.clipsToBounds = true
    audioPill.isHidden = true
    audioPill.alpha = 0

    let audioBlur = UIVisualEffectView(effect: UIBlurEffect(style: .systemUltraThinMaterialDark))
    audioBlur.translatesAutoresizingMaskIntoConstraints = false
    audioBlur.isUserInteractionEnabled = false

    var audioBtnConfig = UIButton.Configuration.plain()
    audioBtnConfig.baseForegroundColor = .white
    audioBtnConfig.imagePadding = 6
    audioBtnConfig.contentInsets = NSDirectionalEdgeInsets(top: 10, leading: 14, bottom: 10, trailing: 16)
    audioBtnConfig.titleTextAttributesTransformer = UIConfigurationTextAttributesTransformer { incoming in
      var outgoing = incoming
      outgoing.font = UIFontMetrics(forTextStyle: .subheadline).scaledFont(
        for: UIFont.systemFont(ofSize: 14, weight: .semibold)
      )
      return outgoing
    }

    let audioBtn = UIButton(configuration: audioBtnConfig)
    audioBtn.translatesAutoresizingMaskIntoConstraints = false
    audioBtn.showsMenuAsPrimaryAction = true
    audioBtn.titleLabel?.adjustsFontForContentSizeCategory = true
    audioBtn.isAccessibilityElement = true
    audioBtn.accessibilityIdentifier = "mirror.player.animeAudioButton"
    audioBtn.accessibilityLabel = "Anime audio"
    audioBtn.accessibilityHint = "Switches between Subtitled and English dub while keeping your place"
    audioBtn.accessibilityTraits = [.button]

    audioPill.addSubview(audioBlur)
    audioPill.addSubview(audioBtn)
    container.addSubview(audioPill)

    // Non-blocking top status banner for unavailable audio feedback inside AVPlayer
    let statusBanner = UIView()
    statusBanner.translatesAutoresizingMaskIntoConstraints = false
    statusBanner.layer.cornerRadius = 18
    statusBanner.layer.borderWidth = 1
    statusBanner.layer.borderColor = UIColor.white.withAlphaComponent(0.18).cgColor
    statusBanner.clipsToBounds = true
    statusBanner.isUserInteractionEnabled = false
    statusBanner.isHidden = true
    statusBanner.alpha = 0

    let statusBlur = UIVisualEffectView(effect: UIBlurEffect(style: .systemUltraThinMaterialDark))
    statusBlur.translatesAutoresizingMaskIntoConstraints = false
    statusBlur.isUserInteractionEnabled = false

    let statusLabel = UILabel()
    statusLabel.translatesAutoresizingMaskIntoConstraints = false
    statusLabel.textColor = .white
    statusLabel.font = UIFontMetrics(forTextStyle: .footnote).scaledFont(
      for: UIFont.systemFont(ofSize: 13, weight: .medium)
    )
    statusLabel.adjustsFontForContentSizeCategory = true
    statusLabel.numberOfLines = 2
    statusLabel.textAlignment = .center

    statusBanner.addSubview(statusBlur)
    statusBanner.addSubview(statusLabel)
    container.addSubview(statusBanner)

    container.interactiveButtons = [button, audioBtn]
    vc.view.addSubview(container)

    NSLayoutConstraint.activate([
      container.leadingAnchor.constraint(equalTo: vc.view.leadingAnchor),
      container.trailingAnchor.constraint(equalTo: vc.view.trailingAnchor),
      container.topAnchor.constraint(equalTo: vc.view.topAnchor),
      container.bottomAnchor.constraint(equalTo: vc.view.bottomAnchor),

      pill.trailingAnchor.constraint(equalTo: vc.view.safeAreaLayoutGuide.trailingAnchor, constant: -20),
      pill.bottomAnchor.constraint(equalTo: vc.view.safeAreaLayoutGuide.bottomAnchor, constant: -88),
      pill.heightAnchor.constraint(greaterThanOrEqualToConstant: 44),

      blur.leadingAnchor.constraint(equalTo: pill.leadingAnchor),
      blur.trailingAnchor.constraint(equalTo: pill.trailingAnchor),
      blur.topAnchor.constraint(equalTo: pill.topAnchor),
      blur.bottomAnchor.constraint(equalTo: pill.bottomAnchor),

      button.leadingAnchor.constraint(equalTo: pill.leadingAnchor),
      button.trailingAnchor.constraint(equalTo: pill.trailingAnchor),
      button.topAnchor.constraint(equalTo: pill.topAnchor),
      button.bottomAnchor.constraint(equalTo: pill.bottomAnchor),

      audioPill.leadingAnchor.constraint(equalTo: vc.view.safeAreaLayoutGuide.leadingAnchor, constant: 20),
      audioPill.bottomAnchor.constraint(equalTo: vc.view.safeAreaLayoutGuide.bottomAnchor, constant: -88),
      audioPill.heightAnchor.constraint(greaterThanOrEqualToConstant: 44),
      audioPill.widthAnchor.constraint(greaterThanOrEqualToConstant: 68),

      audioBlur.leadingAnchor.constraint(equalTo: audioPill.leadingAnchor),
      audioBlur.trailingAnchor.constraint(equalTo: audioPill.trailingAnchor),
      audioBlur.topAnchor.constraint(equalTo: audioPill.topAnchor),
      audioBlur.bottomAnchor.constraint(equalTo: audioPill.bottomAnchor),

      audioBtn.leadingAnchor.constraint(equalTo: audioPill.leadingAnchor),
      audioBtn.trailingAnchor.constraint(equalTo: audioPill.trailingAnchor),
      audioBtn.topAnchor.constraint(equalTo: audioPill.topAnchor),
      audioBtn.bottomAnchor.constraint(equalTo: audioPill.bottomAnchor),

      statusBanner.centerXAnchor.constraint(equalTo: vc.view.safeAreaLayoutGuide.centerXAnchor),
      statusBanner.topAnchor.constraint(equalTo: vc.view.safeAreaLayoutGuide.topAnchor, constant: 14),
      statusBanner.leadingAnchor.constraint(greaterThanOrEqualTo: vc.view.safeAreaLayoutGuide.leadingAnchor, constant: 24),
      statusBanner.trailingAnchor.constraint(lessThanOrEqualTo: vc.view.safeAreaLayoutGuide.trailingAnchor, constant: -24),

      statusBlur.leadingAnchor.constraint(equalTo: statusBanner.leadingAnchor),
      statusBlur.trailingAnchor.constraint(equalTo: statusBanner.trailingAnchor),
      statusBlur.topAnchor.constraint(equalTo: statusBanner.topAnchor),
      statusBlur.bottomAnchor.constraint(equalTo: statusBanner.bottomAnchor),

      statusLabel.leadingAnchor.constraint(equalTo: statusBanner.leadingAnchor, constant: 14),
      statusLabel.trailingAnchor.constraint(equalTo: statusBanner.trailingAnchor, constant: -14),
      statusLabel.topAnchor.constraint(equalTo: statusBanner.topAnchor, constant: 9),
      statusLabel.bottomAnchor.constraint(equalTo: statusBanner.bottomAnchor, constant: -9),
    ])

    skipOverlayContainer = container
    skipPillContainer = pill
    skipButton = button
    animeAudioPillContainer = audioPill
    animeAudioButton = audioBtn
    audioStatusBannerContainer = statusBanner
    audioStatusBannerLabel = statusLabel
  }

  private func removeSkipOverlay() {
    hideAudioStatusBanner()
    skipButton?.removeFromSuperview()
    skipButton = nil
    skipPillContainer?.removeFromSuperview()
    skipPillContainer = nil
    animeAudioButton?.removeFromSuperview()
    animeAudioButton = nil
    animeAudioPillContainer?.removeFromSuperview()
    animeAudioPillContainer = nil
    audioStatusBannerLabel?.removeFromSuperview()
    audioStatusBannerLabel = nil
    audioStatusBannerContainer?.removeFromSuperview()
    audioStatusBannerContainer = nil
    skipOverlayContainer?.removeFromSuperview()
    skipOverlayContainer = nil
    activeSkipSegment = nil
  }

  private func buildAnimeAudioMenu(activeEdition: String) -> UIMenu {
    let subAction = UIAction(
      title: "Subtitled",
      image: UIImage(systemName: "captions.bubble"),
      state: activeEdition == "sub" ? .on : .off
    ) { [weak self] _ in
      self?.requestAnimeAudioSwitch(to: "sub")
    }
    let dubAction = UIAction(
      title: "English dub",
      image: UIImage(systemName: "waveform"),
      state: activeEdition == "dub" ? .on : .off
    ) { [weak self] _ in
      self?.requestAnimeAudioSwitch(to: "dub")
    }
    return UIMenu(title: "Anime Audio", children: [subAction, dubAction])
  }

  private func updateAnimeAudioControl(announceSwitch: Bool = false) {
    guard let pill = animeAudioPillContainer, let button = animeAudioButton else { return }
    guard currentOtt == "anime",
          let edition = currentAnimeAudioEdition,
          playerVC?.isPictureInPictureActive != true else {
      pill.isHidden = true
      pill.alpha = 0
      return
    }

    var config = button.configuration ?? UIButton.Configuration.plain()
    if isSwitchingAudioEdition {
      button.isEnabled = false
      config.title = "Switching…"
      config.image = UIImage(systemName: "arrow.triangle.2.circlepath")
      button.configuration = config
      button.accessibilityValue = "Switching audio"
    } else {
      button.isEnabled = true
      let isDub = edition == "dub"
      config.title = isDub ? "Dub" : "Sub"
      config.image = UIImage(systemName: isDub ? "waveform" : "captions.bubble")
      button.configuration = config
      button.menu = buildAnimeAudioMenu(activeEdition: edition)
      button.accessibilityValue = isDub ? "English dub" : "Subtitled"
    }

    if pill.isHidden {
      pill.isHidden = false
      UIView.animate(withDuration: 0.2) {
        pill.alpha = 1
      }
    } else {
      pill.alpha = 1
    }

    if announceSwitch {
      let spoken = edition == "dub" ? "English dub" : "Subtitled"
      UIAccessibility.post(notification: .announcement, argument: "Switched to \(spoken)")
    }
  }

  private func requestAnimeAudioSwitch(to targetEdition: String) {
    guard currentOtt == "anime",
          !isSwitchingAudioEdition,
          currentAnimeAudioEdition != targetEdition,
          hasActiveSession,
          player != nil else {
      return
    }
    let (curPosMs, durMs) = currentPositionAndDurationMs()
    let effectivePosMs = (!didFinishInitialSeek && curPosMs == 0 && startMs > 0) ? startMs : curPosMs
    isSwitchingAudioEdition = true
    hideAudioStatusBanner()
    updateAnimeAudioControl()
    let spoken = targetEdition == "dub" ? "English dub" : "Subtitled"
    UIAccessibility.post(notification: .announcement, argument: "Switching to \(spoken)")
    try? trigger(
      "audioSwitch",
      data: AudioSwitchPayload(
        audioEdition: targetEdition,
        positionMs: max(0, effectivePosMs),
        durationMs: max(0, durMs)
      )
    )
  }

  private func showAudioStatusBanner(_ message: String) {
    guard let banner = audioStatusBannerContainer,
          let label = audioStatusBannerLabel,
          playerVC?.isPictureInPictureActive != true else {
      return
    }
    audioStatusDismissWorkItem?.cancel()
    label.text = message
    banner.isHidden = false
    UIView.animate(withDuration: 0.2) {
      banner.alpha = 1
    }
    UIAccessibility.post(notification: .announcement, argument: message)

    let work = DispatchWorkItem { [weak self] in
      self?.hideAudioStatusBanner(animated: true)
    }
    audioStatusDismissWorkItem = work
    DispatchQueue.main.asyncAfter(deadline: .now() + 3.5, execute: work)
  }

  private func hideAudioStatusBanner(animated: Bool = false) {
    audioStatusDismissWorkItem?.cancel()
    audioStatusDismissWorkItem = nil
    guard let banner = audioStatusBannerContainer else { return }
    if animated {
      UIView.animate(withDuration: 0.2, animations: {
        banner.alpha = 0
      }) { _ in
        if banner.alpha < 0.05 {
          banner.isHidden = true
        }
      }
    } else {
      banner.alpha = 0
      banner.isHidden = true
    }
  }

  private func updateSkipButtonVisibility(_ segment: ActiveSkipSegment?) {
    if segment == activeSkipSegment { return }
    activeSkipSegment = segment
    guard let pill = skipPillContainer, let button = skipButton else { return }

    if let seg = segment, playerVC?.isPictureInPictureActive != true {
      button.setTitle(seg.buttonTitle, for: .normal)
      button.accessibilityLabel = seg.buttonTitle
      pill.isHidden = false
      UIView.animate(withDuration: 0.2) {
        pill.alpha = 1
      }
    } else {
      UIView.animate(withDuration: 0.18, animations: {
        pill.alpha = 0
      }) { [weak self] _ in
        if self?.activeSkipSegment == nil {
          pill.isHidden = true
        }
      }
    }
  }

  @objc private func handleSkipButtonTapped() {
    guard let segment = activeSkipSegment, let player = player else { return }
    segmentSkipper.markSkipped(segment)
    updateSkipButtonVisibility(nil)
    let target = CMTime(value: max(0, segment.endMs), timescale: 1000)
    player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
      DispatchQueue.main.async {
        self?.updateNowPlayingInfo()
      }
    }
  }

  private func evaluateSkipperNow() {
    guard segmentSkipper.hasAnyRange, let player = player, didFinishInitialSeek else { return }
    let (posMs, _) = currentPositionAndDurationMs()
    let decision = segmentSkipper.evaluate(positionMs: posMs)
    if let autoTargetMs = decision.autoSkipTargetMs {
      updateSkipButtonVisibility(nil)
      let target = CMTime(value: max(0, autoTargetMs), timescale: 1000)
      player.seek(to: target, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
        DispatchQueue.main.async {
          self?.updateNowPlayingInfo()
        }
      }
    } else {
      updateSkipButtonVisibility(decision.visible)
    }
  }

  private func refreshSkipObserver() {
    if let token = skipObserverToken {
      player?.removeTimeObserver(token)
      skipObserverToken = nil
    }
    guard segmentSkipper.hasAnyRange, let player = player else {
      updateSkipButtonVisibility(nil)
      return
    }
    let interval = CMTime(seconds: 0.5, preferredTimescale: 600)
    skipObserverToken = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self, weak player] _ in
      guard let self = self, let player = player, self.player === player, self.didFinishInitialSeek else { return }
      self.evaluateSkipperNow()
    }
  }

  private func currentPositionAndDurationMs() -> (Int64, Int64) {
    guard let player = player else { return (0, 0) }
    let curSeconds = CMTimeGetSeconds(player.currentTime())
    let durSeconds = player.currentItem.map { CMTimeGetSeconds($0.duration) } ?? 0
    let posMs = curSeconds.isFinite && curSeconds > 0 ? Int64((curSeconds * 1000.0).rounded()) : 0
    let durMs = durSeconds.isFinite && durSeconds > 0 ? Int64((durSeconds * 1000.0).rounded()) : 0
    return (posMs, durMs)
  }

  private func emitReadyDurationIfAvailable() {
    guard !didEmitDurationReady, didFinishInitialSeek else { return }
    let (posMs, durMs) = currentPositionAndDurationMs()
    guard durMs > 0 else { return }
    didEmitDurationReady = true
    emitProgress(reason: "ready", positionOverrideMs: posMs, durationOverrideMs: durMs)
  }

  private func emitProgress(
    reason: String,
    positionOverrideMs: Int64? = nil,
    durationOverrideMs: Int64? = nil
  ) {
    let (curPos, curDur) = currentPositionAndDurationMs()
    let posMs = positionOverrideMs ?? curPos
    let durMs = durationOverrideMs ?? curDur
    let isPlaying = player?.timeControlStatus == .playing
    try? trigger(
      "progress",
      data: ProgressPayload(
        positionMs: max(0, posMs),
        durationMs: max(0, durMs),
        playing: isPlaying,
        reason: reason
      )
    )
  }

  private func handleUserDismiss() {
    guard !isClosingProgrammatically else { return }
    emitFinalCloseIfNeeded()
    teardownPlayerResources()
  }

  private func closeActivePlayer(
    emitEvents: Bool,
    animated: Bool,
    completion: @escaping () -> Void
  ) {
    guard hasActiveSession || player != nil || playerVC != nil else {
      completion()
      return
    }
    isClosingProgrammatically = true
    if emitEvents {
      emitFinalCloseIfNeeded()
    }
    let vc = playerVC
    teardownPlayerResources()
    if let vc = vc, vc.presentingViewController != nil {
      if vc.isBeingDismissed {
        if let coordinator = vc.transitionCoordinator {
          var didComplete = false
          let finish = {
            guard !didComplete else { return }
            didComplete = true
            completion()
          }
          _ = coordinator.animate(alongsideTransition: nil) { _ in
            finish()
          }
          DispatchQueue.main.asyncAfter(deadline: .now() + 0.35) {
            finish()
          }
        } else {
          completion()
        }
      } else {
        vc.dismiss(animated: animated) {
          completion()
        }
      }
    } else {
      completion()
    }
  }

  private func emitFinalCloseIfNeeded() {
    guard !didEmitClosed else { return }
    didEmitClosed = true
    let (posMs, durMs) = currentPositionAndDurationMs()
    if !didFinishInitialSeek {
      try? trigger("closed", data: ClosedPayload(positionMs: 0, durationMs: durMs))
      return
    }
    if didPlayToEnd {
      let effectiveDurMs = durMs > 0 ? durMs : lastEndedDurationMs
      let finalEndPosMs = effectiveDurMs > 0
        ? max(posMs, lastEndedPositionMs, effectiveDurMs)
        : max(posMs, lastEndedPositionMs)
      try? trigger("closed", data: ClosedPayload(positionMs: finalEndPosMs, durationMs: effectiveDurMs))
      return
    }
    emitProgress(reason: "close", positionOverrideMs: posMs, durationOverrideMs: durMs)
    try? trigger("closed", data: ClosedPayload(positionMs: posMs, durationMs: durMs))
  }

  private func removeObserversAndTasks() {
    artworkTask?.cancel()
    artworkTask = nil

    if let token = timeObserverToken {
      player?.removeTimeObserver(token)
      timeObserverToken = nil
    }
    if let token = skipObserverToken {
      player?.removeTimeObserver(token)
      skipObserverToken = nil
    }
    statusObservation?.invalidate()
    statusObservation = nil
    durationObservation?.invalidate()
    durationObservation = nil
    timeControlObservation?.invalidate()
    timeControlObservation = nil

    let nc = NotificationCenter.default
    if let obs = endObserver { nc.removeObserver(obs); endObserver = nil }
    if let obs = failObserver { nc.removeObserver(obs); failObserver = nil }
    if let obs = errorLogObserver { nc.removeObserver(obs); errorLogObserver = nil }
    if let obs = backgroundObserver { nc.removeObserver(obs); backgroundObserver = nil }
  }

  private func teardownPlayerResources() {
    hasActiveSession = false
    didStartInitialSeek = false
    didFinishInitialSeek = false
    didEmitDurationReady = false
    didPlayToEnd = false
    lastEndedPositionMs = 0
    lastEndedDurationMs = 0
    isRestoringFromPiP = false
    cachedArtwork = nil
    currentOtt = nil
    currentAnimeAudioEdition = nil
    isSwitchingAudioEdition = false
    segmentSkipper.reset()
    removeSkipOverlay()

    removeObserversAndTasks()

    player?.pause()
    player?.replaceCurrentItem(with: nil)
    player = nil
    playerItem = nil

    playerVC?.onDidDismiss = nil
    playerVC?.delegate = nil
    playerVC?.player = nil
    playerVC = nil

    removeRemoteCommands()
    MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
  }

  private func updateNowPlayingInfo() {
    guard let player = player else { return }
    let rate: Double = player.timeControlStatus == .playing ? Double(player.rate > 0 ? player.rate : 1.0) : 0.0
    var info: [String: Any] = [
      MPMediaItemPropertyTitle: currentTitle,
      MPNowPlayingInfoPropertyPlaybackRate: rate,
      MPNowPlayingInfoPropertyDefaultPlaybackRate: 1.0,
      MPNowPlayingInfoPropertyMediaType: MPNowPlayingInfoMediaType.video.rawValue,
    ]
    if !currentSubtitle.isEmpty {
      info[MPMediaItemPropertyAlbumTitle] = currentSubtitle
    }
    let (posMs, durMs) = currentPositionAndDurationMs()
    info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = Double(posMs) / 1000.0
    if durMs > 0 {
      info[MPMediaItemPropertyPlaybackDuration] = Double(durMs) / 1000.0
    }
    if let artwork = cachedArtwork {
      info[MPMediaItemPropertyArtwork] = artwork
    }
    MPNowPlayingInfoCenter.default().nowPlayingInfo = info
  }

  private func loadArtworkIfNeeded(urlString: String?) {
    guard let urlString = urlString, let url = URL(string: urlString) else { return }
    let expectedItem = playerItem
    artworkTask?.cancel()
    artworkTask = URLSession.shared.dataTask(with: url) { [weak self, weak expectedItem] data, _, _ in
      guard let data = data, let image = UIImage(data: data) else { return }
      let artwork = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
      DispatchQueue.main.async {
        guard let self = self, let expectedItem = expectedItem, self.playerItem === expectedItem else { return }
        self.cachedArtwork = artwork
        self.updateNowPlayingInfo()
      }
    }
    artworkTask?.resume()
  }

  private func installRemoteCommands() {
    guard remoteCommandTargets.isEmpty else { return }
    let center = MPRemoteCommandCenter.shared()

    func bind(_ command: MPRemoteCommand, handler: @escaping (MPRemoteCommandEvent) -> MPRemoteCommandHandlerStatus) {
      command.isEnabled = true
      let target = command.addTarget(handler: handler)
      remoteCommandTargets.append((command, target))
    }

    bind(center.playCommand) { [weak self] _ in
      guard let self = self, let player = self.player else { return .commandFailed }
      player.play()
      self.updateNowPlayingInfo()
      return .success
    }

    bind(center.pauseCommand) { [weak self] _ in
      guard let self = self, let player = self.player else { return .commandFailed }
      player.pause()
      self.updateNowPlayingInfo()
      return .success
    }

    bind(center.togglePlayPauseCommand) { [weak self] _ in
      guard let self = self, let player = self.player else { return .commandFailed }
      if player.timeControlStatus == .playing {
        player.pause()
      } else {
        player.play()
      }
      self.updateNowPlayingInfo()
      return .success
    }

    center.skipForwardCommand.preferredIntervals = [10]
    bind(center.skipForwardCommand) { [weak self] event in
      guard let self = self, let player = self.player else { return .commandFailed }
      let delta = (event as? MPSkipIntervalCommandEvent)?.interval ?? 10
      var target = CMTimeAdd(player.currentTime(), CMTime(seconds: delta, preferredTimescale: 600))
      if let dur = player.currentItem?.duration,
         dur.isNumeric,
         CMTimeGetSeconds(dur).isFinite,
         CMTimeCompare(dur, .zero) > 0 {
        target = CMTimeMinimum(target, dur)
      }
      player.seek(to: target) { [weak self] _ in
        DispatchQueue.main.async {
          self?.updateNowPlayingInfo()
        }
      }
      return .success
    }

    center.skipBackwardCommand.preferredIntervals = [10]
    bind(center.skipBackwardCommand) { [weak self] event in
      guard let self = self, let player = self.player else { return .commandFailed }
      let delta = (event as? MPSkipIntervalCommandEvent)?.interval ?? 10
      let prev = CMTimeSubtract(player.currentTime(), CMTime(seconds: delta, preferredTimescale: 600))
      player.seek(to: CMTimeMaximum(prev, .zero)) { [weak self] _ in
        DispatchQueue.main.async {
          self?.updateNowPlayingInfo()
        }
      }
      return .success
    }

    bind(center.changePlaybackPositionCommand) { [weak self] event in
      guard let self = self,
            let player = self.player,
            let posEvent = event as? MPChangePlaybackPositionCommandEvent else {
        return .commandFailed
      }
      let target = CMTime(seconds: max(0, posEvent.positionTime), preferredTimescale: 600)
      player.seek(to: target) { [weak self] _ in
        DispatchQueue.main.async {
          self?.updateNowPlayingInfo()
        }
      }
      return .success
    }
  }

  private func removeRemoteCommands() {
    guard !remoteCommandTargets.isEmpty else { return }
    for (command, target) in remoteCommandTargets {
      command.removeTarget(target)
      command.isEnabled = false
    }
    remoteCommandTargets.removeAll()
  }

  // MARK: - AVPlayerViewControllerDelegate (Picture in Picture)

  func playerViewControllerWillStartPictureInPicture(_ playerViewController: AVPlayerViewController) {
    playerVC?.isPictureInPictureActive = true
    skipPillContainer?.isHidden = true
    skipPillContainer?.alpha = 0
    animeAudioPillContainer?.isHidden = true
    animeAudioPillContainer?.alpha = 0
    hideAudioStatusBanner()
  }

  func playerViewController(
    _ playerViewController: AVPlayerViewController,
    failedToStartPictureInPictureWithError error: Error
  ) {
    playerVC?.isPictureInPictureActive = false
    updateAnimeAudioControl()
  }

  func playerViewControllerDidStopPictureInPicture(_ playerViewController: AVPlayerViewController) {
    playerVC?.isPictureInPictureActive = false
    let wasRestoring = isRestoringFromPiP
    isRestoringFromPiP = false
    if !wasRestoring && playerViewController.presentingViewController == nil && !isClosingProgrammatically {
      emitFinalCloseIfNeeded()
      teardownPlayerResources()
    } else {
      updateAnimeAudioControl()
    }
  }

  func playerViewController(
    _ playerViewController: AVPlayerViewController,
    restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void
  ) {
    if playerViewController.presentingViewController != nil {
      completionHandler(true)
      return
    }
    guard let presenter = resolvePresentingViewController() else {
      completionHandler(false)
      return
    }
    isRestoringFromPiP = true
    presenter.present(playerViewController, animated: true) {
      completionHandler(true)
    }
  }
}

@_cdecl("init_plugin_mirror_player")
public func initPlugin() -> Plugin {
  return MirrorPlayerPlugin()
}
