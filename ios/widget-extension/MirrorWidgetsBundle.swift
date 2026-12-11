import SwiftUI
import WidgetKit

@main
struct MirrorWidgetsBundle: WidgetBundle {
  var body: some Widget {
    ContinueWatchingWidget()
    QuickBarWidget()
    WatchlistWidget()
  }
}
