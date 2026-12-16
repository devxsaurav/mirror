import SwiftUI
import WidgetKit

struct QuickBarEntry: TimelineEntry {
  let date: Date
  let state: QuickBarWidgetState
}

struct QuickBarProvider: TimelineProvider {
  func placeholder(in context: Context) -> QuickBarEntry {
    QuickBarEntry(date: Date(), state: WidgetSnapshot.placeholder.quickBar)
  }

  func getSnapshot(in context: Context, completion: @escaping (QuickBarEntry) -> Void) {
    let snapshot = MirrorWidgetStore.loadSnapshot()
    if snapshot.updatedAt > 0 {
      completion(QuickBarEntry(date: Date(), state: snapshot.quickBar))
      return
    }
    if context.isPreview {
      completion(placeholder(in: context))
      return
    }
    completion(QuickBarEntry(date: Date(), state: snapshot.quickBar))
  }

  func getTimeline(in context: Context, completion: @escaping (Timeline<QuickBarEntry>) -> Void) {
    let snapshot = MirrorWidgetStore.loadSnapshot()
    let entry = QuickBarEntry(date: Date(), state: snapshot.quickBar)
    let policy: TimelineReloadPolicy
    if snapshot.updatedAt > 0 {
      let nextRefresh = Calendar.current.date(byAdding: .hour, value: 6, to: Date())
        ?? Date().addingTimeInterval(21_600)
      policy = .after(nextRefresh)
    } else {
      policy = .never
    }
    completion(Timeline(entries: [entry], policy: policy))
  }
}

struct QuickBarWidgetView: View {
  let entry: QuickBarEntry

  var body: some View {
    MirrorRenderingModeReader { isAccented in
      VStack(alignment: .leading, spacing: 10) {
        HStack {
          HStack(spacing: 5) {
            Circle()
              .fill(MirrorTheme.amber)
              .frame(width: 6, height: 6)
            Text("MIRROR")
              .font(.system(size: 10, weight: .bold))
              .tracking(1.3)
              .foregroundColor(MirrorTheme.inkPrimary.opacity(0.9))
          }
          Spacer()
          Text("Quick Launch")
            .font(.system(size: 10, weight: .medium))
            .foregroundColor(MirrorTheme.inkSecondary)
        }

        HStack(spacing: 6) {
          quickTile(
            destination: MirrorWidgetLinks.tab("search"),
            icon: "magnifyingglass",
            label: "Search",
            accessibilityLabel: "Search",
            highlighted: false,
            isAccented: isAccented,
            badge: nil
          )

          quickTile(
            destination: entry.state.hasContinueWatching
              ? MirrorWidgetLinks.resumeLatest()
              : MirrorWidgetLinks.tab("home"),
            icon: "play.fill",
            label: "Resume",
            accessibilityLabel: entry.state.hasContinueWatching ? "Resume watching" : "Resume, open Home",
            highlighted: entry.state.hasContinueWatching,
            isAccented: isAccented,
            badge: nil
          )

          quickTile(
            destination: MirrorWidgetLinks.tab("downloads"),
            icon: "arrow.down.circle.fill",
            label: "Downloads",
            accessibilityLabel: entry.state.completedDownloadCount > 0
              ? "Downloads, \(entry.state.completedDownloadCount) available offline"
              : "Downloads",
            highlighted: false,
            isAccented: isAccented,
            badge: entry.state.completedDownloadCount > 0 ? entry.state.downloadBadgeLabel : nil
          )

          quickTile(
            destination: MirrorWidgetLinks.tab("home"),
            icon: "house.fill",
            label: "Home",
            accessibilityLabel: "Home",
            highlighted: false,
            isAccented: isAccented,
            badge: nil
          )
        }
      }
      .mirrorWidgetPadding(14)
      .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
    .mirrorWidgetBackground {
      MirrorTheme.background
    }
    .widgetURL(MirrorWidgetLinks.tab("home"))
  }

  private func quickTile(
    destination: URL,
    icon: String,
    label: String,
    accessibilityLabel: String,
    highlighted: Bool,
    isAccented: Bool,
    badge: String?
  ) -> some View {
    let iconColor: Color = highlighted
      ? (isAccented ? MirrorTheme.inkPrimary : MirrorTheme.background)
      : MirrorTheme.inkPrimary
    let labelColor: Color = highlighted
      ? (isAccented ? MirrorTheme.inkPrimary : MirrorTheme.background)
      : MirrorTheme.inkSecondary
    let fillColor: Color = highlighted
      ? (isAccented ? Color.white.opacity(0.14) : MirrorTheme.amber)
      : MirrorTheme.surface
    let borderColor: Color = highlighted
      ? (isAccented ? MirrorTheme.inkPrimary.opacity(0.55) : MirrorTheme.amber.opacity(0.6))
      : MirrorTheme.border

    return Link(destination: destination) {
      ZStack(alignment: .topTrailing) {
        VStack(spacing: 5) {
          Image(systemName: icon)
            .font(.system(size: 16, weight: .semibold))
            .foregroundColor(iconColor)
          Text(label)
            .font(.system(size: 10, weight: .semibold))
            .foregroundColor(labelColor)
            .lineLimit(1)
            .minimumScaleFactor(0.78)
            .padding(.horizontal, 3)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(.vertical, 8)
        .background(fillColor)
        .overlay(
          RoundedRectangle(cornerRadius: 12, style: .continuous)
            .stroke(borderColor, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))

        if let badge = badge, !badge.isEmpty {
          Text(badge)
            .font(.system(size: 8.5, weight: .bold).monospacedDigit())
            .foregroundColor(isAccented ? MirrorTheme.inkPrimary : MirrorTheme.background)
            .padding(.horizontal, 4.5)
            .padding(.vertical, 1.5)
            .background(isAccented ? Color.white.opacity(0.18) : MirrorTheme.amber)
            .overlay(
              Capsule()
                .stroke(isAccented ? MirrorTheme.inkPrimary.opacity(0.55) : Color.clear, lineWidth: 0.75)
            )
            .clipShape(Capsule())
            .padding(4)
        }
      }
    }
    .accessibilityLabel(accessibilityLabel)
  }
}

struct QuickBarWidget: Widget {
  let kind = "MirrorQuickBarWidget"

  var body: some WidgetConfiguration {
    StaticConfiguration(kind: kind, provider: QuickBarProvider()) { entry in
      QuickBarWidgetView(entry: entry)
    }
    .configurationDisplayName("Quick Bar")
    .description("Jump straight to Search, Resume, Downloads, or Home.")
    .supportedFamilies([.systemMedium])
  }
}
