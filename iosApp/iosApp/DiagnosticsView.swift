import SwiftUI
import UserNotifications

// MARK: - 鳴らなかった時の自己診断 (#104)
// Android のトラブルシューティング画面に相当する。iOS には電池最適化が無いので、
// 許可・集中モード/サイレント・バックグラウンド更新・予約の状態を見せて、直す先へ案内する。

enum DiagnosisState: Equatable {
    /// 満たしている
    case ok
    /// 直さないと鳴らない・知らせが届かない
    case ng
    /// 鳴りはするが知っておくとよいこと
    case info
}

enum DiagnosisFix: Equatable {
    case permission(AppPermission)
    case openSettings
}

struct DiagnosisItem: Identifiable, Equatable {
    let id: String
    let state: DiagnosisState
    let title: String
    let detail: String
    let fix: DiagnosisFix?
}

/// 画面から切り離した診断の材料。OS から読んだ値をここへ集めてから判定する
struct DiagnosisInput {
    var calendar: PermissionState
    var alarm: PermissionState
    var notify: PermissionState
    /// AlarmKit (iOS 26+) で鳴らしているか。false なら通知で鳴らしている
    var usesRealAlarms: Bool
    /// 通知の「即時通知」(集中モードを越える) が有効か。読めなければ nil
    var timeSensitiveEnabled: Bool?
    /// 通知のサウンドが有効か。iOS 26 未満は通知の音で鳴らすので、オフだと無音になる。読めなければ nil
    var notificationSoundEnabled: Bool?
    var backgroundRefreshAvailable: Bool
    var lowPowerMode: Bool
    var nextAlarm: AlarmInstanceDTO?
    /// 時刻は先だが OS に予約できておらず、次の resync で入れ直しを待っている行の件数
    var unreservedCount: Int = 0
    var capacityWaitCount: Int = 0
    var reservedThroughMillis: Int64? = nil
    var nearerIsWaiting: Bool = false
    var lastFired: AuditEntry?
    /// 直近24時間で、届いたか確かめられなかった通知の件数 (通知で鳴らす iOS だけ)
    var unconfirmedCount: Int = 0
    /// 設定の一番下に出る記録の件数
    var auditCount: Int
    /// 残っている記録の中の予約失敗と、直近24時間の見逃し (7日残る予約の行で数える) の件数
    var recentFailures: Int
    /// 書き残し無しで「起動し続けた + 予約だけ消えた」を停止とみなした累計 (#136)
    var offAppBootDismissed: Int = 0
    /// 最後まで走った裏の取り込みのうち、最後の回の時刻
    var lastBackgroundRunMillis: Int64? = nil
    var backgroundRunsLastDay: Int = 0
    var nowMillis: Int64
}

enum DiagnosisPlan {
    static func hm(_ millis: Int64) -> String { DateText.dateTime(.shortDate, millis: millis) }

    /// 通知で鳴らす iOS で、予約から消えたが届いた証拠の無い通知の記録の種類
    static let unconfirmedType = "FIRED_UNCONFIRMED"

    /// 失敗とみなす監査ログの種類
    static let failureTypes: Set<String> = ["SCHEDULE_ERR", "RESYNC_FAIL", "MISSED"]

    /// 見逃しは設定・予定画面と同じ数え方 (鳴動の記録 ringHistory を鳴動時刻で数える) で数える。
    /// 予約の行は単発アラームをオンに戻すと消えるので、行から数えると画面ごとに件数がずれる。
    /// 予約の失敗は監査ログに残っている範囲で数える (画面の文言もそう書く)
    static func recentFailures(_ audit: [AuditEntry], ringHistory: [AuditEntry], nowMillis: Int64) -> Int {
        let since = nowMillis - 24 * 60 * 60 * 1000
        let missed = RingHistory.recentMissedCount(ringHistory, nowMillis: nowMillis)
        let errors = audit.filter { $0.atMillis >= since && failureTypes.contains($0.type) && $0.type != "MISSED" }.count
        return missed + errors
    }

