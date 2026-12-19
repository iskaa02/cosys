import SwiftUI
import WidgetKit


struct PhoneProvider: TimelineProvider {
    func placeholder(in context: Context) -> PhoneEntry { PhoneEntry(date: .now, snap: .sample) }
    func getSnapshot(in context: Context, completion: @escaping (PhoneEntry) -> Void) {
        completion(PhoneEntry(date: .now, snap: context.isPreview ? (PhoneSnapshot.load() ?? .sample) : PhoneSnapshot.load()))
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<PhoneEntry>) -> Void) {
        // The app reloads timelines when something changes; this is only a safety net.
        completion(Timeline(entries: [PhoneEntry(date: .now, snap: PhoneSnapshot.load())], policy: .after(.now + 15 * 60)))
    }
}

@main
struct CosysWidgets: WidgetBundle {
    var body: some Widget { PhoneWidget() }
}

struct PhoneWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "PhoneStatus", provider: PhoneProvider()) { entry in
            PhoneWidgetFamilyView(entry: entry)
                .containerBackground(.fill.tertiary, for: .widget)
        }
        .configurationDisplayName("Phone")
        .description("Your phone's battery, signal and hotspot.")
        .supportedFamilies([.systemSmall, .systemMedium])
    }
}

#Preview(as: .systemSmall) { PhoneWidget() } timeline: { PhoneEntry(date: .now, snap: .sample) }
#Preview(as: .systemMedium) { PhoneWidget() } timeline: { PhoneEntry(date: .now, snap: .sample) }

private struct PhoneWidgetFamilyView: View {
    @Environment(\.widgetFamily) private var family
    let entry: PhoneEntry
    var body: some View { PhoneWidgetView(family: family, entry: entry) }
}
