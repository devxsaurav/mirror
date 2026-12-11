import AVFoundation
import AVKit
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
  private weak var playerVC: MirrorPlayerViewController?

  private var timeObserverToken: Any?
  private var statusObservation: NSKeyValueObservation?
  private var timeControlObservation: NSKeyValueObservation?
  private var endObserver: NSObjectProtocol?
  private var failObserver: NSObjectProtocol?
  private var errorLogObserver: NSObjectProtocol?
  private var artworkTask: URLSessionDataTask?

  private var currentTitle: String = ""
  private var currentSubtitle: String = ""
  private var cachedArtwork: MPMediaItemArtwork?
  private var startMs: Int64 = 0
  private var preferredAudioLang: String?
  private var preferredSubLang: String?

  private var didApplyInitialSeek = false
  private var didEmitClosed = false
  private var didEmitNoToken = false
  private var isClosingProgrammatically = false
  private var remoteCommandsInstalled = false

  @objc public func open(_ invoke: Invoke) throws {
    let args = try invoke.parseArgs(OpenPlayerArgs.self)
    guard let url = URL(string: args.url), !args.url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
      invoke.reject("Invalid playback URL")
      return
    }

    DispatchQueue.main.async { [weak self] in
      guard let self = self else {
        invoke.reject("Player plugin unavailable")
        return
      }

      self.presentPlayer(args: args, url: url, invoke: invoke)
    }
  }

  @objc public func close(_ invoke: Invoke) throws {
    DispatchQueue.main.async { [weak self] in
      guard let self = self else {
        invoke.resolve()
        return
      }
      self.closeActivePlayer(emitEvents: true) {
        invoke.resolve()
      }
    }
  }

  private func presentPlayer(args: OpenPlayerArgs, url: URL, invoke: Invoke) {
    // Clean up any prior playback session first.
    if self.playerVC != nil || self.player != nil {
      self.closeActivePlayer(emitEvents: false) { [weak self] in
        self?.presentFreshPlayer(args: args, url: url, invoke: invoke)
      }
    } else {
      self.presentFreshPlayer(args: args, url: url, invoke: invoke)
    }
  }

  private func presentFreshPlayer(args: OpenPlayerArgs, url: URL, invoke: Invoke) {
    guard let presenter = invoke.presentingViewController() ?? self.manager.viewController else {
      invoke.reject("No presenting view controller available")
      return
    }

    configureAudioSession()

    currentTitle = args.title
    currentSubtitle = args.subtitle ?? ""
    cachedArtwork = nil
    startMs = max(0, args.startMs ?? 0)
    preferredAudioLang = args.preferredAudioLang
    preferredSubLang = args.preferredSubLang
    didApplyInitialSeek = false
    didEmitClosed = false
    didEmitNoToken = false
    isClosingProgrammatically = false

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

    self.playerItem = item
    self.player = avPlayer
    self.playerVC = vc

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
      try session.setCategory(.playback, mode: .moviePlayback, options: [.allowAirPlay])
      try session.setActive(true)
    } catch {
      // Non-fatal: AVPlayer can still play foreground video if category setup fails on simulator.
    }
  }

  private func installObservers(player: AVPlayer, item: AVPlayerItem) {
    statusObservation = item.observe(\.status, options: [.new]) { [weak self] observedItem, _ in
      DispatchQueue.main.async {
        self?.handleItemStatusChange(observedItem)
      }
    }

    timeControlObservation = player.observe(\.timeControlStatus, options: [.new]) { [weak self] avPlayer, _ in
      DispatchQueue.main.async {
        guard let self = self else { return }
        self.updateNowPlayingInfo()
        if avPlayer.timeControlStatus == .paused && self.didApplyInitialSeek {
          self.emitProgress(reason: "pause")
        }
      }
    }

    let interval = CMTime(seconds: 5.0, preferredTimescale: 600)
    timeObserverToken = player.addPeriodicTimeObserver(forInterval: interval, queue: .main) { [weak self] _ in
      guard let self = self else { return }
      self.updateNowPlayingInfo()
      if self.player?.timeControlStatus == .playing {
        self.emitProgress(reason: "periodic")
      }
    }

    let nc = NotificationCenter.default
    endObserver = nc.addObserver(
      forName: .AVPlayerItemDidPlayToEndTime,
      object: item,
      queue: .main
    ) { [weak self] _ in
      guard let self = self else { return }
      let (posMs, durMs) = self.currentPositionAndDurationMs()
      let finalPos = durMs > 0 ? max(posMs, durMs) : posMs
      self.emitProgress(reason: "ended", positionOverrideMs: finalPos, durationOverrideMs: durMs)
      try? self.trigger("ended", data: EndedPayload(positionMs: finalPos, durationMs: durMs))
    }

    failObserver = nc.addObserver(
      forName: .AVPlayerItemFailedToPlayToEndTime,
      object: item,
      queue: .main
    ) { [weak self] note in
      guard let self = self else { return }
      let err = note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? NSError
      self.handlePlaybackFailure(item: item, error: err)
    }

    errorLogObserver = nc.addObserver(
      forName: .AVPlayerItemNewErrorLogEntry,
      object: item,
      queue: .main
    ) { [weak self] _ in
      guard let self = self else { return }
      if let lastEvent = item.errorLog()?.events.last, lastEvent.errorStatusCode == 401 {
        self.emitNoTokenError(message: lastEvent.errorComment ?? "Playback session expired (HTTP 401)")
      }
    }
  }

  private func handleItemStatusChange(_ item: AVPlayerItem) {
    switch item.status {
    case .readyToPlay:
      applyTrackPreferences(item: item)
      updateNowPlayingInfo()
      if !didApplyInitialSeek {
        didApplyInitialSeek = true
        if startMs > 0 {
          let targetTime = CMTime(value: startMs, timescale: 1000)
          player?.seek(to: targetTime, toleranceBefore: .zero, toleranceAfter: .zero) { [weak self] _ in
            self?.player?.play()
            self?.updateNowPlayingInfo()
          }
        } else {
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

  private func handlePlaybackFailure(item: AVPlayerItem, error: NSError?) {
    let statusCode = item.errorLog()?.events.last?.errorStatusCode
    let message = error?.localizedDescription ?? "Playback failed"
    let isAuthFailure =
      statusCode == 401
      || message.contains("NO_TOKEN")
      || message.contains("401")

    if isAuthFailure {
      emitNoTokenError(message: message)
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

  private func emitNoTokenError(message: String) {
    guard !didEmitNoToken else { return }
    didEmitNoToken = true
    player?.pause()
    emitProgress(reason: "pause")
    try? trigger(
      "error",
      data: ErrorPayload(message: message, code: "NO_TOKEN", statusCode: 401)
    )
  }

  private func applyTrackPreferences(item: AVPlayerItem) {
    let asset = item.asset

    if let audioPref = preferredAudioLang,
       !audioPref.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
       let audibleGroup = asset.mediaSelectionGroup(forMediaCharacteristic: .audible) {
      if let match = audibleGroup.options.first(where: { TrackLanguageMatcher.matches(option: $0, preferred: audioPref) }) {
        item.select(match, in: audibleGroup)
      }
    }

    if let subPref = preferredSubLang,
       let legibleGroup = asset.mediaSelectionGroup(forMediaCharacteristic: .legible) {
      let lower = subPref.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
      if lower.isEmpty || lower == "off" || lower == "none" {
        item.select(nil, in: legibleGroup)
      } else if let match = legibleGroup.options.first(where: { TrackLanguageMatcher.matches(option: $0, preferred: subPref) }) {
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

  private func closeActivePlayer(emitEvents: Bool, completion: @escaping () -> Void) {
    isClosingProgrammatically = true
    if emitEvents {
      emitFinalCloseIfNeeded()
    }
    let vc = playerVC
    teardownPlayerResources()
    if let vc = vc, vc.presentingViewController != nil {
      vc.dismiss(animated: true) {
        completion()
      }
    } else {
      completion()
    }
  }

  private func emitFinalCloseIfNeeded() {
    guard !didEmitClosed else { return }
    didEmitClosed = true
    let (posMs, durMs) = currentPositionAndDurationMs()
    emitProgress(reason: "close", positionOverrideMs: posMs, durationOverrideMs: durMs)
    try? trigger("closed", data: ClosedPayload(positionMs: posMs, durationMs: durMs))
  }

  private func teardownPlayerResources() {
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

    player?.pause()
    player?.replaceCurrentItem(with: nil)
    player = nil
    playerItem = nil
    playerVC?.player = nil
    playerVC = nil

    removeRemoteCommands()
    MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
    try? AVAudioSession.sharedInstance().setActive(false, options: [.notifyOthersOnDeactivation])
  }

  private func updateNowPlayingInfo() {
    guard let player = player else { return }
    var info: [String: Any] = [
      MPMediaItemPropertyTitle: currentTitle,
      MPNowPlayingInfoPropertyPlaybackRate: player.timeControlStatus == .playing ? 1.0 : 0.0,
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
    artworkTask?.cancel()
    artworkTask = URLSession.shared.dataTask(with: url) { [weak self] data, _, _ in
      guard let data = data, let image = UIImage(data: data) else { return }
      let artwork = MPMediaItemArtwork(boundsSize: image.size) { _ in image }
      DispatchQueue.main.async {
        guard let self = self, self.player != nil else { return }
        self.cachedArtwork = artwork
        self.updateNowPlayingInfo()
      }
    }
    artworkTask?.resume()
  }

  private func installRemoteCommands() {
    guard !remoteCommandsInstalled else { return }
    remoteCommandsInstalled = true
    let center = MPRemoteCommandCenter.shared()

    center.playCommand.isEnabled = true
    center.playCommand.addTarget { [weak self] _ in
      self?.player?.play()
      self?.updateNowPlayingInfo()
      return .success
    }

    center.pauseCommand.isEnabled = true
    center.pauseCommand.addTarget { [weak self] _ in
      self?.player?.pause()
      self?.updateNowPlayingInfo()
      return .success
    }

    center.togglePlayPauseCommand.isEnabled = true
    center.togglePlayPauseCommand.addTarget { [weak self] _ in
      guard let player = self?.player else { return .commandFailed }
      if player.timeControlStatus == .playing {
        player.pause()
      } else {
        player.play()
      }
      self?.updateNowPlayingInfo()
      return .success
    }

    center.skipForwardCommand.isEnabled = true
    center.skipForwardCommand.preferredIntervals = [10]
    center.skipForwardCommand.addTarget { [weak self] event in
      guard let self = self, let player = self.player else { return .commandFailed }
      let delta = (event as? MPSkipIntervalCommandEvent)?.interval ?? 10
      let next = CMTimeAdd(player.currentTime(), CMTime(seconds: delta, preferredTimescale: 600))
      player.seek(to: next)
      self.updateNowPlayingInfo()
      return .success
    }

    center.skipBackwardCommand.isEnabled = true
    center.skipBackwardCommand.preferredIntervals = [10]
    center.skipBackwardCommand.addTarget { [weak self] event in
      guard let self = self, let player = self.player else { return .commandFailed }
      let delta = (event as? MPSkipIntervalCommandEvent)?.interval ?? 10
      let prev = CMTimeSubtract(player.currentTime(), CMTime(seconds: delta, preferredTimescale: 600))
      player.seek(to: CMTimeMaximum(prev, .zero))
      self.updateNowPlayingInfo()
      return .success
    }

    center.changePlaybackPositionCommand.isEnabled = true
    center.changePlaybackPositionCommand.addTarget { [weak self] event in
      guard let self = self,
            let player = self.player,
            let posEvent = event as? MPChangePlaybackPositionCommandEvent else {
        return .commandFailed
      }
      let target = CMTime(seconds: posEvent.positionTime, preferredTimescale: 600)
      player.seek(to: target) { [weak self] _ in
        self?.updateNowPlayingInfo()
      }
      return .success
    }
  }

  private func removeRemoteCommands() {
    guard remoteCommandsInstalled else { return }
    remoteCommandsInstalled = false
    let center = MPRemoteCommandCenter.shared()
    center.playCommand.removeTarget(nil)
    center.pauseCommand.removeTarget(nil)
    center.togglePlayPauseCommand.removeTarget(nil)
    center.skipForwardCommand.removeTarget(nil)
    center.skipBackwardCommand.removeTarget(nil)
    center.changePlaybackPositionCommand.removeTarget(nil)
  }

  // MARK: - AVPlayerViewControllerDelegate (Picture in Picture)

  func playerViewControllerWillStartPictureInPicture(_ playerViewController: AVPlayerViewController) {
    playerVC?.isPictureInPictureActive = true
  }

  func playerViewControllerDidStopPictureInPicture(_ playerViewController: AVPlayerViewController) {
    playerVC?.isPictureInPictureActive = false
    if playerViewController.presentingViewController == nil && !isClosingProgrammatically {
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
    guard let presenter = self.manager.viewController else {
      completionHandler(false)
      return
    }
    presenter.present(playerViewController, animated: true) {
      completionHandler(true)
    }
  }
}

@_cdecl("init_plugin_mirror_player")
public func initPlugin() -> Plugin {
  return MirrorPlayerPlugin()
}
