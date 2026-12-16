import SwiftUI
import UIKit
import WidgetKit

struct ContinueWatchingEntry: TimelineEntry {
  let date: Date
  let item: ContinueWatchingWidgetItem?
  let artwork: UIImage?
}

struct ContinueWatchingProvider: TimelineProvider {
  func placeholder(in context: Context) -> ContinueWatchingEntry {
    ContinueWatchingEntry(
      date: Date(),
      item: WidgetSnapshot.placeholder.continueWatching,
      artwork: nil
    )
  }

  func getSnapshot(in context: Context, completion: @escaping (ContinueWatchingEntry) -> Void) {
    let (snapshot, container) = MirrorWidgetStore.loadSnapshotWithContainer()
    if let item = snapshot.continueWatching {
      let art = MirrorWidgetStore.loadArtwork(fileName: item.artworkFile, from: container)
      completion(ContinueWatchingEntry(date: Date(), item: item, artwork: art))
      return
    }
    if context.isPreview {
      completion(placeholder(in: context))
      return
    }
    completion(ContinueWatchingEntry(date: Date(), item: nil, artwork: nil))
  }

  func getTimeline(in context: Context, completion: @escaping (Timeline<ContinueWatchingEntry>) -> Void) {
    let (snapshot, container) = MirrorWidgetStore.loadSnapshotWithContainer()
    let item = snapshot.continueWatching
    let art = MirrorWidgetStore.loadArtwork(fileName: item?.artworkFile, from: container)
    let entry = ContinueWatchingEntry(date: Date(), item: item, artwork: art)
    // App-driven widget: avoid burning WidgetKit's daily budget with 30-minute no-op polls.
    // Wait for `WidgetCenter.shared.reloadAllTimelines()` when uninitialized, and keep a gentle
    // 4-hour safety-net refresh once populated.
    let policy: TimelineReloadPolicy
    if snapshot.updatedAt > 0 {
      let nextRefresh = Calendar.current.date(byAdding: .hour, value: 4, to: Date())
        ?? Date().addingTimeInterval(14_400)
      policy = .after(nextRefresh)
    } else {
      policy = .never
    }
    completion(Timeline(entries: [entry], policy: policy))
  }
}

struct ContinueWatchingWidgetView: View {
  @Environment(\.widgetFamily) private var family
  let entry: ContinueWatchingEntry

  var body: some View {
    Group {
      if let item = entry.item {
        populatedView(item: item)
          .mirrorWidgetBackground {
            ZStack {
              backdropLayer
              // Dark cinema scrim for guaranteed text legibility over any artwork
              LinearGradient(
                gradient: Gradient(stops: [
                  .init(color: MirrorTheme.background.opacity(0.28), location: 0.0),
                  .init(color: MirrorTheme.background.opacity(0.62), location: 0.45),
                  .init(color: MirrorTheme.background.opacity(0.95), location: 1.0),
                ]),
                startPoint: .top,
                endPoint: .bottom
              )
            }
          }
      } else {
        emptyView
          .mirrorWidgetBackground {
            MirrorTheme.surface
          }
      }
    }
  }

