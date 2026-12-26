import Foundation

/// 設定のカレンダーの欄を、アカウントごとに分ける
enum AccountGrouping {
    /// アカウント名の順、同じアカウントは主カレンダーを先に (Android の `AccountRules.groupByAccount` と同じ並び)。
    /// キー (accountKey) は EventKit の識別子で名前順にならないので、表示名で並べ、同名の時だけキーで決める
    static func groups(_ calendars: [CalendarSource]) -> [(key: String, calendars: [CalendarSource])] {
        let byAccount: [(key: String, calendars: [CalendarSource])] = Dictionary(grouping: calendars, by: \.accountKey)
            .map { (key: $0.key, calendars: $0.value.sorted { ($0.isPrimary ? 0 : 1, $0.name) < ($1.isPrimary ? 0 : 1, $1.name) }) }
        return byAccount.sorted { a, b in
            let an = a.calendars.first?.accountName ?? "", bn = b.calendars.first?.accountName ?? ""
            return (an.isEmpty ? 1 : 0, an.lowercased(), a.key) < (bn.isEmpty ? 1 : 0, bn.lowercased(), b.key)
        }
    }

    /// 見出しに出す、カレンダーの数と、そのうちスイッチが入っている数
    static func ringCount(_ calendars: [CalendarSource], enabled: (String) -> Bool) -> (total: Int, ringing: Int) {
        (total: calendars.count, ringing: calendars.filter { enabled($0.id) }.count)
    }
}

// NOTE: @SceneStorage は集合を持てないので、畳んだアカウントのキーを1つずつ改行で終えて並べ、1つの文字列にする。
// 名前の無い端末のカレンダーはキーが空なので、「空のキー1つ」と「何も畳んでいない」をこの改行で分ける
extension AccountGrouping {
    /// 畳んだアカウントのキー。空の文字列は「全部開く」
    static func collapsed(_ raw: String) -> Set<String> {
        var keys = raw.components(separatedBy: "\n")
        if keys.last == "" { keys.removeLast() }
        return Set(keys)
    }

    /// account の開閉を反転した後の文字列。同じ集合なら同じ文字列になる
    static func toggled(_ raw: String, account: String) -> String {
        collapsed(raw).symmetricDifference([account]).sorted().map { $0 + "\n" }.joined()
    }
}
