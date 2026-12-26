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

struct WidgetView: View {
    let entry: NextAlarmEntry
    // NOTE: 試験はアプリの中で動く。ウィジェットの訳は別の入れ物にあるので、試験の時だけ渡す
    var bundle: Bundle = .main
    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 6) {
                Image(systemName: "bell.fill").font(.system(size: 12))
                    .foregroundStyle(Color(red: 0.42, green: 0.36, blue: 0.90))
                Text("次のアラーム", bundle: bundle).font(.system(size: 11, weight: .medium)).foregroundStyle(.secondary)
            }
            if entry.hasAlarm {
                Text(Date(timeIntervalSince1970: TimeInterval(entry.triggerAtMillis) / 1000), format: .dateTime.month().day().hour().minute())
                    .font(.system(size: 16, weight: .light))
                Text(entry.title).font(.system(size: 12)).foregroundStyle(.secondary).lineLimit(1)
            } else {
                Text("なし", bundle: bundle).font(.system(size: 14)).foregroundStyle(.secondary)
            }
            if entry.importedAtMillis > 0 {
                Text("取り込み \(Date(timeIntervalSince1970: TimeInterval(entry.importedAtMillis) / 1000), format: .dateTime.month(.defaultDigits).day().hour().minute())", bundle: bundle)
                    .font(.system(size: 10)).foregroundStyle(.secondary).lineLimit(1).minimumScaleFactor(0.8)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .containerBackground(.fill.tertiary, for: .widget)
    }
}
