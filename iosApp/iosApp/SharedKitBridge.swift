import Foundation
import SharedKit

/// Kotlin shared の SharedBridge への薄い窓口。JSON 境界をここに隔離する。
enum SharedDomain {

    static func expand(_ req: ExpandRequest) -> ExpandResult? {
        guard let json = Bridge.encode(req) else { return nil }
        let out = SharedBridge.shared.expand(requestJson: json)
        guard var result = Bridge.decode(ExpandResult.self, out) else { return nil }
        for i in result.instances.indices {
            result.instances[i].title = displayTitle(result.instances[i].title, kind: result.instances[i].kind)
        }
        return result
    }

    /// WHY: shared は題の無い鳴動の題を空で返す。埋めないと画面と通知の題が空になる (#292)
    static func displayTitle(_ title: String, kind: String) -> String {
        guard title.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { return title }
        switch kind {
        case "EVENT": return String(localized: "default-title-UNTITLED_EVENT")
        case "TIMER": return String(localized: "default-title-TIMER")
        default: return String(localized: "default-title-ALARM")
        }
    }

    /// 予定ごとの鳴る時刻と出どころ (#482)。入力は展開と同じ。shared は失敗の時に空文字を返すので nil になる
    static func ringTimes(_ req: ExpandRequest) -> RingTimesResult? {
        guard let json = Bridge.encode(req) else { return nil }
        let out = SharedBridge.shared.ringTimes(requestJson: json)
        return Bridge.decode(RingTimesResult.self, out)
    }

    /// 予定の一覧の絞り込み (#303)。shared は失敗の時に空文字を返すので nil になる
    static func eventFilters(_ req: FilterRequest) -> FilterResult? {
        guard let json = Bridge.encode(req) else { return nil }
        let out = SharedBridge.shared.eventFilters(requestJson: json)
        return Bridge.decode(FilterResult.self, out)
    }

    /// shared RingStatus.Kind の名前 ("READY" など)
    static func ringStatusKind(missingPermissions: Int, recentMissed: Int, hasNextAlarm: Bool, allMuted: Bool) -> String {
        // NOTE: iOS は端末のアラームの音量を読めないので alarmMuted は false のまま渡す
        RingStatus.shared.summarize(missingPermissions: Int32(clamping: missingPermissions), recentMissed: Int32(clamping: recentMissed),
                                    hasNextAlarm: hasNextAlarm, alarmMuted: false, allMuted: allMuted).kind.name
    }

    static func plan(_ req: PlanRequest) -> PlanResult? {
        guard let json = Bridge.encode(req) else { return nil }
        let out = SharedBridge.shared.plan(requestJson: json)
        return Bridge.decode(PlanResult.self, out)
    }

    /// NOTE: 予定の時刻が動いた時の指定の引き継ぎ (#283)。shared は失敗の時に空文字を返すので nil になる
    static func carryOverrides(_ req: CarryRequest) -> CarryResult? {
        guard let json = Bridge.encode(req) else { return nil }
        let out = SharedBridge.shared.carryOverrides(requestJson: json)
        return Bridge.decode(CarryResult.self, out)
    }

    /// 診断の記録の共有の文字 (#287)。shared は失敗の時に空文字を返すので nil になる
    static func diagnosticReport(_ input: DiagnosticReportInput) -> String? {
        guard let json = Bridge.encode(input) else { return nil }
        let out = SharedBridge.shared.diagnosticReport(requestJson: json)
        return out.isEmpty ? nil : out
    }

    static func weatherDescription(_ code: Int) -> String {
        let kind = WeatherApi.companion.kindOf(code: Int32(code))
        return NSLocalizedString("weather-\(kind.name)", comment: "天気の種類の名前")
    }

    static func geocodeCandidates(_ query: String) -> [String] {
        WeatherApi.companion.geocodeCandidates(query: query)
    }
}

