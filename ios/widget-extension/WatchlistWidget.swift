import SwiftUI
import UIKit
import WidgetKit

struct WatchlistEntry: TimelineEntry {
  let date: Date
  let items: [WatchlistWidgetItem]
  let artworks: [String: UIImage]
}

struct WatchlistProvider: TimelineProvider {
  func placeholder(in context: Context) -> WatchlistEntry {
    WatchlistEntry(
      date: Date(),
      items: WidgetSnapshot.placeholder.watchlist,
      artworks: [:]
    )
  }

  func getSnapshot(in context: Context, completion: @escaping (WatchlistEntry) -> Void) {
    let loaded = loadEntry(for: context.family)
    if !loaded.entry.items.isEmpty {
      completion(loaded.entry)
      return
    }
    if context.isPreview {
      completion(placeholder(in: context))
      return
    }
    completion(loaded.entry)
  }

  func getTimeline(in context: Context, completion: @escaping (Timeline<WatchlistEntry>) -> Void) {
    let loaded = loadEntry(for: context.family)
    let policy: TimelineReloadPolicy
    if loaded.updatedAt > 0 {
      let nextRefresh = Calendar.current.date(byAdding: .hour, value: 4, to: Date())
        ?? Date().addingTimeInterval(14_400)
      policy = .after(nextRefresh)
    } else {
      policy = .never
    }
    completion(Timeline(entries: [loaded.entry], policy: policy))
  }

  private func loadEntry(for family: WidgetFamily) -> (entry: WatchlistEntry, updatedAt: Int64) {
    let (snapshot, container) = MirrorWidgetStore.loadSnapshotWithContainer()
    let maxArtworkCount = family == .systemLarge ? 4 : 2
    var images: [String: UIImage] = [:]
    for item in snapshot.watchlist.prefix(maxArtworkCount) {
      if let file = item.artworkFile,
         images[file] == nil,
         let img = MirrorWidgetStore.loadArtwork(fileName: file, from: container) {
        images[file] = img
      }
    }
    let entry = WatchlistEntry(date: Date(), items: snapshot.watchlist, artworks: images)
    return (entry, snapshot.updatedAt)
  }
}

struct WatchlistWidgetView: View {
  @Environment(\.widgetFamily) private var family
  let entry: WatchlistEntry

  private var maxRows: Int {
    family == .systemLarge ? 4 : 2
  }

  var body: some View {
    MirrorRenderingModeReader { isAccented in
      VStack(alignment: .leading, spacing: family == .systemLarge ? 6 : 5) {
        header

        if entry.items.isEmpty {
          emptyState
        } else {
          VStack(spacing: family == .systemLarge ? 6 : 5) {
            ForEach(Array(entry.items.prefix(maxRows))) { item in
              watchlistRow(item, isAccented: isAccented)
            }
          }
          Spacer(minLength: 0)
        }
      }
      .mirrorWidgetPadding(14)
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
    }
    .mirrorWidgetBackground {
      MirrorTheme.background
    }
    .widgetURL(MirrorWidgetLinks.tab("home"))
  }

  private var header: some View {
    Link(destination: MirrorWidgetLinks.tab("home")) {
      HStack(spacing: 6) {
        Text("Up Next & Watchlist")
          .font(.system(size: 12, weight: .bold))
          .foregroundColor(MirrorTheme.inkPrimary)
          .lineLimit(1)
        Spacer()
        if !entry.items.isEmpty {
          Text("\(entry.items.count)")
            .font(.system(size: 10, weight: .bold).monospacedDigit())
            .foregroundColor(MirrorTheme.inkSecondary)
            .padding(.horizontal, 7)
            .padding(.vertical, 2)
            .background(MirrorTheme.surfaceElevated)
            .clipShape(Capsule())
        }
      }
    }
  }