    static func lastFired(_ audit: [AuditEntry]) -> AuditEntry? {
        // 後から差し込んだ記録や旧版の記録もあるので、並び順ではなく時刻で一番新しいものを取る。
        // NOTIFY は「通知のみ」の予定の通知でアラームではないので入れない
        audit.filter { $0.type == "FIRED" }.max { $0.atMillis < $1.atMillis }
    }

    static func unconfirmedCount(_ audit: [AuditEntry], nowMillis: Int64) -> Int {
        let since = nowMillis - 24 * 60 * 60 * 1000
        return audit.filter { $0.type == unconfirmedType && $0.atMillis >= since }.count
    }

    /// OS に予約できた (予約 id がある) 未来の行と、AlarmKit でスヌーズを数えている行から次のアラームを選ぶ。
    /// スヌーズの予約に失敗した行は入れ直し待ちで残るが、そのままでは鳴らないので入れない。
    /// AlarmKit のスヌーズは同じ予約が数え終わって鳴り直すので、記録は .snoozed のまま子の行を作らない。
    /// 鳴り直す時刻は OS から取れないため、スヌーズした記録の時刻 + スヌーズ分で出す
    static func nextAlarm(_ scheduled: [ScheduledRecord], audit: [AuditEntry] = [],
                          countdownIds: Set<String> = [], nowMillis: Int64) -> AlarmInstanceDTO? {
        var candidates = scheduled
            .filter { $0.isBooked(after: nowMillis) }
            .map { $0.instance }
        for rec in scheduled where rec.state == .snoozed && countdownIds.contains(rec.instance.id) {
            let snoozedAt = audit
                .filter { $0.type == "SNOOZE" && $0.detail.hasPrefix(rec.instance.id + " ") }
                .map { $0.atMillis }.max()
            var inst = rec.instance
            // 記録が古くて消えていても、スヌーズ分より後になることはない
            inst.triggerAtMillis = (snoozedAt ?? nowMillis) + Int64(inst.snoozeMinutes) * 60_000
            inst.title += String(localized: "（スヌーズ中）")
            candidates.append(inst)
        }
        return candidates.min { $0.triggerAtMillis < $1.triggerAtMillis }
    }

    static func unreservedCount(_ scheduled: [ScheduledRecord], nowMillis: Int64) -> Int {
        scheduled.filter { $0.state == .pending && $0.alarmKitId == nil && $0.instance.triggerAtMillis > nowMillis }.count
    }

    static func capacityDetail(reservedThroughMillis: Int64?, zone: TimeZone = .current, locale: Locale = .current) -> String {
        // NOTE: 枠が空いても、次の再同期までは予約されない。必ず走るのはアプリを開いた時なので、それだけを伝える
        guard let through = reservedThroughMillis else {
            return String(localized: "近いものから先に予約しています。アプリを開くと予約を更新します。")
        }
        let at = DateText.dateTime(.monthDay, millis: through, time: .time, locale: locale, timeZone: zone)
        return String(localized: "\(at) の分まで予約済みです。アプリを開くと予約を更新します。")
    }

    /// NOTE: 途中で打ち切られた回 (finished = false) は、予定を取り込めたとは言えないので数えない
    /// 時計を戻すと、前の回の時刻の方が大きくなる。記録は古い順なので並びで選ぶ
    static func lastBackgroundRun(_ runs: [BackgroundRun]) -> Int64? {
        runs.last { $0.finished }?.atMillis
    }

    static func backgroundRunCount(_ runs: [BackgroundRun], nowMillis: Int64) -> Int {
        let since = nowMillis - 24 * 60 * 60 * 1000
        return runs.filter { $0.finished && $0.atMillis >= since }.count
    }

    static func backgroundDetail(_ i: DiagnosisInput) -> String {
        guard i.backgroundRefreshAvailable else { return String(localized: "予定を変えた後は、一度アプリを開くとアラームが入り直します。") }
        guard let last = i.lastBackgroundRunMillis else {
            return String(localized: "アプリを開いていなくても、予定の変更を定期的に取り込みます。裏で取り込んだ記録はまだありません。iOS が裏の取り込みを走らせない間は、アプリを開くまで新しい予定は入りません。")
        }
        return String(localized: "アプリを開いていなくても、予定の変更を定期的に取り込みます。最後に裏で取り込んだのは \(hm(last))（直近24時間で \(i.backgroundRunsLastDay) 回）。iOS が裏の取り込みを走らせない間は、アプリを開くまで新しい予定は入りません。")
    }

