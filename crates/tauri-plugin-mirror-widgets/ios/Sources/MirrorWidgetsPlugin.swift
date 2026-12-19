import Foundation
import ImageIO
import os
import SwiftRs
import Tauri
import UIKit

#if canImport(WidgetKit)
import WidgetKit
#endif

private struct WidgetArtworkTransferArgs: Decodable {
  let fileName: String
  let sourcePath: String
}

private struct SyncWidgetsArgs: Decodable {
  let snapshotJson: String
  let artwork: [WidgetArtworkTransferArgs]?
  let activeArtworkFiles: [String]?
  let reloadTimelines: Bool?
}

private struct OpenExternalUrlArgs: Decodable {
  let url: String
}

private struct LifecyclePayload: Encodable {
  let event: String
}

private enum MirrorWidgetsPluginError: LocalizedError {
  case noAppGroupContainer(candidates: [String])

  var errorDescription: String? {
    switch self {
    case .noAppGroupContainer(let candidates):
      let joined = candidates.joined(separator: ", ")
      return "No App Group container provisioned (tried: \(joined))"
    }
  }
}

/// Thread-safe one-shot gate ensuring background task teardown and invoke completion run once.
private final class OnceGate {
  private let lock = NSLock()
  private var didRun = false

  func run(_ action: () -> Void) {
    lock.lock()
    guard !didRun else {
      lock.unlock()
      return
    }
    didRun = true
    lock.unlock()
    action()
  }
}

/// Main-thread-confined holder for a `UIBackgroundTaskIdentifier`; `end()` is idempotent.
private final class BackgroundTaskBox {
  var id: UIBackgroundTaskIdentifier = .invalid

  func begin(name: String, onExpire: (() -> Void)? = nil) {
    end()
    id = UIApplication.shared.beginBackgroundTask(withName: name) { [weak self] in
      onExpire?()
      self?.end()
    }
  }

  func end() {
    guard id != .invalid else { return }
    UIApplication.shared.endBackgroundTask(id)
    id = .invalid
  }
}

final class MirrorWidgetsPlugin: Plugin {
  private static let logger = Logger(subsystem: "com.netmirror.ios", category: "MirrorWidgetsPlugin")
  private static let defaultAppGroupId = "group.com.netmirror.ios"
  private static let maxArtworkPixelWidth: CGFloat = 640
  private static let artworkJpegQuality: CGFloat = 0.82
  private static let xpcFlushTimeoutSeconds: TimeInterval = 1.5
  private static let fileCoordinationTimeoutSeconds: TimeInterval = 2.5
  private static let lifecycleTaskTimeoutSeconds: TimeInterval = 6.0

  private let workQueue = DispatchQueue(
    label: "com.netmirror.ios.widgets.sync",
    qos: .utility
  )
  // Separate queue for timeout watchdogs so a blocked `workQueue` cannot delay cancellation.
  private let timeoutQueue = DispatchQueue(
    label: "com.netmirror.ios.widgets.timeout",
    qos: .utility
  )

  private var didInstallLifecycleObservers = false
  private var lifecycleObservers: [NSObjectProtocol] = []
  private let lifecycleBackgroundTask = BackgroundTaskBox()
  private var lifecycleTaskEndWorkItem: DispatchWorkItem?

  deinit {
    let nc = NotificationCenter.default
    for observer in lifecycleObservers {
      nc.removeObserver(observer)
    }
    lifecycleObservers.removeAll()
    lifecycleTaskEndWorkItem?.cancel()
    lifecycleTaskEndWorkItem = nil
    if Thread.isMainThread {
      lifecycleBackgroundTask.end()
    } else {
      let box = lifecycleBackgroundTask
      DispatchQueue.main.async {
        box.end()
      }
    }
  }

  /// Registers native `UIApplication` lifecycle observers so Mirror can flush snapshots and
  /// reload WidgetKit while holding a `UIBackgroundTask` the instant the user leaves the app.
  func installLifecycleObservers() {
    guard !didInstallLifecycleObservers else { return }
    didInstallLifecycleObservers = true

    let nc = NotificationCenter.default
    let resignObs = nc.addObserver(
      forName: UIApplication.willResignActiveNotification,
      object: nil,
      queue: .main
    ) { [weak self] _ in
      self?.handleBackgroundTransition(eventName: "willResignActive")
    }

    let bgObs = nc.addObserver(
      forName: UIApplication.didEnterBackgroundNotification,
      object: nil,
      queue: .main
    ) { [weak self] _ in
      self?.handleBackgroundTransition(eventName: "didEnterBackground")
    }

    let activeObs = nc.addObserver(
      forName: UIApplication.didBecomeActiveNotification,
      object: nil,
      queue: .main
    ) { [weak self] _ in
      guard let self = self else { return }
      self.endLifecycleBackgroundTaskOnMain()
      try? self.trigger("lifecycle", data: LifecyclePayload(event: "didBecomeActive"))
    }

    lifecycleObservers = [resignObs, bgObs, activeObs]
  }

