import SwiftUI
import UserNotifications
import WidgetKit

/// 起動の入口。単体テストの母体として起動された時は、アプリ本体の Engine・Store を作らない。
/// 母体のアプリが自分の Engine で resync や音の片付けを走らせると、試験が置いた音のファイルを消し、
/// アプリ全体で共有する `AlarmSoundLibrary.currentDefault` を試験の途中で書き換えて、試験が時々落ちる
@main
enum AppLauncher {
    enum Mode { case app, unitTestHost }

    /// main が実際に選んだ起動。試験が「母体が自分の Engine を動かしていない」ことを確かめるのに読む
    private(set) static var launchedMode: Mode?

    /// Xcode は単体テストの母体を起動する時だけ XCTestConfigurationFilePath を渡す。
    /// 通常の起動や UI テスト・WDA 経由の起動には付かないので、これ1つで見分ける
    static var isUnitTestHost: Bool {
        ProcessInfo.processInfo.environment["XCTestConfigurationFilePath"] != nil
    }

    static func main() {
        if isUnitTestHost {
            launchedMode = .unitTestHost
            UnitTestHostApp.main()
        } else {
            launchedMode = .app
            CalendarAlarmApp.main()
        }
    }
}

/// 単体テストの母体。画面は空で、予約・保存・通知には何も触れない
struct UnitTestHostApp: App {
    var body: some Scene {
        WindowGroup { Color.clear }
    }
}

struct CalendarAlarmApp: App {

    @StateObject private var engine = Engine.shared
    @StateObject private var permissions = PermissionCenter()
    @Environment(\.scenePhase) private var scenePhase

    init() {
        // 起動処理が終わる前に受け口を置かないと、通知を開いて起動した時の知らせを取りこぼす
        UNUserNotificationCenter.current().delegate = NotificationPresenter.shared
        // 止めた後の確認の通知に「確認した」ボタンを付ける (#483)
        UNUserNotificationCenter.current().setNotificationCategories([
            UNNotificationCategory(
                identifier: Engine.stopConfirmCategory,
                actions: [UNNotificationAction(identifier: Engine.stopConfirmAction, title: String(localized: "確認した"), options: [])],
                intentIdentifiers: [],
                options: []
            )
        ])
        BackgroundResync.register()
    }

    var body: some Scene {
        WindowGroup {
            RootView()
                .environmentObject(engine)
                .environmentObject(engine.store)
                .environmentObject(permissions)
                .nightFont()
                .task {
                    // 初めてのロック解除より前に裏で作った Engine は、まだ空の状態のことがある。待っていた知らせを流す前に読み直す
                    engine.store.loadIfUnread()
                    NotificationPresenter.shared.engine = engine
                    engine.startCalendarChangeWatch { UIApplication.shared.applicationState == .active }
                    // NOTE: simulator とバックグラウンド更新を切った端末では毎回失敗する。記録を埋めないよう、残すのは起動の時だけ
                    for failure in BackgroundResync.submitAll() { engine.store.audit("BG_SUBMIT_ERR", failure) }
                    await engine.resync(reason: "app start")
                }
                .onChange(of: scenePhase) { _, phase in
                    if phase == .active {
                        // 裏の再同期も同じ Engine なので中身は変わらない。読んだ時刻 (loadedAt) を進め、使わなくなった音を片付けられるようにする
                        engine.store.reload()
                        NotificationPresenter.shared.flushWaiting()
                        Task { await engine.resync(reason: "foreground") }
                    } else if phase == .background {
                        BackgroundResync.submitAll()
                    }
                }
                // 時刻・タイムゾーンの手動変更を検知して予約を再展開する (#156)。
                // Android 側の TimeChangeReceiver (TIME_SET/TIMEZONE_CHANGED → resync) と同じ契機。
                // significantTimeChange は時計の手動変更と TZ 変更の両方で発火する。
                // 予約はエポックms登録で展開時のローカル時刻から作るため、TZ 変更後は
                // 古い TZ で展開した予約を張り替えないとずれた時刻に鳴る
                .onReceive(NotificationCenter.default.publisher(
                    for: UIApplication.significantTimeChangeNotification)) { _ in
                    engine.store.reload()
                    Task { await engine.resync(reason: "time change") }
                }
        }
    }
}

