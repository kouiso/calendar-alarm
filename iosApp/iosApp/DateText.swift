import Foundation

enum DateKind {
    case time, timePadded, monthDay, monthDayWeekday, shortDateWeekday, dayWeekday, shortDate, ringDate, hour
}

/// 画面に出す日付と時刻の書式。端末の地域と12/24時間の設定に従う (#294)。決まりは Android の `DateTimeText` と同じ
enum DateText {
    static func is24Hour(locale: Locale = .current) -> Bool {
        (DateFormatter.dateFormat(fromTemplate: "j", options: 0, locale: locale) ?? "").contains { $0 == "H" || $0 == "k" }
    }

    /// 書式の文字を返す。日本語の24時間表記は、地域に従わせる前の書式を変えない
    static func pattern(_ kind: DateKind, locale: Locale, is24Hour: Bool) -> String {
        func best(_ template: String) -> String {
            DateFormatter.dateFormat(fromTemplate: template, options: 0, locale: locale) ?? template
        }
        if locale.language.languageCode == .japanese {
            switch kind {
            case .time: return is24Hour ? "H:mm" : best("hmm")
            case .timePadded: return is24Hour ? "HH:mm" : best("hmm")
            case .monthDay: return "M月d日"
            case .monthDayWeekday: return "M月d日 (E)"
            case .shortDateWeekday: return "M/d (E)"
            case .dayWeekday: return "d(E)"
            case .shortDate: return "M/d"
            case .ringDate: return "M/d(E)"
            case .hour: return is24Hour ? "H時" : best("h")
            }
        }
        switch kind {
        case .time, .timePadded: return best(is24Hour ? "Hmm" : "hmm")
        case .monthDay: return best("MMMd")
        case .monthDayWeekday: return best("MMMEd")
        case .shortDateWeekday, .ringDate: return best("MdE")
        case .dayWeekday: return best("dE")
        case .shortDate: return best("Md")
        case .hour: return best(is24Hour ? "H" : "h")
        }
    }

    /// 保存する値や外から来た値を読み書きする、決まった形の日付
    static func fixed(_ pattern: String, timeZone: TimeZone = .current) -> DateFormatter {
        let f = DateFormatter()
        // WHY: 端末の暦が和暦だと年が元号の年になり、12時間表示だと HH:mm を読めない
        f.locale = Locale(identifier: "en_US_POSIX")
        // WHY: 暦にも時間帯を持たせる。暦だけ端末の時間帯のままだと、この暦で足し引きした時に日がずれる
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        f.calendar = calendar
        f.timeZone = timeZone
        f.dateFormat = pattern
        return f
    }

    static func string(_ kind: DateKind, _ date: Date, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        let f = DateFormatter()
        f.locale = locale
        // NOTE: 端末の暦が和暦やイスラム暦でも、月日は Android と同じ西暦で出す
        f.calendar = Calendar(identifier: .gregorian)
        f.timeZone = timeZone
        f.dateFormat = pattern(kind, locale: locale, is24Hour: is24Hour(locale: locale))
        // WHY: 数字の書体 Outfit に U+202F が無く、別の書体の幅で大きく空く。字のある U+00A0 に替えると、間がそろい行も分かれない
        return f.string(from: date).replacingOccurrences(of: "\u{202f}", with: "\u{00a0}")
    }

    static func string(_ kind: DateKind, millis: Int64, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        string(kind, Date(timeIntervalSince1970: TimeInterval(millis) / 1000), locale: locale, timeZone: timeZone)
    }

    static func dateTime(_ dateKind: DateKind, millis: Int64, time: DateKind = .timePadded,
                         locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        "\(string(dateKind, millis: millis, locale: locale, timeZone: timeZone)) \(string(time, millis: millis, locale: locale, timeZone: timeZone))"
    }

    /// いつの事かを短く書く。今日の事なら時刻だけにする
    static func stamp(millis: Int64, nowMillis: Int64, locale: Locale = .current, timeZone: TimeZone = .current) -> String {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let (date, now) = (Date(timeIntervalSince1970: TimeInterval(millis) / 1000), Date(timeIntervalSince1970: TimeInterval(nowMillis) / 1000))
        return calendar.isDate(date, inSameDayAs: now)
            ? string(.time, date, locale: locale, timeZone: timeZone)
            : dateTime(.shortDate, millis: millis, time: .time, locale: locale, timeZone: timeZone)
    }

    /// 0時からの分を時刻にする。日をまたいだ分は 0:00〜23:59 に収める
    static func clock(minuteOfDay: Int, _ kind: DateKind = .time, locale: Locale = .current) -> String {
        let minute = ((minuteOfDay % 1440) + 1440) % 1440
        // WHY: 端末の時間帯の今日で書くと、夏時間に切り替わる日に無い時刻 (2:30 など) が1時間ずれる
        return string(kind, Date(timeIntervalSince1970: TimeInterval(minute * 60)), locale: locale, timeZone: .gmt)
    }
}