  private func handleBackgroundTransition(eventName: String) {
    lifecycleTaskEndWorkItem?.cancel()
    lifecycleBackgroundTask.begin(name: "mirror.widgets.lifecycle.\(eventName)")

    let endWork = DispatchWorkItem { [weak self] in
      self?.endLifecycleBackgroundTaskOnMain()
    }
    lifecycleTaskEndWorkItem = endWork
    DispatchQueue.main.asyncAfter(
      deadline: .now() + Self.lifecycleTaskTimeoutSeconds,
      execute: endWork
    )

    try? trigger("lifecycle", data: LifecyclePayload(event: eventName))
  }

  private func endLifecycleBackgroundTaskOnMain() {
    lifecycleTaskEndWorkItem?.cancel()
    lifecycleTaskEndWorkItem = nil
    lifecycleBackgroundTask.end()
  }

  private func endBackgroundTaskSafely(_ box: BackgroundTaskBox) {
    if Thread.isMainThread {
      box.end()
    } else {
      DispatchQueue.main.async {
        box.end()
      }
    }
  }

  @objc public func syncSnapshot(_ invoke: Invoke) throws {
    let args = try invoke.parseArgs(SyncWidgetsArgs.self)
    guard let snapshotData = args.snapshotJson.data(using: .utf8), !snapshotData.isEmpty else {
      invoke.reject("Invalid widget snapshot JSON")
      return
    }
    let shouldReload = args.reloadTimelines ?? true

    let finishGate = OnceGate()
    let coordinatorLock = NSLock()
    var didCancel = false
    var activeCoordinator: NSFileCoordinator?
    let cancelCoordinator = {
      coordinatorLock.lock()
      didCancel = true
      let coord = activeCoordinator
      activeCoordinator = nil
      coordinatorLock.unlock()
      coord?.cancel()
    }
    let registerCoordinator: (NSFileCoordinator) -> Bool = { coord in
      coordinatorLock.lock()
      if didCancel {
        coordinatorLock.unlock()
        return false
      }
      activeCoordinator = coord
      coordinatorLock.unlock()
      return true
    }
    let clearCoordinator = {
      coordinatorLock.lock()
      activeCoordinator = nil
      coordinatorLock.unlock()
    }

    let backgroundTask = BackgroundTaskBox()
    let finish: (String?) -> Void = { [weak self] errorMessage in
      finishGate.run {
        cancelCoordinator()
        if let self = self {
          self.endBackgroundTaskSafely(backgroundTask)
        } else if Thread.isMainThread {
          backgroundTask.end()
        } else {
          DispatchQueue.main.async {
            backgroundTask.end()
          }
        }
        if let errorMessage = errorMessage {
          invoke.reject(errorMessage)
        } else {
          invoke.resolve()
        }
      }
    }

    // Begin UIBackgroundTask asynchronously on main instead of `DispatchQueue.main.sync` so
    // Tauri's single shared serial `ipcDispatchQueue` is never blocked waiting on main.
    DispatchQueue.main.async { [weak self] in
      backgroundTask.begin(name: "mirror.widgets.sync") {
        finish("Widget snapshot sync expired in background")
      }
      guard let self = self else {
        finish(nil)
        return
      }
      self.workQueue.async { [weak self] in
        guard let self = self else {
          finish(nil)
          return
        }
        do {
          let groupId = try self.persistSnapshot(
            snapshotData: snapshotData,
            artwork: args.artwork ?? [],
            activeArtworkFiles: args.activeArtworkFiles ?? [],
            registerCoordinator: registerCoordinator,
            clearCoordinator: clearCoordinator
          )
          if shouldReload {
            self.reloadWidgetTimelinesAndFlush {
              Self.logger.debug("Widget timeline reload flushed for \(groupId, privacy: .public)")
              finish(nil)
            }
          } else {
            finish(nil)
          }
        } catch {
          finish("Failed to persist widget snapshot: \(error.localizedDescription)")
        }
      }
    }
  }