/// 通知の受け口。iOS 26 未満のアラームは通知で鳴らすため、受け口が無いとアプリを開いている間は
/// 音も表示も出ない (診断画面の鳴動テストも鳴らない)。届いた行はここで鳴動済みにする
final class NotificationPresenter: NSObject, UNUserNotificationCenterDelegate {
    static let shared = NotificationPresenter()
    @MainActor weak var engine: Engine? {
        didSet {
            // WHY: 裏の再同期や設定の変更が先に保存データを読むと、解除の知らせも前面化も無いまま使えるようになる
            engine?.onSavedDataFirstRead = { [weak self] in self?.flushWaiting() }
            flushWaiting()
        }
    }
    /// 知らせを渡せる Engine。保存データを読めていない間は、渡しても当てる行が無く知らせが消えるので nil
    @MainActor private var readyEngine: Engine? {
        guard let engine, engine.store.loadIfUnread() else { return nil }
        return engine
    }
    /// engine が付く前 (通知を開いて起動した直後) と、保存データを読めない間に来た知らせ。使えるようになった時に流す。
    /// 捨てると、resync で拾えない時 (通知の許可が外れた等) に届いた分が見逃しになる
    @MainActor private var waiting: [(id: String, at: Int64)] = []

    /// 通知が届いた知らせの入口。テストからも呼ぶので internal
    @MainActor func deliver(_ id: String, at: Int64) {
        guard let engine = readyEngine else { waiting.append((id, at)); return }
        engine.markNotificationDelivered(id, deliveredAtMillis: at)
    }

    /// 「確認した」の入口 (#483)。engine が付く前 (通知から起動した直後) なら付くまで待つ
    @MainActor private var waitingConfirms: [String] = []

    @MainActor func confirmStop(_ root: String) async {
        guard let engine = readyEngine else { waitingConfirms.append(root); return }
        await engine.confirmStop(root: root)
    }

    @MainActor func flushWaiting() {
        guard let engine = readyEngine else { return }
        if !waitingConfirms.isEmpty {
            let roots = waitingConfirms
            waitingConfirms = []
            Task { for r in roots { await engine.confirmStop(root: r) } }
        }
        guard !waiting.isEmpty else { return }
        let items = waiting
        waiting = []
        for item in items { engine.markNotificationDelivered(item.id, deliveredAtMillis: item.at) }
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        willPresent notification: UNNotification
    ) async -> UNNotificationPresentationOptions {
        let id = notification.request.identifier
        let at = Int64(notification.date.timeIntervalSince1970 * 1000)
        // 止めた後の確認の通知 (#483) は鳴動の行ではないので、届いた扱いにしない
        if notification.request.content.categoryIdentifier != Engine.stopConfirmCategory {
            await MainActor.run { deliver(id, at: at) }
        }
        return [.banner, .list, .sound]
    }

    func userNotificationCenter(
        _ center: UNUserNotificationCenter,
        didReceive response: UNNotificationResponse
    ) async {
        // 止めた後の確認の通知 (#483): 「確認した」か、通知を開いたら確認したとみなし鳴り直しを取り消す。
        // 通知を払っただけ (既定では届かない) では取り消さない
        if response.notification.request.content.categoryIdentifier == Engine.stopConfirmCategory {
            if let root = response.notification.request.content.userInfo["stopConfirmRoot"] as? String {
                await confirmStop(root)
            }
            return
        }
        // 押された時刻ではなく届いた時刻で残す。通知を後から開いた時に時刻がずれないように
        let id = response.notification.request.identifier
        let at = Int64(response.notification.date.timeIntervalSince1970 * 1000)
        await MainActor.run { deliver(id, at: at) }
    }
}