  @ViewBuilder
  private func populatedView(item: ContinueWatchingWidgetItem) -> some View {
    let tapURL = family == .systemSmall
      ? MirrorWidgetLinks.resume(ott: item.ott, titleId: item.titleId)
      : MirrorWidgetLinks.detail(ott: item.ott, titleId: item.titleId)

    MirrorRenderingModeReader { isAccented in
      VStack(alignment: .leading, spacing: 0) {
        // Top metadata badges
        HStack(spacing: 6) {
          MirrorOttPill(ott: item.ott, compact: family == .systemSmall)
          if item.isOffline {
            MirrorOfflineBadge(iconOnly: family == .systemSmall)
          }
          Spacer(minLength: 4)
          if family == .systemMedium && !item.metaLabel.isEmpty {
            Text(item.metaLabel)
              .font(.system(size: 10, weight: .medium).monospacedDigit())
              .foregroundColor(MirrorTheme.inkPrimary.opacity(0.92))
              .lineLimit(1)
              .padding(.horizontal, 7)
              .padding(.vertical, 3)
              .background(MirrorTheme.background.opacity(0.72))
              .overlay(
                Capsule()
                  .stroke(Color.white.opacity(0.12), lineWidth: 0.5)
              )
              .clipShape(Capsule())
          }
        }

        Spacer(minLength: 8)

        if item.isUpNext {
          Text("UP NEXT")
            .font(.system(size: 9, weight: .bold))
            .tracking(0.8)
            .foregroundColor(isAccented ? MirrorTheme.inkPrimary : MirrorTheme.background)
            .padding(.horizontal, 6)
            .padding(.vertical, 2)
            .background(isAccented ? Color.white.opacity(0.14) : MirrorTheme.amber)
            .overlay(
              Capsule()
                .stroke(isAccented ? MirrorTheme.inkPrimary.opacity(0.55) : Color.clear, lineWidth: 0.75)
            )
            .clipShape(Capsule())
            .padding(.bottom, 4)
        }

        if family == .systemMedium {
          HStack(alignment: .bottom, spacing: 10) {
            VStack(alignment: .leading, spacing: 3) {
              Text(item.title)
                .font(.system(size: 15, weight: .bold))
                .foregroundColor(MirrorTheme.inkPrimary)
                .lineLimit(1)
              Text(item.subtitle)
                .font(.system(size: 11, weight: .medium))
                .foregroundColor(item.isUpNext ? MirrorTheme.amber : MirrorTheme.inkSecondary)
                .lineLimit(1)
            }
            Spacer(minLength: 6)
            Link(destination: MirrorWidgetLinks.resume(ott: item.ott, titleId: item.titleId)) {
              HStack(spacing: 5) {
                Image(systemName: "play.fill")
                  .font(.system(size: 10, weight: .bold))
                Text(item.ctaLabel)
                  .font(.system(size: 11, weight: .bold))
                  .lineLimit(1)
              }
              .foregroundColor(isAccented ? MirrorTheme.inkPrimary : MirrorTheme.background)
              .padding(.horizontal, 12)
              .frame(minHeight: 32)
              .background(isAccented ? Color.white.opacity(0.16) : MirrorTheme.amber)
              .overlay(
                Capsule()
                  .stroke(isAccented ? MirrorTheme.inkPrimary.opacity(0.6) : Color.clear, lineWidth: 0.75)
              )
              .clipShape(Capsule())
              .contentShape(Capsule())
              .fixedSize(horizontal: true, vertical: false)
            }
            .accessibilityLabel("\(item.ctaLabel) \(item.title)")
          }
        } else {
          VStack(alignment: .leading, spacing: 3) {
            Text(item.title)
              .font(.system(size: 14, weight: .bold))
              .foregroundColor(MirrorTheme.inkPrimary)
              .lineLimit(2)
            Text(item.subtitle)
              .font(.system(size: 10, weight: .medium))
              .foregroundColor(item.isUpNext ? MirrorTheme.amber : MirrorTheme.inkSecondary)
              .lineLimit(1)
          }
        }

        if item.showProgress {
          MirrorProgressBar(percent: item.progressPercent)
            .padding(.top, 7)
        }
      }
      .mirrorWidgetPadding(family == .systemSmall ? 12 : 14)
      .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    }
    .widgetURL(tapURL)
  }

  @ViewBuilder
  private var backdropLayer: some View {
    if let artwork = entry.artwork {
      GeometryReader { proxy in
        Image(uiImage: artwork)
          .resizable()
          .mirrorAccentedDesaturated()
          .aspectRatio(contentMode: .fill)
          .frame(width: proxy.size.width, height: proxy.size.height)
          .clipped()
      }
    } else {
      LinearGradient(
        gradient: Gradient(colors: [
          MirrorTheme.surfaceElevated,
          MirrorTheme.surface,
          MirrorTheme.background,
        ]),
        startPoint: .topLeading,
        endPoint: .bottomTrailing
      )
    }
  }

  private var emptyView: some View {
    VStack(alignment: .leading, spacing: 8) {
      HStack {
        Image(systemName: "play.circle.fill")
          .font(.system(size: 18, weight: .semibold))
          .foregroundColor(MirrorTheme.amber)
        Spacer()
        Text("MIRROR")
          .font(.system(size: 9, weight: .bold))
          .tracking(1.2)
          .foregroundColor(MirrorTheme.inkSecondary)
      }
      Spacer(minLength: 4)
      Text("Nothing in progress")
        .font(.system(size: 14, weight: .semibold))
        .foregroundColor(MirrorTheme.inkPrimary)
        .lineLimit(2)
      Text("Open Mirror to start watching")
        .font(.system(size: 11, weight: .regular))
        .foregroundColor(MirrorTheme.inkSecondary)
        .lineLimit(2)
    }
    .mirrorWidgetPadding(14)
    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .leading)
    .widgetURL(MirrorWidgetLinks.tab("home"))
  }
}

struct ContinueWatchingWidget: Widget {
  let kind = "MirrorContinueWatchingWidget"

  var body: some WidgetConfiguration {
    StaticConfiguration(kind: kind, provider: ContinueWatchingProvider()) { entry in
      ContinueWatchingWidgetView(entry: entry)
    }
    .configurationDisplayName("Continue Watching")
    .description("Resume your latest movie or jump into the next episode.")
    .supportedFamilies([.systemSmall, .systemMedium])
  }
}
