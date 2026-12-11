import AVFoundation
import AVKit
import Foundation
import MediaPlayer
import SwiftRs
import Tauri
import UIKit

private struct OpenPlayerArgs: Decodable {
  let url: String
  let startMs: Int64?
  let title: String
  let subtitle: String?
  let artworkUrl: String?
  let preferredAudioLang: String?
  let preferredSubLang: String?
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
  private var statusObservation: NSKeyValueObservation?
  private var timeControlObservation: NSKeyValueObservation?
  private var endObserver: NSObjectProtocol?
  private var failObserver: NSObjectProtocol?
  private var errorLogObserver: NSObjectProtocol?
  private var backgroundObserver: NSObjectProtocol?
  private var artworkTask: URLSessionDataTask?
  private var remoteCommandTargets: [(MPRemoteCommand, Any)] = []

  private var currentTitle: String = ""
  private var currentSubtitle: String = ""
  private var cachedArtwork: MPMediaItemArtwork?
  private var startMs: Int64 = 0
  private var preferredAudioLang: String?
  private var preferredSubLang: String?

  private static let maxPresentationRetries = 6

  private var hasActiveSession = false
  private var didStartInitialSeek = false
  private var didFinishInitialSeek = false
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
      self.presentPlayer(args: args, url: url, invoke: invoke, generation: generation)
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
    cachedArtwork = nil
    startMs = max(0, args.startMs ?? 0)
    preferredAudioLang = args.preferredAudioLang
    preferredSubLang = args.preferredSubLang
    hasActiveSession = true
    didStartInitialSeek = false
    didFinishInitialSeek = false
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
            }
          }
        } else {
          didFinishInitialSeek = true
          player?.play()
          updateNowPlayingInfo()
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

    if let authStatus = detectAuthFailureStatusCode(item: item, error: error) {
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
      }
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
    statusObservation?.invalidate()
    statusObservation = nil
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
    didPlayToEnd = false
    lastEndedPositionMs = 0
    lastEndedDurationMs = 0
    isRestoringFromPiP = false
    cachedArtwork = nil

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
  }

  func playerViewController(
    _ playerViewController: AVPlayerViewController,
    failedToStartPictureInPictureWithError error: Error
  ) {
    playerVC?.isPictureInPictureActive = false
  }

  func playerViewControllerDidStopPictureInPicture(_ playerViewController: AVPlayerViewController) {
    playerVC?.isPictureInPictureActive = false
    let wasRestoring = isRestoringFromPiP
    isRestoringFromPiP = false
    if !wasRestoring && playerViewController.presentingViewController == nil && !isClosingProgrammatically {
      emitFinalCloseIfNeeded()
      teardownPlayerResources()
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