struct RootView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @EnvironmentObject var permissions: PermissionCenter
    @StateObject private var asker = PermissionAsker()
    // WHY: 画面ごとに持つと、タブを替えた時に走っている印と結果が消える
    @StateObject private var manualSync = ManualSync()
    @StateObject private var toast = ToastCenter()
    @Environment(\.scenePhase) private var scenePhase

    /// 共有拡張経由で届いたメール本文。非nilで確認シートを表示する。
    @State private var mailImportText: String? = nil
    /// 取り込みの確認が閉じ終わるまで true。閉じる途中に知らせを出すと、SwiftUI が知らせを捨てることがある
    @State private var mailSheetShown = false
    @State private var sharedMail = SharedMailInbox()

    var body: some View {
        Group {
            // WHY: 読めない間の state は空で、変更も保存されない。画面・シート・URL から開く道をここでまとめて塞ぐ。
            // 鳴動画面も空の state からは出せない。鳴っているアラームは OS の表示から止める
            if store.isUnread {
                StoreUnreadView()
            } else {
                content
            }
        }
        .onReceive(NotificationCenter.default.publisher(
            for: UIApplication.protectedDataDidBecomeAvailableNotification)) { _ in
            guard store.isUnread, store.loadIfUnread() else { return }
            NotificationPresenter.shared.flushWaiting()
            Task { await engine.resync(reason: "unlock") }
        }
        .onOpenURL { url in
            guard url.scheme == "calendaralarm-import" else { return }
            if let text = sharedMail.opened(isUnread: store.isUnread) { mailImportText = text }
        }
        .onChange(of: store.isUnread) { _, unread in
            if !unread, let text = sharedMail.becameReadable() { mailImportText = text }
        }
    }

    private var content: some View {
        ZStack {
            // 初回も専用画面を挟まず予定画面へ直行し、足りない許可は1つずつ頼む (局長決定 2026-10-17 の1)
            mainTabs
                .environmentObject(manualSync)
                .environmentObject(toast)
                .onChange(of: manualSync.status.phase) { _, _ in
                    if let message = manualSync.status.message { toast.show(message) }
                }
                .task(id: manualSync.status.phase) {
                    guard manualSync.status.phase == .running,
                          (try? await Task.sleep(for: .seconds(10))) != nil else { return }
                    toast.show("取り込みに時間がかかっています。終わったら知らせます。")
                }
            // 鳴動中は最前面にダーク画面
            if !engine.alertingIds.isEmpty {
                RingingView()
            }
        }
        // 鳴動中は許可を頼むシートを出さない。鳴動画面の停止ボタンを隠してしまうため
        .sheet(item: Binding(
            get: { engine.alertingIds.isEmpty ? asker.current : nil },
            set: { asker.current = $0 }
        )) { p in
            PermissionAskSheet(permission: p, retry: asker.isRetry(p), needsSettings: permissions.states[p] == .denied,
                               palette: AppPalette.byId(store.state.themeId)) { action in
                Task { await asker.handle(action, for: p, center: permissions, engine: engine) }
            }
            .showsToast(toast, at: .top)
        }
        .sheet(isPresented: Binding(
            get: { engine.alertingIds.isEmpty && asker.showReady },
            set: { asker.showReady = $0 }
        )) {
            ReadySheet(palette: AppPalette.byId(store.state.themeId)) {
                Task { await asker.ringTest(engine: engine, toast: toast) }
            } onClose: {
                asker.showReady = false
            }
            .showsToast(toast, at: .top)
        }
        .removedTitleWordsAlert(
            engine.alertingIds.isEmpty && mailImportText == nil && !mailSheetShown ? store.state.removedTitleWords : nil
        ) {
            store.clearRemovedTitleWords()
            Task { await askPermission() }
        }
        .task { await askPermission() }
        .onChange(of: engine.alertingIds.isEmpty, initial: true) { _, idle in toast.covered = !idle }
        .onChange(of: engine.alertingIds.isEmpty) { _, idle in
            if idle { Task { await askPermission() } }
        }
        .onChange(of: scenePhase) { _, phase in
            if phase == .active { Task { await askPermission() } }
        }
        .sheet(
            isPresented: Binding(
                get: { mailImportText != nil },
                set: { if !$0 { mailImportText = nil } },
            ),
            onDismiss: { mailSheetShown = false }
        ) {
            if let text = mailImportText {
                MailImportSheet(rawText: text) { _ in mailImportText = nil }
                    .showsToast(toast)
                    .onAppear { mailSheetShown = true }
            }
        }
    }

    /// WHY: 消した設定の知らせ (#203) の上に許可を頼むシートを重ねない。知らせを閉じた時に頼み始める
    private func askPermission() async {
        guard store.state.removedTitleWords == nil else { return }
        await asker.advance(center: permissions, engine: engine)
    }

    private var mainTabs: some View {
        ZStack {
            // カスタム背景 (元アプリの背景画像設定)
            if store.state.hasCustomBackground,
               let ui = UIImage(contentsOfFile: Store.backgroundImageURL.path) {
                Image(uiImage: ui)
                    .resizable().scaledToFill()
                    .ignoresSafeArea()
                Color(uiColor: .systemBackground).opacity(0.72).ignoresSafeArea()
            }
            NightTabFrame(tab: $tab, accent: AppPalette.byId(store.state.themeId).accent, toast: toast) {
                switch tab {
                case 0: AgendaView()
                case 1: AlarmsView()
                case 2: TimerView()
                default: SettingsView()
                }
            }
        }
        .tint(AppPalette.byId(store.state.themeId).accent)
    }

    @State private var tab = 0
}