  private func watchlistRow(_ item: WatchlistWidgetItem, isAccented: Bool) -> some View {
    let destination = item.isContinueWatching
      ? MirrorWidgetLinks.resume(ott: item.ott, titleId: item.titleId)
      : MirrorWidgetLinks.detail(ott: item.ott, titleId: item.titleId)

    let thumbWidth: CGFloat = family == .systemLarge ? 68 : 60
    let thumbHeight: CGFloat = family == .systemLarge ? 38 : 34
    let offlineSuffix = item.isOffline ? ", available offline" : ""
    let rowAccessibilityLabel = "\(MirrorTheme.ottName(item.ott)), \(item.title), \(item.subtitle)\(offlineSuffix)"

    return Link(destination: destination) {
      HStack(spacing: 8) {
        // 16:9 landscape thumbnail
        ZStack {
          if let file = item.artworkFile, let image = entry.artworks[file] {
            Image(uiImage: image)
              .resizable()
              .mirrorAccentedDesaturated()
              .aspectRatio(contentMode: .fill)
              .frame(width: thumbWidth, height: thumbHeight)
              .clipped()
          } else {
            LinearGradient(
              gradient: Gradient(colors: [MirrorTheme.surfaceElevated, MirrorTheme.surface]),
              startPoint: .topLeading,
              endPoint: .bottomTrailing
            )
            .overlay(
              Image(systemName: item.isContinueWatching ? "play.fill" : "film")
                .font(.system(size: 12, weight: .semibold))
                .foregroundColor(MirrorTheme.inkSecondary.opacity(0.65))
            )
          }
        }
        .frame(width: thumbWidth, height: thumbHeight)
        .clipShape(RoundedRectangle(cornerRadius: 7, style: .continuous))
        .overlay(
          RoundedRectangle(cornerRadius: 7, style: .continuous)
            .stroke(Color.white.opacity(0.08), lineWidth: 0.5)
        )

        VStack(alignment: .leading, spacing: 2) {
          HStack(spacing: 5) {
            Circle()
              .fill(MirrorTheme.ottColor(item.ott))
              .frame(width: 6, height: 6)
            Text(item.title)
              .font(.system(size: 12, weight: .semibold))
              .foregroundColor(MirrorTheme.inkPrimary)
              .lineLimit(1)
            Spacer(minLength: 4)
            if item.isOffline {
              Image(systemName: "arrow.down.circle.fill")
                .font(.system(size: 10, weight: .semibold))
                .foregroundColor(MirrorTheme.amber)
            }
          }

          HStack(spacing: 5) {
            if item.isUpNext {
              Text("UP NEXT")
                .font(.system(size: 8, weight: .bold))
                .foregroundColor(isAccented ? MirrorTheme.inkPrimary : MirrorTheme.background)
                .padding(.horizontal, 5)
                .padding(.vertical, 1.5)
                .background(isAccented ? Color.white.opacity(0.14) : MirrorTheme.amber)
                .overlay(
                  Capsule()
                    .stroke(isAccented ? MirrorTheme.inkPrimary.opacity(0.55) : Color.clear, lineWidth: 0.75)
                )
                .clipShape(Capsule())
            }
            Text(item.subtitle)
              .font(.system(size: 10, weight: .regular))
              .foregroundColor(item.isUpNext ? MirrorTheme.amber : MirrorTheme.inkSecondary)
              .lineLimit(1)
          }

          if item.showProgress {
            MirrorProgressBar(percent: item.progressPercent)
              .padding(.top, 1)
          }
        }
      }
      .padding(.horizontal, 7)
      .padding(.vertical, 4)
      .background(MirrorTheme.surface)
      .overlay(
        RoundedRectangle(cornerRadius: 10, style: .continuous)
          .stroke(MirrorTheme.border, lineWidth: 0.75)
      )
      .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
    }
    .accessibilityLabel(rowAccessibilityLabel)
  }

  private var emptyState: some View {
    VStack(spacing: 6) {
      Spacer()
      Image(systemName: "bookmark.fill")
        .font(.system(size: 20, weight: .medium))
        .foregroundColor(MirrorTheme.amber.opacity(0.85))
      Text("Your queue is empty")
        .font(.system(size: 13, weight: .semibold))
        .foregroundColor(MirrorTheme.inkPrimary)
      Text("Add titles to Watchlist or start watching in Mirror")
        .font(.system(size: 11, weight: .regular))
        .foregroundColor(MirrorTheme.inkSecondary)
        .multilineTextAlignment(.center)
      Spacer()
    }
    .frame(maxWidth: .infinity, maxHeight: .infinity)
  }
}

struct WatchlistWidget: Widget {
  let kind = "MirrorWatchlistWidget"

  var body: some WidgetConfiguration {
    StaticConfiguration(kind: kind, provider: WatchlistProvider()) { entry in
      WatchlistWidgetView(entry: entry)
    }
    .configurationDisplayName("Up Next & Watchlist")
    .description("Track your active shows and bookmarked movies from your Home Screen.")
    .supportedFamilies([.systemMedium, .systemLarge])
  }
}
