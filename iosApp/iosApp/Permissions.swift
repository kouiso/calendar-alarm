import SwiftUI
import EventKit
import UserNotifications

/// アプリが求める許可。並び順がそのまま「1つずつ頼む」順になる (Android の AppPermission と同じ考え方)。
enum AppPermission: String, CaseIterable, Identifiable {
    case calendar, alarm, notify

    var id: String { rawValue }

    var label: String {
        switch self {
        case .calendar: return "カレンダー"
        case .alarm: return "アラーム"
        case .notify: return "通知"
        }
    }

    var reason: String {
        switch self {
        case .calendar: return "予定を読んで、前もって鳴らす"
        case .alarm: return "マナー中でも時刻ちょうどに鳴らす"
        case .notify: return "鳴らせなかった時に知らせる"
        }
    }

    /// 許可の行に添える説明。`reason` の英語は文の途中に差し込む形なので、1行で出す物を分ける
    var detail: String {
        switch self {
        case .calendar: return String(localized: "予定を読んで、前もって鳴らす（許可の行）")
        case .alarm: return String(localized: "マナー中でも時刻ちょうどに鳴らす（許可の行）")
        case .notify: return String(localized: "鳴らせなかった時に知らせる（許可の行）")
        }
    }

    var askTitle: String {
        switch self {
        case .calendar: return "予定に合わせて、前もって鳴らすために"
        case .alarm: return "マナー中でも、きちんと鳴らすために"
        case .notify: return "鳴らせなかった時に、知らせるために"
        }
    }

    var askBody: String {
        switch self {
        case .calendar: return "カレンダーをつなぐと、予定の前に自動でアラームが入る。"
        case .alarm: return "アラームを許可すると、サイレントや集中モードでも鳴る。"
        case .notify: return "通知を許可すると、見逃したアラームを後から知らせる。"
        }
    }

    var icon: String {
        switch self {
        case .calendar: return "calendar"
        case .alarm: return "alarm"
        case .notify: return "bell.badge"
        }
    }
}

/// 許可の状態。OS のダイアログで頼めるのは未決定の時だけで、一度断られたら設定アプリで直す。
enum PermissionState: Equatable {
    case granted, notDetermined, denied
}

/// 「1つずつ頼む」の進め方。画面から切り離しておく。
enum PermissionPlan {
    /// 鳴らすのに足りない許可の数 (予定画面の鳴動の状態)。通知の許可は普段は見逃しを知らせるためだけなので数えないが、
    /// 通知だけで届く予約 (NOTIFY) がこの先にある時は、それを届けるのに要るので数える。
    /// iOS 26 未満はアラームの許可が通知の許可を写している (`refresh`) ので、二重に数えない
    static func missingForRinging(_ states: [AppPermission: PermissionState], notifyDeliveryAhead: Bool,
                                  alarmMirrorsNotify: Bool) -> Int {
        states.filter {
            $0.value != .granted
                && neededForRinging($0.key, notifyDeliveryAhead: notifyDeliveryAhead, alarmMirrorsNotify: alarmMirrorsNotify)
        }.count
    }

    /// その許可が今の予約を鳴らすのに要るか。設定の許可一覧で「足りない」と赤く出すのは要る物だけにして、
    /// 見出しの数と赤い行の数を同じ規則で揃える (#51 PR3)
    static func neededForRinging(_ p: AppPermission, notifyDeliveryAhead: Bool, alarmMirrorsNotify: Bool) -> Bool {
        p != .notify || (notifyDeliveryAhead && !alarmMirrorsNotify)
    }

    /// 次に頼む許可。断られたものは同じ流れの中で二度頼まない。
    static func next(_ states: [AppPermission: PermissionState], declined: Set<AppPermission>) -> AppPermission? {
        AppPermission.allCases.first { states[$0] != .granted && !declined.contains($0) }
    }

    static func allGranted(_ states: [AppPermission: PermissionState]) -> Bool {
        AppPermission.allCases.allSatisfy { states[$0] == .granted }
    }
}

/// 端末の許可状態を読み、頼む。設定アプリから戻った時は refresh で取り直す。
/// アプリ全体で1つ持ち、権限画面と自動で頼む流れ (PermissionAsker) の両方が同じ状態を見る。
@MainActor
final class PermissionCenter: ObservableObject {
    @Published private(set) var states: [AppPermission: PermissionState] = [:]

