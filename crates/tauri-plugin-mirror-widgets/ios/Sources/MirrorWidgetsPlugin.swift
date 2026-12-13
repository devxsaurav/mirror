import Foundation
import ImageIO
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
}

private struct OpenExternalUrlArgs: Decodable {
  let url: String
}

/// Main-thread-confined holder for a `UIBackgroundTaskIdentifier`; `end()` is idempotent.
private final class BackgroundTaskBox {
  var id: UIBackgroundTaskIdentifier = .invalid

  func end() {
    guard id != .invalid else { return }
    UIApplication.shared.endBackgroundTask(id)
    id = .invalid
  }
}

final class MirrorWidgetsPlugin: Plugin {
  private static let defaultAppGroupId = "group.com.netmirror.ios"
  private static let maxArtworkPixelWidth: CGFloat = 640
  private static let artworkJpegQuality: CGFloat = 0.82

  private let workQueue = DispatchQueue(
    label: "com.netmirror.ios.widgets.sync",
    qos: .utility
  )

  @objc public func syncSnapshot(_ invoke: Invoke) throws {
    let args = try invoke.parseArgs(SyncWidgetsArgs.self)
    guard let snapshotData = args.snapshotJson.data(using: .utf8), !snapshotData.isEmpty else {
      invoke.reject("Invalid widget snapshot JSON")
      return
    }

    // Keep the process alive long enough to write snapshot.json and reload timelines even if the
    // user leaves the app right after closing the player; otherwise iOS can suspend us mid-write
    // and the widgets stay stale until the next launch. UIApplication must be touched on main.
    let backgroundTask = BackgroundTaskBox()
    let beginTask = {
      backgroundTask.id = UIApplication.shared.beginBackgroundTask(withName: "mirror.widgets.sync") {
        backgroundTask.end()
      }
    }
    if Thread.isMainThread {
      beginTask()
    } else {
      DispatchQueue.main.sync(execute: beginTask)
    }

    workQueue.async { [weak self] in
      defer { DispatchQueue.main.async { backgroundTask.end() } }
      guard let self = self else {
        invoke.resolve()
        return
      }
      do {
        try self.persistSnapshot(
          snapshotData: snapshotData,
          artwork: args.artwork ?? [],
          activeArtworkFiles: args.activeArtworkFiles ?? []
        )
        invoke.resolve()
      } catch {
        invoke.reject("Failed to persist widget snapshot: \(error.localizedDescription)")
      }
    }
  }

  @objc public func reloadAll(_ invoke: Invoke) throws {
    workQueue.async { [weak self] in
      self?.reloadWidgetTimelines()
      invoke.resolve()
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

  /// Resolves the shared App Group container dynamically so both standard Xcode signing and
  /// AltStore / SideStore sideload re-signing (which appends a Team ID suffix to the bundle ID)
  /// resolve the active App Group container cleanly without crashing when unprovisioned.
  private func resolveAppGroupContainerURL() -> URL? {
    var candidates: [String] = []

    if let altGroups = Bundle.main.object(forInfoDictionaryKey: "ALTAppGroups") as? [String] {
      for raw in altGroups {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty && !trimmed.contains("$(") {
          candidates.append(trimmed)
        }
      }
    }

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

    var seen = Set<String>()
    let fm = FileManager.default
    for groupId in candidates {
      guard seen.insert(groupId).inserted else { continue }
      if let url = fm.containerURL(forSecurityApplicationGroupIdentifier: groupId) {
        return url
      }
    }

    return nil
  }

  private func persistSnapshot(
    snapshotData: Data,
    artwork: [WidgetArtworkTransferArgs],
    activeArtworkFiles: [String]
  ) throws {
    guard let containerURL = resolveAppGroupContainerURL() else {
      NSLog("[MirrorWidgetsPlugin] No App Group container provisioned; skipping widget sync.")
      return
    }

    let fm = FileManager.default
    let widgetsDir = containerURL.appendingPathComponent("MirrorWidgets", isDirectory: true)
    let artworkDir = widgetsDir.appendingPathComponent("artwork", isDirectory: true)

    do {
      try fm.createDirectory(at: artworkDir, withIntermediateDirectories: true)
    } catch {
      NSLog("[MirrorWidgetsPlugin] Failed to create widget directories: %@", error.localizedDescription)
      throw error
    }

    var keepFiles = Set<String>()
    for name in activeArtworkFiles where isSafeFileName(name) {
      keepFiles.insert(name)
    }

    for item in artwork {
      guard isSafeFileName(item.fileName) else { continue }
      keepFiles.insert(item.fileName)

      let destURL = artworkDir.appendingPathComponent(item.fileName, isDirectory: false)
      if fm.fileExists(atPath: destURL.path) {
        continue
      }

      let sourceURL = URL(fileURLWithPath: item.sourcePath)
      guard fm.fileExists(atPath: sourceURL.path) else { continue }

      if let encoded = downscaleArtworkToJPEG(at: sourceURL) {
        do {
          try encoded.write(to: destURL, options: [.atomic])
        } catch {
          NSLog("[MirrorWidgetsPlugin] Failed to write artwork %@: %@", item.fileName, error.localizedDescription)
        }
      }
    }

    pruneStaleArtwork(in: artworkDir, keeping: keepFiles, fileManager: fm)

    let snapshotURL = widgetsDir.appendingPathComponent("snapshot.json", isDirectory: false)
    do {
      try snapshotData.write(to: snapshotURL, options: [.atomic])
    } catch {
      NSLog("[MirrorWidgetsPlugin] Failed to write snapshot.json: %@", error.localizedDescription)
      throw error
    }

    reloadWidgetTimelines()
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

  private func reloadWidgetTimelines() {
    #if canImport(WidgetKit)
    if #available(iOS 14.0, *) {
      WidgetCenter.shared.reloadAllTimelines()
    }
    #endif
  }
}

@_cdecl("init_plugin_mirror_widgets")
public func initPlugin() -> Plugin {
  return MirrorWidgetsPlugin()
}