    static func items(_ i: DiagnosisInput) -> [DiagnosisItem] {
        var out: [DiagnosisItem] = []
        out.append(DiagnosisItem(
            id: "calendar", state: i.calendar == .granted ? .ok : .ng,
            title: i.calendar == .granted ? String(localized: "カレンダーを読めます") : String(localized: "カレンダーを読めません"),
            detail: String(localized: "予定を読めないと、予定の前のアラームが入りません。"),
            fix: i.calendar == .granted ? nil : .permission(.calendar)))
        out.append(DiagnosisItem(
            id: "alarm", state: i.alarm == .granted ? .ok : .ng,
            title: i.alarm == .granted ? String(localized: "アラームを鳴らせます") : String(localized: "アラームが許可されていません"),
            detail: i.usesRealAlarms
                ? String(localized: "iPhone のアラーム機能 (AlarmKit) で鳴らします。")
                : String(localized: "この iOS では通知で鳴らします。通知の許可がアラームの許可になります。"),
            fix: i.alarm == .granted ? nil : .permission(.alarm)))
        if !i.usesRealAlarms && i.alarm == .granted && i.notificationSoundEnabled == false {
            // 通知は許可されていても、サウンドを切られていると通知で鳴らすアラームは無音になる
            out.append(DiagnosisItem(
                id: "sound", state: .ng,
                title: String(localized: "通知のサウンドがオフです"),
                detail: String(localized: "この iOS では通知の音で鳴らします。設定でこのアプリのサウンドをオンにしてください。"),
                fix: .openSettings))
        }
        out.append(DiagnosisItem(
            id: "notify", state: i.notify == .granted ? .ok : .ng,
            title: i.notify == .granted ? String(localized: "見逃しを知らせられます") : String(localized: "通知が許可されていません"),
            detail: String(localized: "鳴らせなかったアラームを後から知らせるのに使います。"),
            fix: i.notify == .granted ? nil : .permission(.notify)))
        out.append(focusItem(i))
        if !i.usesRealAlarms {
            // サイレントスイッチの状態を読む公開 API は無いので、注意だけ出す
            out.append(DiagnosisItem(
                id: "silent", state: .info,
                title: String(localized: "サイレントスイッチがオンだと音が出ません"),
                detail: String(localized: "この iOS では通知で鳴らすためです。iOS 26 以降はアラーム機能で鳴り、スイッチに関係なく鳴ります。"),
                fix: nil))
        }
        out.append(DiagnosisItem(
            id: "background", state: i.backgroundRefreshAvailable ? .ok : .info,
            title: i.backgroundRefreshAvailable ? String(localized: "裏で予定の変更を取り込めます") : String(localized: "Appのバックグラウンド更新がオフです"),
            detail: backgroundDetail(i),
            fix: i.backgroundRefreshAvailable ? nil : .openSettings))
        if i.lowPowerMode {
            out.append(DiagnosisItem(
                id: "lowpower", state: .info,
                title: String(localized: "低電力モードがオンです"),
                detail: String(localized: "裏での予定の取り込みが止まります。入っているアラームはそのまま鳴ります。"),
                fix: nil))
        }
        if i.unreservedCount > 0 {
            out.append(DiagnosisItem(
                id: "unreserved", state: .ng,
                title: String(localized: "予約できていないアラームが\(i.unreservedCount)件あります"),
                detail: String(localized: "このままでは鳴りません。上の許可を直してアプリを開き直すと、入れ直します。"),
                fix: nil))
        }
        // NOTE: 許可が無い間は予約済みの分も鳴らないので、許可の項目だけを出す
        if i.capacityWaitCount > 0 && i.alarm == .granted {
            out.append(i.nearerIsWaiting
                ? DiagnosisItem(
                    id: "capacity", state: .ng,
                    title: String(localized: "近いアラームが予約できていません"),
                    detail: String(localized: "先の日のアラームで予約の枠が埋まっています。使わないアラームをオフにすると、空いた分だけ近いものから予約します。"),
                    fix: nil)
                : DiagnosisItem(
                    id: "capacity", state: .info,
                    title: String(localized: "予約待ちのアラームが\(i.capacityWaitCount)件あります"),
                    detail: capacityDetail(reservedThroughMillis: i.reservedThroughMillis),
                    fix: nil))
        }
        if let next = i.nextAlarm {
            out.append(DiagnosisItem(
                id: "next", state: .ok,
                title: String(localized: "次のアラーム \(hm(next.triggerAtMillis))"),
                detail: next.title, fix: nil))
        } else {
            out.append(DiagnosisItem(
                id: "next", state: .info,
                title: String(localized: "予約中のアラームはありません"),
                detail: String(localized: "カレンダーの「鳴らす」設定と、予定の種類の設定を確かめてください。"),
                fix: nil))
        }
        out.append(DiagnosisItem(
            id: "last", state: .info,
            // 通知で鳴らす iOS で分かるのは通知が届いたことまで (集中モードやサイレントで音が出ない場合がある)
            title: i.lastFired.map {
                i.usesRealAlarms ? String(localized: "最後に鳴ったのは \(hm($0.atMillis))") : String(localized: "最後にアラームの通知が届いたのは \(hm($0.atMillis))")
            } ?? (i.usesRealAlarms ? String(localized: "まだ鳴った記録がありません") : String(localized: "まだアラームの通知が届いた記録がありません")),
            detail: i.lastFired?.detail ?? String(localized: "下の「10秒後に鳴動テスト」で、鳴るか確かめられます。"),
            fix: nil))
        if !i.usesRealAlarms && i.unconfirmedCount > 0 {
            out.append(DiagnosisItem(
                id: "unconfirmed", state: .info,
                title: String(localized: "届いたか分からない通知が\(i.unconfirmedCount)件あります"),
                detail: String(localized: "通知センターから消された時や、その時刻に通知がオフだった時はこうなります。鳴らなかった覚えがあれば、通知の設定を確かめてください。"),
                fix: nil))
        }
        out.append(DiagnosisItem(
            id: "failures", state: i.recentFailures == 0 ? .ok : .ng,
            title: i.recentFailures == 0 ? String(localized: "直近の記録に予約の失敗・見逃しはありません") : String(localized: "直近の記録に予約の失敗・見逃しが\(i.recentFailures)件"),
            detail: i.recentFailures == 0 ? String(localized: "記録は設定の一番下（直近 \(i.auditCount) 件）で見られます。") : String(localized: "上の許可を直してから、設定の一番下の記録で内容を確かめてください。"),
            fix: nil))
        // via=boot の累計 (#136)。0の時は出さない。増え続けるなら OS が予約を捨てている疑いがある
        if i.offAppBootDismissed > 0 {
            out.append(DiagnosisItem(
                id: "boot_dismiss", state: .info,
                title: String(localized: "アプリの外で止めた扱いにした回数: \(i.offAppBootDismissed)"),
                detail: String(localized: "OS の予約だけが消えていた行を「止めた」と数えた累計です。鳴らなかった覚えがあるのにここが増えていたら、記録の「DISMISS_OFFAPP」を確かめてください。"),
                fix: nil))
        }
        return out
    }

