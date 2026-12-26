import WidgetKit
import SwiftUI

/// 「次のアラーム」ウィジェット。App Group 経由でアプリが書いた next_alarm.json を読む。
struct NextAlarmEntry: TimelineEntry {
    let date: Date
    let title: String
    let triggerAtMillis: Int64
    /// 最後に予定を取り込んだ時刻 (#262)。0 = 分からない
    var importedAtMillis: Int64 = 0
    var hasAlarm: Bool { triggerAtMillis > 0 }
}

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
        guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.calendaralarm.ios"),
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

struct WidgetView: View {
    let entry: NextAlarmEntry
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Image(systemName: "bell.fill").font(.system(size: 12))
                    .foregroundStyle(Color(red: 0.42, green: 0.36, blue: 0.90))
                Text("次のアラーム").font(.system(size: 11, weight: .medium)).foregroundStyle(.secondary)
            }
            if entry.hasAlarm {
                Text(Date(timeIntervalSince1970: TimeInterval(entry.triggerAtMillis) / 1000), format: .dateTime.month().day().hour().minute())
                    .font(.system(size: 16, weight: .light))
                Text(entry.title).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1)
            } else {
                Text("なし").font(.system(size: 14)).foregroundStyle(.secondary)
            }
            if entry.importedAtMillis > 0 {
                Text("取り込み \(Date(timeIntervalSince1970: TimeInterval(entry.importedAtMillis) / 1000), format: .dateTime.month(.defaultDigits).day().hour().minute())")
                    .font(.system(size: 10)).foregroundStyle(.tertiary).lineLimit(1).minimumScaleFactor(0.8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .containerBackground(.fill.tertiary, for: .widget)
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
