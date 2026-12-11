import Foundation
import SwiftUI
import UIKit
import WidgetKit

// MARK: - Snapshot Models (matches Rust `WidgetSnapshot` camelCase JSON)

struct WidgetSnapshot: Codable, Equatable {
  let schemaVersion: Int
  let updatedAt: Int64
  let continueWatching: ContinueWatchingWidgetItem?
  let quickBar: QuickBarWidgetState
  let watchlist: [WatchlistWidgetItem]

  static let empty = WidgetSnapshot(
    schemaVersion: 1,
    updatedAt: 0,
    continueWatching: nil,
    quickBar: QuickBarWidgetState(hasContinueWatching: false, completedDownloadCount: 0),
    watchlist: []
  )

  static let placeholder = WidgetSnapshot(
    schemaVersion: 1,
    updatedAt: 1_700_000_000,
    continueWatching: ContinueWatchingWidgetItem(
      ott: "nf",
      titleId: "placeholder",
      title: "Dark",
      subtitle: "S1 · E3 · 28:14",
      metaLabel: "24m left",
      ctaLabel: "Resume",
      isUpNext: false,
      progressPercent: 54,
      showProgress: true,
      isOffline: true,
      artworkFile: nil
    ),
    quickBar: QuickBarWidgetState(hasContinueWatching: true, completedDownloadCount: 3),
    watchlist: [
      WatchlistWidgetItem(
        ott: "nf",
        titleId: "placeholder-1",
        title: "Dark",
        subtitle: "S1 · E3 · 28:14",
        isContinueWatching: true,
        isUpNext: false,
        progressPercent: 54,
        showProgress: true,
        isOffline: true,
        artworkFile: nil
      ),
      WatchlistWidgetItem(
        ott: "pv",
        titleId: "placeholder-2",
        title: "The Expanse",
        subtitle: "Up next · S2 · E1",
        isContinueWatching: true,
        isUpNext: true,
        progressPercent: 0,
        showProgress: false,
        isOffline: false,
        artworkFile: nil
      ),
      WatchlistWidgetItem(
        ott: "hs",
        titleId: "placeholder-3",
        title: "Shogun",
        subtitle: "Hotstar · 2024 · Series",
        isContinueWatching: false,
        isUpNext: false,
        progressPercent: 0,
        showProgress: false,
        isOffline: false,
        artworkFile: nil
      ),
    ]
  )
}

struct ContinueWatchingWidgetItem: Codable, Equatable {
  let ott: String
  let titleId: String
  let title: String
  let subtitle: String
  let metaLabel: String
  let ctaLabel: String
  let isUpNext: Bool
  let progressPercent: Int
  let showProgress: Bool
  let isOffline: Bool
  let artworkFile: String?
}

struct QuickBarWidgetState: Codable, Equatable {
  let hasContinueWatching: Bool
  let completedDownloadCount: Int

  var downloadBadgeLabel: String {
    if completedDownloadCount <= 0 { return "" }
    if completedDownloadCount > 9 { return "9+" }
    return "\(completedDownloadCount)"
  }
}

struct WatchlistWidgetItem: Codable, Equatable, Identifiable {
  let ott: String
  let titleId: String
  let title: String
  let subtitle: String
  let isContinueWatching: Bool
  let isUpNext: Bool
  let progressPercent: Int
  let showProgress: Bool
  let isOffline: Bool
  let artworkFile: String?

  var id: String { "\(ott):\(titleId)" }
}

// MARK: - App Group Storage & Artwork Loader

enum MirrorWidgetStore {
  private static let defaultAppGroupId = "group.com.netmirror.ios"
  private static let extensionBundleSuffix = ".MirrorWidgets"

  /// Resolves the shared App Group container for both standard Xcode signing and
  /// AltStore / SideStore sideload re-signing (via `ALTAppGroups` or a Team-ID-suffixed
  /// bundle identifier such as `com.netmirror.ios.TEAM.MirrorWidgets` or
  /// `com.netmirror.ios.MirrorWidgets.TEAM`).
  static func resolveAppGroupContainerURL() -> URL? {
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
      let mainBundleId: String
      if bundleId.hasSuffix(extensionBundleSuffix) {
        mainBundleId = String(bundleId.dropLast(extensionBundleSuffix.count))
      } else if bundleId.contains("\(extensionBundleSuffix).") {
        mainBundleId = bundleId.replacingOccurrences(of: "\(extensionBundleSuffix).", with: ".")
      } else if let lastDot = bundleId.lastIndex(of: ".") {
        mainBundleId = String(bundleId[..<lastDot])
      } else {
        mainBundleId = bundleId
      }
      if !mainBundleId.isEmpty {
        candidates.append("group.\(mainBundleId)")
      }
    }