extension View {
    /// 消したタイトルコードの設定に言葉を登録していた人への知らせ (#203)
    func removedTitleWordsAlert(_ words: RemovedTitleWords?, onClose: @escaping () -> Void) -> some View {
        alert("「タイトルコード」の設定", isPresented: .constant(words != nil), presenting: words) { _ in
            Button("閉じる", action: onClose)
        } message: { words in
            Text(words.message)
        }
    }
}

/// 共有拡張が App Group に置いた mail-share.txt の受け取り。返した本文を RootView が確認シートに出す
struct SharedMailInbox {
    private var file: () -> URL? = {
        FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.calendaralarm.ios")?
            .appendingPathComponent("mail-share.txt")
    }
    /// 保存データを読めない間に、共有拡張から開かれた
    private var waiting = false

    init() {}

    /// 試験の差し替え口。アプリは使わない
    init(file: URL) { self.file = { file } }

    /// 共有拡張から開かれた。今出す本文を返す
    mutating func opened(isUnread: Bool) -> String? {
        // NOTE: 本文のファイルは読むと消す。案内を出している間に読むと、確認の画面を出せないまま失う
        if isUnread {
            waiting = true
            return nil
        }
        return take()
    }

    /// 保存データを読めるようになった。待たせていた本文があれば返す
    mutating func becameReadable() -> String? {
        guard waiting else { return nil }
        waiting = false
        return take()
    }

    private func take() -> String? {
        guard let file = file(), let text = try? String(contentsOf: file, encoding: .utf8), !text.isEmpty else { return nil }
        try? FileManager.default.removeItem(at: file)
        return text
    }
}

/// 保存データを読めない間の案内。読めたら RootView が普通の画面に替える
struct StoreUnreadView: View {
    var body: some View {
        // 大きい文字では1画面に収まらないので、スクロールできるようにする
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                Image(systemName: "lock.fill")
                    .font(NightTheme.font(28))
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
                Text("保存したアラームと設定を読めません")
                    .font(NightTheme.font(20, weight: .semibold))
                    .accessibilityAddTraits(.isHeader)
                Text("iPhone のロックを解除してから、アプリを開き直してください。変わらない時は、iPhone を再起動してください。")
                    .font(NightTheme.font(16))
                Text("保存したアラームと設定は消していません。鳴っているアラームは、iPhone のアラームの表示から止められます。")
                    .font(NightTheme.font(16))
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(24)
        }
        .background(Color(uiColor: .systemGroupedBackground))
    }
}

