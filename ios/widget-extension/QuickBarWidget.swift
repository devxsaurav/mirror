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
    if context.isPreview {
      completion(placeholder(in: context))
      return
    }
    let snapshot = MirrorWidgetStore.loadSnapshot()
    completion(QuickBarEntry(date: Date(), state: snapshot.quickBar))
  }

  func getTimeline(in context: Context, completion: @escaping (Timeline<QuickBarEntry>) -> Void) {
    let snapshot = MirrorWidgetStore.loadSnapshot()
    let entry = QuickBarEntry(date: Date(), state: snapshot.quickBar)
    let nextRefresh = Calendar.current.date(byAdding: .hour, value: 1, to: Date())
      ?? Date().addingTimeInterval(3600)
    completion(Timeline(entries: [entry], policy: .after(nextRefresh)))
  }
}

struct QuickBarWidgetView: View {
  let entry: QuickBarEntry

  var body: some View {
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

      HStack(spacing: 8) {
        quickTile(
          destination: MirrorWidgetLinks.tab("search"),
          icon: "magnifyingglass",
          label: "Search",
          highlighted: false,
          badge: nil
        )

        quickTile(
          destination: entry.state.hasContinueWatching
            ? MirrorWidgetLinks.resumeLatest()
            : MirrorWidgetLinks.tab("home"),
          icon: "play.fill",
          label: "Resume",
          highlighted: entry.state.hasContinueWatching,
          badge: nil
        )

        quickTile(
          destination: MirrorWidgetLinks.tab("downloads"),
          icon: "arrow.down.circle.fill",
          label: "Downloads",
          highlighted: false,
          badge: entry.state.completedDownloadCount > 0 ? entry.state.downloadBadgeLabel : nil
        )

        quickTile(
          destination: MirrorWidgetLinks.tab("home"),
          icon: "house.fill",
          label: "Home",
          highlighted: false,
          badge: nil
        )
      }
    }
    .padding(14)
    .frame(maxWidth: .infinity, maxHeight: .infinity)
    .mirrorWidgetBackground {
      MirrorTheme.background
    }
    .widgetURL(MirrorWidgetLinks.tab("home"))
  }

  private func quickTile(
    destination: URL,
    icon: String,
    label: String,
    highlighted: Bool,
    badge: String?
  ) -> some View {
    Link(destination: destination) {
      ZStack(alignment: .topTrailing) {
        VStack(spacing: 6) {
          Image(systemName: icon)
            .font(.system(size: 17, weight: .semibold))
            .foregroundColor(highlighted ? MirrorTheme.background : MirrorTheme.inkPrimary)
          Text(label)
            .font(.system(size: 10, weight: .semibold))
            .foregroundColor(highlighted ? MirrorTheme.background : MirrorTheme.inkSecondary)
            .lineLimit(1)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .padding(.vertical, 10)
        .background(highlighted ? MirrorTheme.amber : MirrorTheme.surface)
        .overlay(
          RoundedRectangle(cornerRadius: 12, style: .continuous)
            .stroke(highlighted ? MirrorTheme.amber.opacity(0.6) : MirrorTheme.border, lineWidth: 1)
        )
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))

        if let badge = badge, !badge.isEmpty {
          Text(badge)
            .font(.system(size: 9, weight: .bold))
            .foregroundColor(MirrorTheme.background)
            .padding(.horizontal, 5)
            .padding(.vertical, 2)
            .background(MirrorTheme.amber)
            .clipShape(Capsule())
            .padding(5)
        }
      }
    }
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
    .mirrorContentMarginsDisabled()
  }
}