    if let configured = Bundle.main.object(forInfoDictionaryKey: "MirrorAppGroupIdentifier") as? String {
      let trimmed = configured.trimmingCharacters(in: .whitespacesAndNewlines)
      if !trimmed.isEmpty && !trimmed.contains("$(") {
        candidates.append(trimmed)
      }
    }

    candidates.append(defaultAppGroupId)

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

  static func loadSnapshot() -> WidgetSnapshot {
    guard let container = resolveAppGroupContainerURL() else {
      return .empty
    }
    let snapshotURL = container
      .appendingPathComponent("MirrorWidgets", isDirectory: true)
      .appendingPathComponent("snapshot.json", isDirectory: false)
    guard let data = try? Data(contentsOf: snapshotURL) else {
      return .empty
    }
    return (try? JSONDecoder().decode(WidgetSnapshot.self, from: data)) ?? .empty
  }

  static func loadArtwork(fileName: String?) -> UIImage? {
    guard let rawName = fileName?.trimmingCharacters(in: .whitespacesAndNewlines),
          !rawName.isEmpty,
          !rawName.contains("/"),
          !rawName.contains("\\"),
          !rawName.contains(".."),
          let container = resolveAppGroupContainerURL() else {
      return nil
    }
    let artworkURL = container
      .appendingPathComponent("MirrorWidgets", isDirectory: true)
      .appendingPathComponent("artwork", isDirectory: true)
      .appendingPathComponent(rawName, isDirectory: false)
    return UIImage(contentsOfFile: artworkURL.path)
  }
}

// MARK: - Deep-Link URL Builders

enum MirrorWidgetLinks {
  private static let pathSegmentAllowed: CharacterSet = {
    var allowed = CharacterSet.urlPathAllowed
    allowed.remove(charactersIn: "/?#%")
    return allowed
  }()

  private static func encodeSegment(_ raw: String) -> String {
    raw.addingPercentEncoding(withAllowedCharacters: pathSegmentAllowed) ?? raw
  }

  static func tab(_ tab: String) -> URL {
    let clean = encodeSegment(tab.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())
    return URL(string: "mirror://tab/\(clean)") ?? URL(string: "mirror://tab/home")!
  }

  static func detail(ott: String, titleId: String) -> URL {
    let cleanOtt = encodeSegment(ott.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())
    let cleanId = encodeSegment(titleId.trimmingCharacters(in: .whitespacesAndNewlines))
    return URL(string: "mirror://detail/\(cleanOtt)/\(cleanId)") ?? tab("home")
  }

  static func resume(ott: String, titleId: String) -> URL {
    let cleanOtt = encodeSegment(ott.trimmingCharacters(in: .whitespacesAndNewlines).lowercased())
    let cleanId = encodeSegment(titleId.trimmingCharacters(in: .whitespacesAndNewlines))
    return URL(string: "mirror://resume/\(cleanOtt)/\(cleanId)") ?? tab("home")
  }

  static func resumeLatest() -> URL {
    URL(string: "mirror://resume-latest")!
  }
}

// MARK: - Mirror Dark Cinema Palette & OTT Tokens

enum MirrorTheme {
  static let background = Color(hex: 0x08080A)
  static let surface = Color(hex: 0x111115)
  static let surfaceElevated = Color(hex: 0x1A1A22)
  static let border = Color.white.opacity(0.10)
  static let inkPrimary = Color(hex: 0xF4F4F6)
  static let inkSecondary = Color(hex: 0x9B9BA8)
  static let amber = Color(hex: 0xE5A93B)

  static func ottColor(_ ott: String) -> Color {
    switch ott.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
    case "nf": return Color(hex: 0xE50914)
    case "pv": return Color(hex: 0x00A8E1)
    case "hs": return Color(hex: 0x1F80E0)
    default: return amber
    }
  }

  static func ottName(_ ott: String) -> String {
    switch ott.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
    case "nf": return "Netflix"
    case "pv": return "Prime Video"
    case "hs": return "Hotstar"
    default: return "Mirror"
    }
  }

  static func ottShortCode(_ ott: String) -> String {
    switch ott.trimmingCharacters(in: .whitespacesAndNewlines).lowercased() {
    case "nf": return "NF"
    case "pv": return "PV"
    case "hs": return "HS"
    default: return "MR"
    }
  }
}