/// 画面と下タブの重ね方。帯を隠す画面では、帯の分の余白も詰める (#409)
struct NightTabFrame<Content: View>: View {
    @Binding var tab: Int
    let accent: Color
    let toast: ToastCenter
    @ViewBuilder let content: Content
    @State private var tabBar = TabBarVisibility()

    var body: some View {
        ZStack {
            Group { content }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .scrollContentBackground(.hidden)
                // NOTE: safeAreaInset は内側の ScrollView へ伝わらないので、帯の分を余白で引く
                .padding(.bottom, tabBar.isHidden ? 0 : NightTabBarMetrics.height)
            if !tabBar.isHidden {
                VStack(spacing: 0) {
                    Spacer()
                    NightTabBar(selected: Binding(get: { tab }, set: { next in
                        if next == tab { tabBar.reselect() }
                        tab = next
                    }), accent: accent)
                }
            }
            VStack {
                Spacer()
                ToastView(center: toast)
            }
            .padding(.bottom, (tabBar.isHidden ? 0 : NightTabBarMetrics.height) + 10)
        }
        .environment(tabBar)
    }
}

/// 板 .tab の値。Android の NightTabBarSpec と同じ
enum NightTabBarMetrics {
    static let height: CGFloat = 72
    static let sidePad: CGFloat = 6
    static let indicator = CGSize(width: 56, height: 30)
    static let icon: CGFloat = 22
    static let iconLabelGap: CGFloat = 4
    static let label: CGFloat = 11
}

/// 画面の下に付く帯。面はホームの線の後ろまで続け、タブはその上に置く (#353)
struct NightTabBar: View {
    @Binding var selected: Int
    let accent: Color

    var body: some View {
        HStack(spacing: 0) {
            NightTab(id: "agenda", icon: "calendar", label: "予定", isSelected: selected == 0, accent: accent) { selected = 0 }
            NightTab(id: "alarms", icon: "alarm", label: "アラーム", isSelected: selected == 1, accent: accent) { selected = 1 }
            NightTab(id: "timer", icon: "timer", label: "タイマー", isSelected: selected == 2, accent: accent) { selected = 2 }
            NightTab(id: "settings", icon: "gearshape", label: "設定", isSelected: selected == 3, accent: accent) { selected = 3 }
        }
        .padding(.horizontal, NightTabBarMetrics.sidePad)
        .frame(height: NightTabBarMetrics.height)
        .background(NightTheme.nightSurface.ignoresSafeArea(edges: .bottom))
        .overlay(alignment: .top) { NightTheme.hair.frame(height: 1).offset(y: -1) }
    }
}

private struct NightTab: View {
    let id: String
    let icon: String
    let label: LocalizedStringKey
    let isSelected: Bool
    let accent: Color
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            VStack(spacing: NightTabBarMetrics.iconLabelGap) {
                Image(systemName: icon)
                    .resizable().scaledToFit()
                    .frame(width: NightTabBarMetrics.icon, height: NightTabBarMetrics.icon)
                    .foregroundStyle(isSelected ? accent : NightTheme.muted)
                    .frame(width: NightTabBarMetrics.indicator.width, height: NightTabBarMetrics.indicator.height)
                    .background(isSelected ? NightTheme.soft(accent) : .clear, in: Capsule())
                Text(label)
                    .font(NightTheme.font(NightTabBarMetrics.label, weight: isSelected ? .semibold : .medium))
                    .foregroundStyle(isSelected ? NightTheme.onNight : NightTheme.muted)
                    .lineLimit(1)
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .accessibilityIdentifier("tab.\(id)")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }
}