/// 止めた後の確認と鳴り直し (#483) の数と窓。Android と同じ shared の StopConfirmRule を読む。
/// SharedKit の型はこのファイルの外に出さない (基本の型だけでやり取りする)
enum StopConfirmRuleBridge {
    /// 確認されない時に鳴り直すまでの分数
    static var reringMinutes: Int { Int(StopConfirmRule.shared.RERING_MINUTES) }
    /// 1つの鳴動の鎖で鳴り直す回数の上限
    static var maxRerings: Int { Int(StopConfirmRule.shared.MAX_RERINGS) }

    /// スヌーズの子 (`id:snz1` など) を外した、鳴動の鎖の元の id
    static func rootOf(_ id: String) -> String {
        StopConfirmRule.shared.rootOf(id: id)
    }

    static func shouldArm(enabled: Bool, muteAll: Bool, isEventAlarm: Bool, minutesBefore: Int,
                          eventStartMillis: Int64, nowMillis: Int64, reringsSoFar: Int) -> Bool {
        StopConfirmRule.shared.shouldArm(
            enabled: enabled,
            muteAll: muteAll,
            isEventAlarm: isEventAlarm,
            minutesBefore: Int32(clamping: minutesBefore),
            eventStartMillis: eventStartMillis,
            nowMillis: nowMillis,
            reringsSoFar: Int32(clamping: reringsSoFar)
        )
    }

    /// 鳴り直しの時刻
    static func reringAt(_ nowMillis: Int64) -> Int64 {
        StopConfirmRule.shared.reringAt(nowMillis: nowMillis)
    }

    /// 開始までの残りの分数 (切り上げ)。0 はもう始まっている
    static func minutesUntilStart(_ eventStartMillis: Int64, nowMillis: Int64) -> Int {
        Int(StopConfirmRule.shared.minutesUntilStart(eventStartMillis: eventStartMillis, nowMillis: nowMillis))
    }
}

/// 設定の見本の時刻。SharedKit の型はこのファイルの外に出さない
enum SettingsPreviewBridge {
    static var sampleEventMinute: Int { Int(SettingsPreview.shared.SAMPLE_EVENT_MINUTE) }
    static var sampleGoogleReminderMinutes: Int { Int(SettingsPreview.shared.SAMPLE_GOOGLE_REMINDER_MINUTES) }

    /// 日をまたぐ時は前の日の時刻
    static func ringMinute(_ eventMinuteOfDay: Int, minutesBefore: Int) -> Int {
        Int(SettingsPreview.shared.ringMinute(eventMinuteOfDay: Int32(clamping: eventMinuteOfDay), minutesBefore: Int32(clamping: minutesBefore)))
    }
}

/// 鳴動画面で選べるスヌーズの決まり (#217)。SharedKit の型はこのファイルの外に出さない
enum SnoozePresetRuleBridge {
    static var all: [Int] { swift(SnoozePresetChoices.shared.all) }
    static var defaults: [Int] { swift(SnoozePresetChoices.shared.defaults) }
    static var maxOnRingingScreen: Int { Int(SnoozePresetChoices.shared.MAX_ON_RINGING_SCREEN) }

    static func canAdd(_ current: [Int]) -> Bool {
        SnoozePresetChoices.shared.canAdd(current: kotlin(current))
    }

    static func isOverLimit(_ current: [Int]) -> Bool {
        SnoozePresetChoices.shared.isOverLimit(current: kotlin(current))
    }

    static func toggled(_ current: [Int], _ minutes: Int) -> [Int] {
        swift(SnoozePresetChoices.shared.toggled(current: kotlin(current), minutes: Int32(clamping: minutes)))
    }

    static func onRingingScreen(_ saved: [Int]) -> [Int] {
        swift(SnoozePresetChoices.shared.onRingingScreen(saved: kotlin(saved)))
    }

    private static func kotlin(_ list: [Int]) -> [KotlinInt] { list.map { KotlinInt(int: Int32(clamping: $0)) } }
    private static func swift(_ list: [KotlinInt]) -> [Int] { list.map { Int(truncating: $0) } }
}