  @objc public func reloadAll(_ invoke: Invoke) throws {
    let finishGate = OnceGate()
    let backgroundTask = BackgroundTaskBox()
    let finish: () -> Void = { [weak self] in
      finishGate.run {
        if let self = self {
          self.endBackgroundTaskSafely(backgroundTask)
        } else if Thread.isMainThread {
          backgroundTask.end()
        } else {
          DispatchQueue.main.async {
            backgroundTask.end()
          }
        }
        invoke.resolve()
      }
    }

    DispatchQueue.main.async { [weak self] in
      backgroundTask.begin(name: "mirror.widgets.reload") {
        finish()
      }
      guard let self = self else {
        finish()
        return
      }
      self.workQueue.async { [weak self] in
        guard let self = self else {
          finish()
          return
        }
        self.reloadWidgetTimelinesAndFlush {
          finish()
        }
      }
    }
  }

  @objc public func openExternalUrl(_ invoke: Invoke) throws {
    let args = try invoke.parseArgs(OpenExternalUrlArgs.self)
    let trimmed = args.url.trimmingCharacters(in: .whitespacesAndNewlines)
    guard let url = URL(string: trimmed),
          let scheme = url.scheme?.lowercased(),
          ["https", "sidestore", "altstore"].contains(scheme) else {
      invoke.reject("Unsupported or invalid external URL")
      return
    }

    DispatchQueue.main.async {
      UIApplication.shared.open(url, options: [:]) { success in
        if success {
          invoke.resolve()
        } else {
          invoke.reject("Could not open \(scheme):// link — make sure the app is installed")
        }
      }
    }
  }

  /// Extracts `com.apple.security.application-groups` from `embedded.mobileprovision` when present
  /// so dynamically re-signed builds (Xcode, AltStore, SideStore, Sideloadly) resolve the exact
  /// provisioned App Group even if its identifier does not follow `group.<bundleId>`.
  private static func provisionedAppGroups() -> [String] {
    guard let provisionURL = Bundle.main.url(forResource: "embedded", withExtension: "mobileprovision"),
          let raw = try? Data(contentsOf: provisionURL),
          let startRange = raw.range(of: Data("<plist".utf8)),
          let endRange = raw.range(of: Data("</plist>".utf8), options: .backwards),
          startRange.lowerBound < endRange.upperBound else {
      return []
    }
    let plistData = raw.subdata(in: startRange.lowerBound..<endRange.upperBound)
    guard let plist = try? PropertyListSerialization.propertyList(from: plistData, options: [], format: nil) as? [String: Any],
          let entitlements = plist["Entitlements"] as? [String: Any],
          let groups = entitlements["com.apple.security.application-groups"] as? [String] else {
      return []
    }
    return groups
      .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
      .filter { !$0.isEmpty && !$0.contains("$(") }
  }

  /// Resolves the shared App Group container dynamically for standard Xcode signing,
  /// AltStore / SideStore (`ALTAppGroups` / Team-ID-suffixed bundle IDs), and Sideloadly.
  private func resolveAppGroupContainer() -> (resolved: (groupId: String, url: URL)?, candidates: [String]) {
    var candidates: [String] = []

    if let altGroups = Bundle.main.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] {
      for raw in altGroups {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty && !trimmed.contains("$(") {
          candidates.append(trimmed)
        }
      }
    }

    candidates.append(contentsOf: Self.provisionedAppGroups())

    if let bundleId = Bundle.main.bundleIdentifier?.trimmingCharacters(in: .whitespacesAndNewlines),
       !bundleId.isEmpty {
      candidates.append("group.\(bundleId)")
    }

    if let configured = Bundle.main.object(forInfoDictionaryKey: "MirrorAppGroupIdentifier") as? String {
      let trimmed = configured.trimmingCharacters(in: .whitespacesAndNewlines)
      if !trimmed.isEmpty && !trimmed.contains("$(") {
        candidates.append(trimmed)
      }
    }

    candidates.append(Self.defaultAppGroupId)

    var uniqueCandidates: [String] = []
    var seen = Set<String>()
    for groupId in candidates where seen.insert(groupId).inserted {
      uniqueCandidates.append(groupId)
    }

    let fm = FileManager.default
    for groupId in uniqueCandidates {
      if let url = fm.containerURL(forSecurityApplicationGroupIdentifier: groupId) {
        return ((groupId, url), uniqueCandidates)
      }
    }