    func refresh(_ engine: Engine) async {
        var s: [AppPermission: PermissionState] = [:]
        switch EKEventStore.authorizationStatus(for: .event) {
        case .fullAccess: s[.calendar] = .granted
        case .notDetermined: s[.calendar] = .notDetermined
        default: s[.calendar] = .denied
        }
        switch await UNUserNotificationCenter.current().notificationSettings().authorizationStatus {
        case .authorized, .provisional, .ephemeral: s[.notify] = .granted
        case .notDetermined: s[.notify] = .notDetermined
        default: s[.notify] = .denied
        }
        if engine.usesRealAlarms {
            s[.alarm] = engine.schedulerAuthorized ? .granted : (engine.schedulerUndetermined ? .notDetermined : .denied)
        } else {
            // iOS 26 未満のアラームは通知で鳴らすので、OS の通知の許可がそのままアラームの許可になる。
            // 設定アプリで後から許可された時も拾えるよう、通知経路が覚えている値も OS の値で更新する
            s[.alarm] = s[.notify]
            if s[.notify] != .notDetermined {
                UserDefaults.standard.set(s[.notify] == .granted, forKey: "notifAuthorized")
            }
        }
        states = s
    }

    /// 未決定なら OS のダイアログで頼む。断られた後なら設定アプリを開く (OS がダイアログを二度出さないため)。
    func request(_ p: AppPermission, _ engine: Engine) async {
        if states[p] == .notDetermined {
            switch p {
            case .calendar:
                if await engine.reader.requestAccess() { await engine.resync(reason: "calendar granted") }
            case .alarm:
                await engine.requestSchedulerAuthorization()
            case .notify:
                _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge])
            }
        } else if states[p] == .denied {
            openSettingsApp()
        }
        await refresh(engine)
    }

    /// 未許可を上から順に頼む。断られた分 (設定アプリが要る分) は最初の1つだけ設定アプリを開く。
    func requestAll(_ engine: Engine) async {
        for p in AppPermission.allCases where states[p] == .notDetermined {
            await request(p, engine)
        }
        if let denied = AppPermission.allCases.first(where: { states[$0] == .denied }) {
            await request(denied, engine)
        }
    }

    func openSettingsApp() {
        if let url = URL(string: UIApplication.openSettingsURLString) {
            UIApplication.shared.open(url)
        }
    }
}

/// 権限画面: 「全部許可する」と項目ごとのスイッチ (局長決定 2026-10-17 の2)。
/// OS の許可はアプリから取り消せないので、オンのスイッチを切ろうとした時は設定アプリを開く。
struct PermissionsView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @EnvironmentObject var center: PermissionCenter
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        PermissionsList(states: center.states, palette: AppPalette.byId(store.state.themeId)) {
            Task { await center.requestAll(engine) }
        } onToggle: { p, on in
            Task {
                if on { await center.request(p, engine) } else { center.openSettingsApp() }
            }
        }
        .navigationTitle("権限")
        .navigationBarTitleDisplayMode(.inline)
        .task { await center.refresh(engine) }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await center.refresh(engine) } }
        }
        .hidesNightTabBar()
    }
}

/// 権限の画面の中身 (板 d68/perm.dc.html、#349)。状態を受け取って描くだけ
struct PermissionsList: View {
    let states: [AppPermission: PermissionState]
    let palette: AppPalette
    let onRequestAll: () -> Void
    let onToggle: (AppPermission, Bool) -> Void

    var body: some View {
        let allGranted = PermissionPlan.allGranted(states)
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                Button(action: onRequestAll) { Text(allGranted ? "すべて許可済み" : "全部許可する") }
                    .buttonStyle(NightButtonStyle(palette: palette))
                    .disabled(allGranted)
                    .opacity(allGranted ? 0.45 : 1)
                NightListCard {
                    ForEach(AppPermission.allCases) { p in
                        if p != AppPermission.allCases.first { NightTheme.divider.frame(height: 1) }
                        row(p)
                    }
                }
                Text("オフにする時は iPhone の設定が開きます。")
                    .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    .padding(.horizontal, 6)
            }
            .padding(.horizontal, 16).padding(.top, 6).padding(.bottom, 16)
        }
        .background(NightTheme.nightBg.ignoresSafeArea())
    }

    private func row(_ p: AppPermission) -> some View {
        Toggle(isOn: Binding(get: { states[p] == .granted }, set: { onToggle(p, $0) })) {
            HStack(spacing: 12) {
                Image(systemName: p.icon).font(.system(size: 20)).frame(width: 22).foregroundStyle(NightTheme.muted)
                VStack(alignment: .leading, spacing: 0) {
                    Text(LocalizedStringKey(p.label)).font(NightTheme.font(15, weight: .medium)).foregroundStyle(NightTheme.onNight)
                    Text(p.detail).font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                }
            }
        }
        .toggleStyle(NightToggleStyle(palette: palette, showsLabel: true))
        .padding(.vertical, 10)
    }
}
