import SwiftUI

/// shared の `DiagnosticReport.Input` と同じ形 (#287)
struct DiagnosticReportInput: Codable {
    struct Check: Codable, Equatable { var key, state: String }
    struct Setting: Codable { var key, value: String }
    struct Scheduled: Codable {
        var id: String
        var triggerAtMillis: Int64
        var kind: String
        var minutesBefore: Int
        var delivery: String
        var eventStartMillis: Int64?
    }
    struct LogEntry: Codable {
        var atMillis: Int64
        var action, detail: String
        var instanceId: String?
        var triggerAtMillis: Int64?
        var title: String?
    }

    var platform = "ios"
    var appVersion, osVersion, deviceModel, locale, zoneId: String
    var generatedAtMillis: Int64
    var muteAll: Bool
    var ringStatus: String
    var nextAlarmAtMillis: Int64?
    var checks: [Check]
    var log: [LogEntry]
    var knownTitles: [String]
    var settings: [Setting]
    var scheduled: [Scheduled]
    var lastSyncAtMillis: Int64?
    var lastSyncVia: String?
}

/// 鳴動の記録・許可の状態・版・端末の型を1つの文字にまとめる (#287)。Android の DiagnosticShare と同じ材料を集める。
/// 予定の題は shared が必ず伏せる
@MainActor
enum DiagnosticShare {
    static func collect(state: Store.Persisted, items: [DiagnosisItem], ringStatus: RingStatusSummary, usesRealAlarms: Bool,
                        nowMillis: Int64) -> DiagnosticReportInput {
        let audit = mergedLog(state)
        let pending = state.scheduled.values.filter { $0.state == .pending }.map { $0.instance }
        let lastSync = audit.first { $0.type == "RESYNC" }
        let info = Bundle.main.infoDictionary
        return DiagnosticReportInput(
            appVersion: "\(info?["CFBundleShortVersionString"] ?? "?") (\(info?["CFBundleVersion"] ?? "?"))",
            osVersion: "iOS \(UIDevice.current.systemVersion)",
            deviceModel: deviceModel(),
            locale: Locale.current.identifier,
            zoneId: TimeZone.current.identifier,
            generatedAtMillis: nowMillis,
            muteAll: state.muteAll,
            ringStatus: ringStatus.kind.rawValue,
            nextAlarmAtMillis: state.nextBooked(after: nowMillis)?.triggerAtMillis,
            checks: items.map { .init(key: $0.id, state: "\($0.state)".uppercased()) },
            log: audit.map {
                .init(atMillis: $0.atMillis, action: $0.type, detail: $0.detail, instanceId: $0.instanceId,
                      triggerAtMillis: $0.triggerAtMillis, title: $0.title)
            },
            knownTitles: knownTitles(state),
            settings: settings(state, usesRealAlarms: usesRealAlarms),
            scheduled: pending.map {
                .init(id: $0.id, triggerAtMillis: $0.triggerAtMillis, kind: $0.kind, minutesBefore: $0.minutesBefore,
                      delivery: $0.delivery, eventStartMillis: $0.eventStartMillis)
            },
            lastSyncAtMillis: lastSync?.atMillis,
            lastSyncVia: lastSync?.detail.components(separatedBy: ":").first)
    }

    /// 件数で消える監査ログと、7日残る鳴動の記録を、同じ行を重ねずに新しい順に並べる
    static func mergedLog(_ state: Store.Persisted) -> [AuditEntry] {
        let ids = Set(state.audit.map(\.id))
        let titled = state.ringHistory.compactMap { row in row.title.map { (row.id, $0) } }
        let titles = Dictionary(titled, uniquingKeysWith: { first, _ in first })
        // WHY: 前の版の監査ログには題の欄が無い。題が分からないと、時刻のような形で終わる題の後ろが伏せられずに残る
        let audit = state.audit.map { row -> AuditEntry in
            var row = row
            row.title = row.title ?? titles[row.id]
            return row
        }
        return (audit + state.ringHistory.filter { !ids.contains($0.id) })
            .sorted { ($0.atMillis, $0.id) > ($1.atMillis, $1.id) }
    }

    /// NOTE: iOS は記録の本文に予定の題を書くので、直近に読んだ予定の題まで伏せる
    static func knownTitles(_ state: Store.Persisted) -> [String] {
        let titles = state.scheduled.values.map { $0.instance.title } + state.standaloneAlarms.map(\.label) + state.lastEvents.map(\.title)
        return Set(titles).filter { !$0.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }.sorted()
    }

    /// 鳴り方を決める設定の写し。同じ意味の物は Android と同じ鍵にする
    private static func settings(_ s: Store.Persisted, usesRealAlarms: Bool) -> [DiagnosticReportInput.Setting] {
        [
            ("rings_with", usesRealAlarms ? "alarmkit" : "notification"),
            ("follow_calendar_reminders", "\(s.followCalendarReminders)"),
            ("default_minutes_before", "\(s.defaultMinutesBefore)"),
            ("import_event_reminders", "\(s.importEventReminders)"),
            ("extra_reminder_offsets", s.extraReminderOffsets.isEmpty ? "none" : s.extraReminderOffsets.map(String.init).joined(separator: ",")),
            ("default_start_action", s.defaultStartAction),
            ("default_reminder_action", s.defaultReminderAction),
            ("default_snooze_minutes", "\(s.defaultSnoozeMinutes)"),
            ("confirm_after_stop", "\(s.confirmAfterStop)"),
            ("mute_all", "\(s.muteAll)"),
            ("custom_sound", "\(s.alarmSoundFile != nil)"),
        ].map { .init(key: $0.0, value: $0.1) }
    }

    /// 機種の型 (例 iPhone16,2)
    private static func deviceModel() -> String {
        var info = utsname()
        uname(&info)
        return withUnsafeBytes(of: &info.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }
}

/// 送る文字の全文を見せ、「共有する」で OS の共有の画面を開く
struct DiagnosticShareSheet: View {
    /// nil = 文字を作れなかった
    let report: String?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Group {
                if let report {
                    ScrollView {
                        Text(report)
                            .font(.caption.monospaced())
                            .textSelection(.enabled)
                            .frame(maxWidth: .infinity, alignment: .leading)
                            .padding(16)
                    }
                    .safeAreaInset(edge: .bottom) {
                        ShareLink(item: report) {
                            Text("共有する").font(NightTheme.font(16, weight: .semibold)).frame(maxWidth: .infinity).padding(.vertical, 6)
                        }
                        .buttonStyle(.borderedProminent)
                        .padding(16)
                        .background(.bar)
                    }
                } else {
                    Text("記録をまとめられませんでした").font(NightTheme.font(14)).foregroundStyle(.secondary)
                }
            }
            .navigationTitle("記録を共有")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar { ToolbarItem(placement: .topBarTrailing) { Button("閉じる") { dismiss() } } }
        }
    }
}
