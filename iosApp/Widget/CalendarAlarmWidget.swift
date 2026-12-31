import WidgetKit
import SwiftUI

struct Provider: TimelineProvider {
    func placeholder(in context: Context) -> NextAlarmEntry {
        NextAlarmEntry(date: .now, title: String(localized: "アラーム"), triggerAtMillis: Int64(Date().timeIntervalSince1970 * 1000))
    }
    func getSnapshot(in context: Context, completion: @escaping (NextAlarmEntry) -> Void) {
        completion(load())
    }
    func getTimeline(in context: Context, completion: @escaping (Timeline<NextAlarmEntry>) -> Void) {
        let entry = load()
        let next = entry.hasAlarm
            ? Date(timeIntervalSince1970: TimeInterval(entry.triggerAtMillis) / 1000).addingTimeInterval(60)
            : Date().addingTimeInterval(3600)
        completion(Timeline(entries: [entry], policy: .after(next)))
    }

    private func load() -> NextAlarmEntry {
        guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.calendar-alarm.app"),
              let data = try? Data(contentsOf: container.appendingPathComponent("next_alarm.json")),
              let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return NextAlarmEntry(date: .now, title: String(localized: "次のアラームなし"), triggerAtMillis: 0)
        }
        let importedAtMillis = (obj["importedAtMillis"] as? NSNumber)?.int64Value ?? 0
        guard let num = obj["triggerAtMillis"] as? NSNumber, let title = obj["title"] as? String else {
            return NextAlarmEntry(date: .now, title: String(localized: "次のアラームなし"), triggerAtMillis: 0, importedAtMillis: importedAtMillis)
        }
        return NextAlarmEntry(date: .now, title: title, triggerAtMillis: num.int64Value, importedAtMillis: importedAtMillis)
    }
}

@main
struct CalendarAlarmWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "CalendarAlarmWidget", provider: Provider()) { entry in
            WidgetView(entry: entry)
        }
        .configurationDisplayName("次のアラーム")
        .description("次に鳴るアラームを表示")
        .supportedFamilies([.systemSmall])
    }
}