extension Color {
  init(hex: UInt32, alpha: Double = 1.0) {
    let r = Double((hex >> 16) & 0xFF) / 255.0
    let g = Double((hex >> 8) & 0xFF) / 255.0
    let b = Double(hex & 0xFF) / 255.0
    self.init(.sRGB, red: r, green: g, blue: b, opacity: alpha)
  }
}

// MARK: - iOS 15+ / iOS 16+ / iOS 17+ / iOS 18+ Widget Compatibility Helpers

struct MirrorRenderingModeReader<Content: View>: View {
  let content: (Bool) -> Content

  init(@ViewBuilder content: @escaping (_ isAccented: Bool) -> Content) {
    self.content = content
  }

  var body: some View {
    if #available(iOS 16.0, *) {
      MirrorRenderingModeReaderIOS16(content: content)
    } else {
      content(false)
    }
  }
}

@available(iOS 16.0, *)
private struct MirrorRenderingModeReaderIOS16<Content: View>: View {
  @Environment(\.widgetRenderingMode) private var renderingMode
  let content: (Bool) -> Content

  var body: some View {
    content(renderingMode == .accented)
  }
}

extension Image {
  @ViewBuilder
  func mirrorAccentedDesaturated() -> some View {
    #if compiler(>=6.0)
    if #available(iOS 18.0, *) {
      self.widgetAccentedRenderingMode(.desaturated)
    } else {
      self
    }
    #else
    self
    #endif
  }
}

extension View {
  @ViewBuilder
  func mirrorWidgetBackground<Background: View>(
    @ViewBuilder _ background: () -> Background
  ) -> some View {
    if #available(iOS 17.0, *) {
      self.containerBackground(for: .widget) {
        background()
      }
    } else {
      self.background(background())
    }
  }

  /// Applies outer widget padding on iOS 15–16 while relying on iOS 17+'s native widget
  /// container margins so content is never double-inset.
  @ViewBuilder
  func mirrorWidgetPadding(_ length: CGFloat) -> some View {
    if #available(iOS 17.0, *) {
      self
    } else {
      self.padding(length)
    }
  }
}

// MARK: - Shared Reusable Subviews

struct MirrorProgressBar: View {
  let percent: Int

  var body: some View {
    GeometryReader { proxy in
      let clamped = max(0.0, min(1.0, Double(percent) / 100.0))
      ZStack(alignment: .leading) {
        Capsule()
          .fill(Color.white.opacity(0.16))
        Capsule()
          .fill(MirrorTheme.amber)
          .frame(width: max(4, proxy.size.width * clamped))
      }
    }
    .frame(height: 3)
  }
}

struct MirrorOttPill: View {
  let ott: String
  var compact: Bool = false

  var body: some View {
    HStack(spacing: 4) {
      Circle()
        .fill(MirrorTheme.ottColor(ott))
        .frame(width: 6, height: 6)
      Text(compact ? MirrorTheme.ottShortCode(ott) : MirrorTheme.ottName(ott))
        .font(.system(size: compact ? 9.5 : 10, weight: .semibold))
        .foregroundColor(MirrorTheme.inkPrimary.opacity(0.92))
        .lineLimit(1)
    }
    .padding(.horizontal, 6)
    .padding(.vertical, 3)
    .background(MirrorTheme.background.opacity(0.72))
    .overlay(
      Capsule()
        .stroke(Color.white.opacity(0.12), lineWidth: 0.5)
    )
    .clipShape(Capsule())
    .accessibilityLabel(MirrorTheme.ottName(ott))
  }
}

struct MirrorOfflineBadge: View {
  var iconOnly: Bool = false

  var body: some View {
    HStack(spacing: 3) {
      Image(systemName: "arrow.down.circle.fill")
        .font(.system(size: iconOnly ? 10 : 9, weight: .semibold))
      if !iconOnly {
        Text("Offline")
          .font(.system(size: 9, weight: .semibold))
          .lineLimit(1)
      }
    }
    .foregroundColor(MirrorTheme.inkPrimary)
    .padding(.horizontal, iconOnly ? 5 : 6)
    .padding(.vertical, 3)
    .background(MirrorTheme.surfaceElevated.opacity(0.88))
    .overlay(
      Capsule()
        .stroke(Color.white.opacity(0.14), lineWidth: 0.5)
    )
    .clipShape(Capsule())
    .accessibilityLabel("Available offline")
  }
}