    return (nil, uniqueCandidates)
  }

  private func persistSnapshot(
    snapshotData: Data,
    artwork: [WidgetArtworkTransferArgs],
    activeArtworkFiles: [String],
    registerCoordinator: (NSFileCoordinator) -> Bool,
    clearCoordinator: () -> Void
  ) throws -> String {
    let resolution = resolveAppGroupContainer()
    guard let resolved = resolution.resolved else {
      let tried = resolution.candidates.joined(separator: ", ")
      Self.logger.error("No App Group container provisioned; tried: \(tried, privacy: .public)")
      NSLog("[MirrorWidgetsPlugin] No App Group container provisioned; tried: %@", tried)
      throw MirrorWidgetsPluginError.noAppGroupContainer(candidates: resolution.candidates)
    }

    let fm = FileManager.default
    let widgetsDir = resolved.url.appendingPathComponent("MirrorWidgets", isDirectory: true)
    let artworkDir = widgetsDir.appendingPathComponent("artwork", isDirectory: true)

    do {
      try fm.createDirectory(at: artworkDir, withIntermediateDirectories: true)
    } catch {
      Self.logger.error("Failed to create widget directories: \(error.localizedDescription, privacy: .public)")
      NSLog("[MirrorWidgetsPlugin] Failed to create widget directories: %@", error.localizedDescription)
      throw error
    }

    var keepFiles = Set<String>()
    for name in activeArtworkFiles where isSafeFileName(name) {
      keepFiles.insert(name)
    }

    // 1. Write any missing or 0-byte artwork files BEFORE publishing snapshot.json so WidgetKit
    //    always finds referenced artwork already on disk.
    for item in artwork {
      guard isSafeFileName(item.fileName) else { continue }
      keepFiles.insert(item.fileName)

      let destURL = artworkDir.appendingPathComponent(item.fileName, isDirectory: false)
      if hasNonEmptyFile(at: destURL, fileManager: fm) {
        continue
      }

      let sourceURL = URL(fileURLWithPath: item.sourcePath)
      guard fm.fileExists(atPath: sourceURL.path) else { continue }

      if let encoded = downscaleArtworkToJPEG(at: sourceURL) {
        do {
          try encoded.write(
            to: destURL,
            options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
          )
        } catch {
          Self.logger.error("Failed to write artwork \(item.fileName, privacy: .public): \(error.localizedDescription, privacy: .public)")
          NSLog("[MirrorWidgetsPlugin] Failed to write artwork %@: %@", item.fileName, error.localizedDescription)
        }
      }
    }

    // 2. Coordinate-write snapshot.json atomically with first-unlock file protection so WidgetKit
    //    can safely read it from a separate process even while the device is locked.
    let snapshotURL = widgetsDir.appendingPathComponent("snapshot.json", isDirectory: false)
    var coordinationError: NSError?
    var writeError: Error?
    let coordinator = NSFileCoordinator(filePresenter: nil)
    guard registerCoordinator(coordinator) else {
      throw NSError(
        domain: NSCocoaErrorDomain,
        code: NSUserCancelledError,
        userInfo: [NSLocalizedDescriptionKey: "Widget snapshot sync cancelled"]
      )
    }
    let cancelWork = DispatchWorkItem { [weak coordinator] in
      coordinator?.cancel()
    }
    timeoutQueue.asyncAfter(
      deadline: .now() + Self.fileCoordinationTimeoutSeconds,
      execute: cancelWork
    )
    coordinator.coordinate(
      writingItemAt: snapshotURL,
      options: .forReplacing,
      error: &coordinationError
    ) { coordinatedURL in
      do {
        try snapshotData.write(
          to: coordinatedURL,
          options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication]
        )
      } catch {
        writeError = error
      }
    }
    cancelWork.cancel()
    clearCoordinator()
    if let writeError = writeError {
      Self.logger.error("Failed to write snapshot.json: \(writeError.localizedDescription, privacy: .public)")
      NSLog("[MirrorWidgetsPlugin] Failed to write snapshot.json: %@", writeError.localizedDescription)
      throw writeError
    }
    if let coordinationError = coordinationError {
      Self.logger.error("Failed to coordinate write for snapshot.json: \(coordinationError.localizedDescription, privacy: .public)")
      NSLog("[MirrorWidgetsPlugin] Failed to coordinate write for snapshot.json: %@", coordinationError.localizedDescription)
      throw coordinationError
    }

    // 3. Prune unreferenced artwork AFTER snapshot.json is atomically in place so a concurrent
    //    WidgetKit read of the previous snapshot never loses its artwork mid-transition.
    pruneStaleArtwork(in: artworkDir, keeping: keepFiles, fileManager: fm)

    return resolved.groupId
  }

  private func hasNonEmptyFile(at url: URL, fileManager: FileManager) -> Bool {
    guard let attrs = try? fileManager.attributesOfItem(atPath: url.path),
          let size = attrs[.size] as? NSNumber else {
      return false
    }
    return size.int64Value > 0
  }

  private func isSafeFileName(_ name: String) -> Bool {
    let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
    return !trimmed.isEmpty
      && !trimmed.contains("/")
      && !trimmed.contains("\\")
      && !trimmed.contains("..")
  }

  /// Downscales cached landscape artwork using ImageIO thumbnails to stay well under WidgetKit's
  /// 30 MB per-extension memory limit while keeping crisp 16:9 visuals on Retina screens.
  private func downscaleArtworkToJPEG(at sourceURL: URL) -> Data? {
    guard let imageSource = CGImageSourceCreateWithURL(sourceURL as CFURL, nil) else {
      return nil
    }

    var maxTarget = Self.maxArtworkPixelWidth
    if let props = CGImageSourceCopyPropertiesAtIndex(imageSource, 0, nil) as? [CFString: Any],
       let pixelWidth = props[kCGImagePropertyPixelWidth] as? CGFloat,
       let pixelHeight = props[kCGImagePropertyPixelHeight] as? CGFloat,
       pixelWidth > 0, pixelHeight > 0 {
      let longestEdge = max(pixelWidth, pixelHeight)
      if longestEdge < maxTarget {
        maxTarget = longestEdge
      }
    }

    let options: [CFString: Any] = [
      kCGImageSourceCreateThumbnailFromImageAlways: true,
      kCGImageSourceShouldCacheImmediately: true,
      kCGImageSourceCreateThumbnailWithTransform: true,
      kCGImageSourceThumbnailMaxPixelSize: maxTarget,
    ]

    if let cgImage = CGImageSourceCreateThumbnailAtIndex(imageSource, 0, options as CFDictionary) {
      return UIImage(cgImage: cgImage).jpegData(compressionQuality: Self.artworkJpegQuality)
    }

    if let fallbackImage = UIImage(contentsOfFile: sourceURL.path) {
      return fallbackImage.jpegData(compressionQuality: Self.artworkJpegQuality)
    }

    return nil
  }

  private func pruneStaleArtwork(
    in artworkDir: URL,
    keeping activeFiles: Set<String>,
    fileManager: FileManager
  ) {
    guard let entries = try? fileManager.contentsOfDirectory(
      at: artworkDir,
      includingPropertiesForKeys: nil,
      options: [.skipsHiddenFiles]
    ) else {
      return
    }
    for url in entries {
      if !activeFiles.contains(url.lastPathComponent) {
        try? fileManager.removeItem(at: url)
      }
    }
  }

  /// Requests WidgetKit timeline reloads and performs a bounded `getCurrentConfigurations` XPC
  /// round-trip barrier so `chronod` receives the reload request before any background task ends.
  private func reloadWidgetTimelinesAndFlush(completion: @escaping () -> Void) {
    #if canImport(WidgetKit)
    if #available(iOS 14.0, *) {
      WidgetCenter.shared.reloadAllTimelines()

      let gate = OnceGate()
      let lock = NSLock()
      var timeoutItem: DispatchWorkItem?
      let finishOnce = {
        gate.run {
          lock.lock()
          let item = timeoutItem
          timeoutItem = nil
          lock.unlock()
          item?.cancel()
          completion()
        }
      }

      let timeout = DispatchWorkItem {
        finishOnce()
      }
      lock.lock()
      timeoutItem = timeout
      lock.unlock()
      timeoutQueue.asyncAfter(deadline: .now() + Self.xpcFlushTimeoutSeconds, execute: timeout)

      WidgetCenter.shared.getCurrentConfigurations { _ in
        finishOnce()
      }
      return
    }
    #endif
    completion()
  }
}

@_cdecl("init_plugin_mirror_widgets")
public func initPlugin() -> Plugin {
  let plugin = MirrorWidgetsPlugin()
  plugin.installLifecycleObservers()
  return plugin
}