    private static func focusItem(_ i: DiagnosisInput) -> DiagnosisItem {
        if i.usesRealAlarms {
            return DiagnosisItem(
                id: "focus", state: .ok,
                title: String(localized: "集中モード中も鳴ります"),
                detail: String(localized: "アラーム機能 (AlarmKit) は集中モードとサイレントスイッチを越えて鳴ります。"),
                fix: nil)
        }
        // 「即時通知」のスイッチは設定に出ている時 (.disabled) だけ直せる。出ていない時は nil で来る
        if i.timeSensitiveEnabled == false {
            return DiagnosisItem(
                id: "focus", state: .ng,
                title: String(localized: "集中モード中は鳴らないことがあります"),
                detail: String(localized: "通知の「即時通知」がオフです。設定でオンにすると集中モードでも届きます。"),
                fix: .openSettings)
        }
        // 集中モードの許可は「設定 > 集中モード」にあり、アプリの設定画面からは開けないので案内だけにする
        return DiagnosisItem(
            id: "focus", state: .info,
            title: String(localized: "集中モードの設定を確かめてください"),
            detail: String(localized: "通知で鳴らしているため、集中モード中は届かないことがあります。「設定 > 集中モード」でこのアプリを許可してください。"),
            fix: nil)
    }
}

/// 自己診断の画面。設定アプリから戻った時に読み直す
struct DiagnosticsView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @EnvironmentObject var center: PermissionCenter
    @Environment(\.scenePhase) private var scenePhase
    @State private var items: [DiagnosisItem] = []
    /// nil = まだ押していない、true = 予約できた、false = 予約できなかった
    @State private var testScheduled: Bool? = nil
    @State private var showShare = false

    var body: some View {
        List {
            Section {
                ForEach(items) { item in
                    row(item)
                }
            }
            // NOTE: 元は予定の画面の帯の件数と同じ鳴動の記録。件数で消える監査ログからは取らない (#404)
            let missed = RingHistory.recentMissed(store.state.ringHistory, nowMillis: Engine.nowMillis)
            if !missed.isEmpty {
                Section {
                    NavigationLink { MissedAlarmsView(records: missed) } label: {
                        Text("鳴らせなかったアラームを見る").font(NightTheme.font(14, weight: .medium))
                    }
                }
            }
            Section {
                Button {
                    Task {
                        testScheduled = await engine.scheduleTimer(durationMillis: 10_000, label: String(localized: "テスト鳴動"))
                        // テストの予約結果 (失敗の記録や次のアラーム) を項目に反映する
                        await reload()
                    }
                } label: {
                    Label("10秒後に鳴動テスト", systemImage: "bell.and.waves.left.and.right")
                }
            } footer: {
                switch testScheduled {
                case true?: Text("10秒後に鳴ります。鳴らなければ上の項目を直してください。")
                case false?: Text("テストを予約できませんでした。上の要対応の項目を直してから、もう一度押してください。")
                case nil: Text("実際に鳴らして、予約から鳴動までを確かめます。")
                }
            }
            Section {
                Button { showShare = true } label: {
                    Label("記録を共有", systemImage: "square.and.arrow.up")
                }
            } footer: {
                Text("鳴動の記録と端末の状態を文字にまとめて送れます。予定の題は伏せます。サーバーには送りません")
            }
        }
        .sheet(isPresented: $showShare) { DiagnosticShareSheet(report: SharedDomain.diagnosticReport(shareInput)) }
        .navigationTitle("鳴らない時の診断")
        .task { await reload() }
        // 開いている間に鳴った・予約が変わった時も、項目を作り直す
        // 記録は時刻の位置に差し込まれ末尾が変わらないことがあるので、採番で増えたかを見る
        .onChange(of: store.state.nextAuditId) { _, _ in Task { await reload() } }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await reload() } }
        }
    }

    private var shareInput: DiagnosticReportInput {
        let now = Engine.nowMillis
        let missing = PermissionPlan.missingForRinging(center.states,
                                                       notifyDeliveryAhead: store.displayEvents(nowMillis: now).contains { $0.notifies },
                                                       alarmMirrorsNotify: !engine.usesRealAlarms)
        let status = RingStatusSummary(missingPermissions: missing, recentMissed: store.recentMissedCount(nowMillis: now),
                                       hasNextAlarm: store.state.nextBooked(after: now) != nil, allMuted: store.state.muteAll)
        return DiagnosticShare.collect(state: store.state, items: items, ringStatus: status, usesRealAlarms: engine.usesRealAlarms, nowMillis: now)
    }

    private func row(_ item: DiagnosisItem) -> some View {
        HStack(alignment: .top, spacing: 12) {
            Image(systemName: icon(item.state))
                .foregroundStyle(color(item.state))
                .frame(width: 22)
            VStack(alignment: .leading, spacing: 3) {
                Text(item.title).font(NightTheme.font(14, weight: .medium))
                Text(item.detail).font(NightTheme.font(12)).foregroundStyle(.secondary)
                if let fix = item.fix {
                    Button(fixLabel(fix)) { Task { await apply(fix) } }
                        .font(NightTheme.font(12, weight: .medium))
                        .padding(.top, 2)
                }
            }
        }
        .padding(.vertical, 2)
        .accessibilityElement(children: .combine)
    }

    private func icon(_ s: DiagnosisState) -> String {
        switch s {
        case .ok: return "checkmark.circle.fill"
        case .ng: return "exclamationmark.triangle.fill"
        case .info: return "info.circle.fill"
        }
    }

    private func color(_ s: DiagnosisState) -> Color {
        switch s {
        case .ok: return .green
        case .ng: return .orange
        case .info: return .secondary
        }
    }

    private func fixLabel(_ f: DiagnosisFix) -> String {
        switch f {
        case .permission: return String(localized: "許可する")
        case .openSettings: return String(localized: "設定を開く")
        }
    }

    private func apply(_ f: DiagnosisFix) async {
        switch f {
        case .permission(let p): await center.request(p, engine)
        case .openSettings: center.openSettingsApp()
        }
        await reload()
    }

    private func reload() async {
        await center.refresh(engine)
        let settings = await UNUserNotificationCenter.current().notificationSettings()
        let now = Engine.nowMillis
        let rows = Array(store.state.scheduled.values)
        let runs = BackgroundRunLog().entries
        let input = DiagnosisInput(
            calendar: center.states[.calendar] ?? .notDetermined,
            alarm: center.states[.alarm] ?? .notDetermined,
            notify: center.states[.notify] ?? .notDetermined,
            usesRealAlarms: engine.usesRealAlarms,
            timeSensitiveEnabled: settings.authorizationStatus == .authorized
                ? Self.switchState(settings.timeSensitiveSetting) : nil,
            notificationSoundEnabled: settings.authorizationStatus == .authorized
                ? Self.switchState(settings.soundSetting) : nil,
            backgroundRefreshAvailable: UIApplication.shared.backgroundRefreshStatus == .available,
            lowPowerMode: ProcessInfo.processInfo.isLowPowerModeEnabled,
            nextAlarm: DiagnosisPlan.nextAlarm(rows, audit: store.state.audit,
                                               countdownIds: engine.nativeCountdownIds(), nowMillis: now),
            unreservedCount: DiagnosisPlan.unreservedCount(rows, nowMillis: now),
            capacityWaitCount: store.state.capacityWait?.count ?? 0,
            reservedThroughMillis: store.state.capacityWait?.reservedThroughMillis,
            nearerIsWaiting: store.state.capacityWait?.nearerIsWaiting ?? false,
            lastFired: DiagnosisPlan.lastFired(store.state.audit),
            unconfirmedCount: DiagnosisPlan.unconfirmedCount(store.state.audit, nowMillis: now),
            auditCount: store.state.audit.count,
            recentFailures: DiagnosisPlan.recentFailures(store.state.audit, ringHistory: store.state.ringHistory, nowMillis: now),
            offAppBootDismissed: store.state.offAppBootDismissedCount,
            lastBackgroundRunMillis: DiagnosisPlan.lastBackgroundRun(runs),
            backgroundRunsLastDay: DiagnosisPlan.backgroundRunCount(runs, nowMillis: now),
            nowMillis: now)
        items = DiagnosisPlan.items(input)
    }

    /// 設定のスイッチが出ていない (.notSupported) 時は、オフではなく「分からない」として扱う
    static func switchState(_ s: UNNotificationSetting) -> Bool? {
        switch s {
        case .enabled: return true
        case .disabled: return false
        default: return nil
        }
    }
}
