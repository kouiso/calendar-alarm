import XCTest
import SwiftUI
@testable import iosApp

private final class ScreenShotNoCalendar: CalendarReading {
    let authorizationGranted = false
    func calendars() -> [CalendarSource] { [] }
    func events(from start: Date, to end: Date) -> [CalendarEventDTO] { [] }
}

private final class ScreenShotCalendar: CalendarReading {
    let authorizationGranted = true
    private let source: [CalendarSource]
    private let shown: [CalendarEventDTO]
    init(source: [CalendarSource], shown: [CalendarEventDTO]) { (self.source, self.shown) = (source, shown) }
    func calendars() -> [CalendarSource] { source }
    func events(from start: Date, to end: Date) -> [CalendarEventDTO] { shown }
}

/// 画面を実物の View のまま窓に入れて描き、見た目の証跡の画像を書き出す。
/// 書き出し先は環境変数 IOS_SHOT_DIR。無い時は何もしない
@MainActor
final class ScreenShotTests: XCTestCase {
    private var engine: Engine!
    private var window: UIWindow?
    private var outDir = ""

    override func setUp() async throws {
        let environment = ProcessInfo.processInfo.environment
        // WHY: CI の撮影の回で書き出し先が抜けると画像が0枚のまま緑になる
        if environment["IOS_SHOT_REQUIRED"] != nil {
            _ = try XCTUnwrap(environment["IOS_SHOT_DIR"], "撮影の回なのに IOS_SHOT_DIR が無い")
        }
        guard let dir = environment["IOS_SHOT_DIR"] else {
            throw XCTSkip("IOS_SHOT_DIR が無いので画像を書き出さない")
        }
        outDir = dir
        try FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
        engine = makeEngine(FakeScheduler())
    }

    private func makeEngine(_ scheduler: AlarmScheduler, calendar: CalendarReading = ScreenShotNoCalendar()) -> Engine {
        Engine(
            scheduler: scheduler,
            store: Store(fileURL: FileManager.default.temporaryDirectory.appendingPathComponent("store-\(UUID().uuidString).json")),
            // NOTE: 渡さないと、流した端末に入っている本物の通知の予約を resync が消す
            notifications: FakeNotificationCenter(),
            // NOTE: 渡さないと、カレンダーを許可した端末では resync が試しの予定を本物の予定で置き換える
            calendar: calendar
        )
    }

    override func tearDown() async throws {
        window?.isHidden = true
        window = nil
    }

    private func shoot<V: View>(
        _ name: String, _ view: V, width: CGFloat = 393, height: CGFloat = 852, style: UIUserInterfaceStyle = .light,
        scrolledToEnd: Bool = false
    ) async throws {
        let root = view
            .environmentObject(engine)
            .environmentObject(engine.store)
            .environmentObject(PermissionCenter())
            .environmentObject(ManualSync())
            .environmentObject(ToastCenter())
            .nightFont()
            // WHY: アプリの根と同じテーマ色を渡さないと、押せる文字が実物と違う青で写る
            .tint(AppPalette.byId(engine.store.state.themeId).accent)
        // NOTE: 場面 (scene) に属さない窓は iOS 26 では何も描かれない
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let shown = UIWindow(windowScene: scene)
        shown.frame = CGRect(x: 0, y: 0, width: width, height: height)
        shown.windowLevel = .alert + 1
        shown.overrideUserInterfaceStyle = style
        shown.rootViewController = UIHostingController(rootView: root)
        shown.makeKeyAndVisible()
        window?.isHidden = true
        window = shown
        try await Task.sleep(nanoseconds: 1_500_000_000)
        if scrolledToEnd, let scroll = scrollView(in: shown) {
            let bottom = scroll.contentSize.height + scroll.adjustedContentInset.bottom - scroll.bounds.height
            scroll.setContentOffset(CGPoint(x: 0, y: max(bottom, -scroll.adjustedContentInset.top)), animated: false)
            try await Task.sleep(nanoseconds: 500_000_000)
        }
        try drawWindow(name)
    }

    /// 今出ている窓を、組み直さずに撮る
    private func drawWindow(_ name: String) throws {
        let shown = try XCTUnwrap(window)
        let image = UIGraphicsImageRenderer(bounds: shown.bounds).image { _ in
            XCTAssertTrue(shown.drawHierarchy(in: shown.bounds, afterScreenUpdates: true), name)
        }
        try XCTUnwrap(image.pngData()).write(to: URL(fileURLWithPath: "\(outDir)/\(name).png"))
    }

    /// WHY: SwiftUI は、読み上げか自動操作が有効な時にしか、画面の部品を読み上げの木に出さない。
    /// 有効にする公開の口が無いので、試験の中だけ OS の部品を直接呼ぶ
    private func enableAccessibilityTree() throws {
        let root = ProcessInfo.processInfo.environment["IPHONE_SIMULATOR_ROOT"] ?? ""
        let library = try XCTUnwrap(dlopen(root + "/usr/lib/libAccessibility.dylib", RTLD_LAZY),
                                    "この OS の版に libAccessibility.dylib が無い。部品を探す別の手が要る")
        let symbol = try XCTUnwrap(dlsym(library, "_AXSSetAutomationEnabled"),
                                   "この OS の版に _AXSSetAutomationEnabled が無い。部品を探す別の手が要る")
        unsafeBitCast(symbol, to: (@convention(c) (Int32) -> Void).self)(1)
    }

    /// 読み上げの部品を名前で探す。SwiftUI のボタンは UIView にならないので、ここから押す
    private func accessibilityNode(labeled label: String, in node: NSObject) -> NSObject? {
        accessibilityNode(in: node) { $0.accessibilityLabel == label }
    }

    private func accessibilityNode(identified id: String, in node: NSObject) -> NSObject? {
        accessibilityNode(in: node) {
            $0.responds(to: NSSelectorFromString("accessibilityIdentifier")) && $0.value(forKey: "accessibilityIdentifier") as? String == id
        }
    }

    private func accessibilityNode(in node: NSObject, where matches: (NSObject) -> Bool) -> NSObject? {
        if matches(node) { return node }
        let count = node.accessibilityElementCount()
        var children = (node.accessibilityElements ?? []).compactMap { $0 as? NSObject }
        if children.isEmpty, count > 0, count != NSNotFound {
            children = (0..<count).compactMap { node.accessibilityElement(at: $0) as? NSObject }
        }
        if let view = node as? UIView { children += view.subviews }
        for child in children {
            if let found = accessibilityNode(in: child, where: matches) { return found }
        }
        return nil
    }

    private func wheelOffsets(height: CGFloat, in view: UIView) -> [CGFloat] {
        let own = (view as? UIScrollView).flatMap { abs($0.bounds.height - height) < 0.5 ? $0.contentOffset.y : nil }
        return [own].compactMap { $0 } + view.subviews.flatMap { wheelOffsets(height: height, in: $0) }
    }

    private func scrollView(in view: UIView) -> UIScrollView? {
        if let scroll = view as? UIScrollView { return scroll }
        return view.subviews.lazy.compactMap { self.scrollView(in: $0) }.first
    }

    /// 入口を押した先の画面。題が出るよう、アプリと同じく NavigationStack に入れる
    private func settingsSection(_ section: SettingsSection, expandedCalendar: String? = nil, collapsedAccounts: String = "") -> some View {
        NavigationStack {
            SettingsSectionView(section: section, startsWithExpandedCalendar: expandedCalendar, collapsedAccounts: collapsedAccounts)
        }
    }

    /// 設定のトップの入口と、押した先の7つの画面 (#211)
    func testSettingsEntriesAndSections() async throws {
        engine.store.setCalendars([
            CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0xFF8AB4F8, accountId: "src-work"),
            CalendarSource(id: "home", name: "家", accountName: "home@example.com", color: 0xFFF28B82, accountId: "src-home"),
        ])
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("settings-entries-top-\(suffix)", SettingsView(), width: 360, height: 1500, style: style)
            for section in SettingsSection.allCases {
                try await shoot("settings-section-\(section.rawValue)-\(suffix)", settingsSection(section), width: 360, height: 1100, style: style)
            }
        }
        for language in ["ja", "en"] {
            let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: language, ofType: "lproj"))
            let bundle = try XCTUnwrap(Bundle(path: path))
            for (suffix, type) in [("normal", DynamicTypeSize.large), ("large-text", .accessibility3)] {
                let card = NavigationStack {
                    SettingsEntriesCard(state: engine.store.state, accountCount: 2, bundle: bundle)
                        .padding(16)
                        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
                        .background(Color(uiColor: .systemGroupedBackground))
                }
                try await shoot("settings-entries-\(language)-\(suffix)", card.dynamicTypeSize(type), width: 320, height: suffix == "normal" ? 560 : 1000)
            }
        }
    }

    /// 入口を押すとその画面が開き、下タブを隠す (#211)
    func testSettingsEntryOpensItsSection() async throws {
        try enableAccessibilityTree()
        let frame = NightTabFrame(tab: .constant(3), accent: AppPalette.amber.accent, toast: ToastCenter()) { SettingsView() }
        try await shoot("settings-entry-before", frame, width: 360, height: 1500)
        let root = try XCTUnwrap(window)
        let inside = String(localized: "いつものスヌーズ")
        XCTAssertNil(accessibilityNode(labeled: inside, in: root))
        let entry = try XCTUnwrap(accessibilityNode(identified: "settings.entry.snooze", in: root))
        XCTAssertTrue(entry.accessibilityActivate())
        try await Task.sleep(nanoseconds: 1_500_000_000)
        try drawWindow("settings-entry-opened")
        XCTAssertNotNil(accessibilityNode(labeled: inside, in: root))
        XCTAssertNil(accessibilityNode(identified: "tab.settings", in: root))
    }

    /// 選ぶ札が狭い幅と大きい文字で折り返す事の証跡 (#204)。320pt は、画面表示を拡大した iPhone の幅
    func testSettingsChipsOnNarrowScreen() async throws {
        engine.store.setCalendars([
            CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0),
            CalendarSource(id: "home", name: "家", accountName: "work@example.com", color: 0),
        ])
        for language in ["ja", "en"] {
            for (suffix, type) in [("normal", DynamicTypeSize.large), ("large-text", .accessibility2)] {
                for section in [SettingsSection.ringTimes, .ringActions, .ringTargets, .calendars, .snooze] {
                    let view = settingsSection(section)
                        .environment(\.locale, Locale(identifier: language))
                        .dynamicTypeSize(type)
                    try await shoot("settings-narrow-\(language)-\(suffix)-\(section.rawValue)", view, width: 320, height: 2000)
                }
            }
        }
    }

    /// 保存データを読めない間の案内 (#260)
    func testStoreUnreadNotice() async throws {
        for language in ["ja", "en"] {
            for (suffix, type) in [("normal", DynamicTypeSize.large), ("large-text", .accessibility5)] {
                let view = StoreUnreadView()
                    .environment(\.locale, Locale(identifier: language))
                    .dynamicTypeSize(type)
                try await shoot("store-unread-\(language)-\(suffix)-top", view, width: 320)
                try await shoot("store-unread-\(language)-\(suffix)-end", view, width: 320, scrolledToEnd: true)
            }
        }
    }

    /// 鳴動画面で選べるスヌーズ (#217)。6つ・上限を入れる前の9つ・0件
    func testSnoozePresetSection() async throws {
        for language in ["ja", "en"] {
            let states: [(String, [Int])] = [("six", SnoozePresets.defaults), ("nine", SnoozePresets.choices), ("none", [])]
            for (state, selected) in states {
                let section = SnoozePresetSection(selected: selected) { _ in }
                    .padding(16)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .background(NightTheme.nightSurface)
                    .environment(\.locale, Locale(identifier: language))
                try await shoot("snooze-\(language)-\(state)-light", section, width: 360, height: 400)
                try await shoot("snooze-\(language)-\(state)-dark", section, width: 360, height: 400, style: .dark)
                try await shoot("snooze-\(language)-\(state)-large-text", section.dynamicTypeSize(.accessibility2), width: 360, height: 700)
            }
        }
    }

    /// 鳴らし方の3択の言葉 (#224 #326)。既定の2行・開いたカレンダーの行・畳んだ行・予定の詳細
    func testEventActionWords() async throws {
        engine.store.setCalendars([CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0)])
        let start = Int64(Date().addingTimeInterval(3600).timeIntervalSince1970 * 1000)
        let event = CalendarEventDTO(id: "e", calendarId: "work", title: "会議", startMillis: start, endMillis: start + 3_600_000, allDay: false)
        let display = DisplayEvent(event: event, calendarName: "仕事", calendarColor: 0, muted: false, effectiveMinutes: 0)
        for language in ["ja", "en"] {
            let locale = Locale(identifier: language)
            for (suffix, type) in [("normal", DynamicTypeSize.large), ("large-text", .accessibility2)] {
                try await shoot(
                    "default-action-\(language)-\(suffix)",
                    settingsSection(.ringActions).environment(\.locale, locale).dynamicTypeSize(type), width: 360, height: 1100)
                try await shoot(
                    "calendar-row-folded-\(language)-\(suffix)",
                    settingsSection(.calendars).environment(\.locale, locale).dynamicTypeSize(type),
                    width: 360, height: 1600)
                try await shoot(
                    "calendar-row-\(language)-\(suffix)",
                    settingsSection(.calendars, expandedCalendar: "work").environment(\.locale, locale).dynamicTypeSize(type),
                    width: 360, height: 1600)
                try await shoot(
                    "event-detail-\(language)-\(suffix)",
                    EventDetailSheet(display: display).environment(\.locale, locale).dynamicTypeSize(type),
                    width: 360)
            }
        }
    }

    /// 終日を鳴らさないカレンダーの畳んだ行 (#224)。開いた行の札のほかに畳んだ行の2行目にも言葉が出る
    /// WHY: 2行目は String(localized:) が environment ではなく試験の言語で引くので、日本語は ios-test-ja の回で撮る
    func testFoldedAllDayOffWords() async throws {
        try enableAccessibilityTree()
        engine.store.setCalendars([CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0)])
        var rule = engine.store.rule(for: "work")
        rule.allDayMinutes = -1
        engine.store.setCalendarRule("work", rule)
        let language = try XCTUnwrap(Bundle.main.preferredLocalizations.first)
        try await shoot(
            "calendar-row-folded-all-day-off-\(language)",
            settingsSection(.calendars).environment(\.locale, Locale(identifier: language)), width: 360, height: 1600)
        let row = try XCTUnwrap(accessibilityNode(in: try XCTUnwrap(window)) {
            $0.accessibilityLabel?.contains("work@example.com · ") == true
        })
        let label = try XCTUnwrap(row.accessibilityLabel)
        // WHY: 2行目の全文で比べると言葉の変化も英語の混入も落ちる
        let expected = language == "ja"
            ? "work@example.com · 開始時 · 終日は鳴らさない"
            : "work@example.com · At start · All-day: Don't ring"
        XCTAssertTrue(label.contains(expected), label)
    }

    /// 一覧の札の「1時間前」(#224)。画面と同じ行を描いて読み上げの木から札の文字を見る
    /// WHY: 札は試験の言語で引くので、日本語は ios-test-ja の回で撮る
    func testAgendaHourLeadWords() async throws {
        try enableAccessibilityTree()
        let language = try XCTUnwrap(Bundle.main.preferredLocalizations.first)
        let start = Int64(Date().addingTimeInterval(86_400).timeIntervalSince1970 * 1000)
        let rows = VStack(spacing: 0) {
            ForEach([("定例ミーティング", 10), ("歯科検診", 60), ("出張", 90)], id: \.0) { title, minutes in
                let event = CalendarEventDTO(id: title, calendarId: "work", title: title, startMillis: start, endMillis: start + 3_600_000, allDay: false)
                EventRow(ev: DisplayEvent(event: event, calendarName: "仕事", calendarColor: 0, muted: false, effectiveMinutes: minutes),
                         calendarColor: AppPalette.amber.accent) { _ in }
            }
        }
        .background(NightTheme.nightSurface)
        .frame(maxHeight: .infinity, alignment: .top)
        try await shoot("agenda-hour-lead-\(language)", rows.environment(\.locale, Locale(identifier: language)), width: 360, height: 300)
        let root = try XCTUnwrap(window)
        for word in language == "ja" ? ["10分前", "1時間前", "1時間30分前"] : ["10 min before", "1 h before", "1 h 30 min before"] {
            let words = { (node: NSObject) in (node.accessibilityLabel ?? "").components(separatedBy: CharacterSet(charactersIn: ",、\n")).map { $0.trimmingCharacters(in: .whitespaces) } }
            XCTAssertNotNil(accessibilityNode(in: root) { words($0).contains(word) }, word)
        }
    }

    /// アカウントごとのカード (#205 #206)。全部開いた形、片方を止めた形、もう片方を畳んだ形、使わない形
    func testAccountCards() async throws {
        engine.store.setCalendars([
            CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0xFF8AB4F8, isPrimary: true, accountId: "src-work"),
            CalendarSource(id: "team", name: "チーム共有", accountName: "work@example.com", color: 0xFF81C995, accountId: "src-work"),
            CalendarSource(id: "home", name: "プライベート", accountName: "private.family.schedule@example.com", color: 0xFFF28B82, accountId: "src-me"),
        ])
        var team = engine.store.rule(for: "team")
        team.enabled = false
        engine.store.setCalendarRule("team", team)
        let states: [(String, AccountSettingDTO, String)] = [
            ("open", AccountSettingDTO(), ""),
            ("stopped-collapsed", AccountSettingDTO(ring: false), "src-me"),
            ("unused", AccountSettingDTO(use: false), ""),
        ]
        for language in ["ja", "en"] {
            for (state, work, collapsed) in states {
                engine.store.setAccountSetting("src-work", work)
                let view = settingsSection(.calendars, collapsedAccounts: collapsed).environment(\.locale, Locale(identifier: language))
                    .tint(AppPalette.byId(engine.store.state.themeId).accent)
                try await shoot("account-cards-\(state)-\(language)-light", view, width: 360, height: 1600)
                try await shoot("account-cards-\(state)-\(language)-dark", view, width: 360, height: 1600, style: .dark)
            }
        }
    }

    /// 「鳴らす時刻」の3枚のカード (#207)
    func testRingTimeSection() async throws {
        let states: [(name: String, follow: Bool, calendarOnly: Bool, minutes: Int, extras: [Int])] = [
            ("default", true, true, 0, []),
            ("start-not-following", false, false, 0, []),
            ("ten-minutes-extras", true, false, 10, [20, 1440, 2880]),
        ]
        for language in ["ja", "en"] {
            let path = try XCTUnwrap(Bundle(for: Engine.self).path(forResource: language, ofType: "lproj"))
            let bundle = try XCTUnwrap(Bundle(path: path))
            for state in states {
                let section = RingTimeSection(
                    followCalendar: state.follow, calendarOnly: state.calendarOnly, minutesBefore: state.minutes,
                    extraOffsets: state.extras, palette: .amber,
                    bundle: bundle, locale: Locale(identifier: language == "ja" ? "ja_JP" : "en_US"),
                    onFollowCalendarChange: { _ in }, onCalendarOnly: {}, onMinutesBeforeChange: { _ in },
                    onRemoveExtra: { _ in }, onAddExtra: {})
                    .padding(16)
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                    .background(NightTheme.nightBg)
                    .environment(\.locale, Locale(identifier: language))
                try await shoot("ring-time-\(state.name)-\(language)-light", section, width: 360, height: 900)
                try await shoot("ring-time-\(state.name)-\(language)-dark", section, width: 360, height: 900, style: .dark)
                try await shoot("ring-time-\(state.name)-\(language)-large-text", section.dynamicTypeSize(.accessibility2), width: 360, height: 2200)
            }
        }
    }

    /// カレンダーの操作の行 (#218)。押す前・取り込み中・終わった後・失敗した時と、設定の画面の中での並び
    func testCalendarActionRows() async throws {
        engine.store.setCalendars([CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0)])
        let at = Date(timeIntervalSince1970: 1_766_640_000)
        let states: [(String, ManualSyncStatus)] = [
            ("idle", ManualSyncStatus()), ("running", ManualSyncStatus(phase: .running, finishedAt: at)),
            ("done", ManualSyncStatus(phase: .done, finishedAt: at)), ("failed", ManualSyncStatus(phase: .failed, finishedAt: at)),
            ("no-permission", ManualSyncStatus(phase: .noCalendarPermission, finishedAt: at)),
            ("refused", ManualSyncStatus(phase: .refused, finishedAt: at)),
            ("refused-permission", ManualSyncStatus(phase: .refused, finishedAt: at, refusedForPermission: true)),
            ("done-today", ManualSyncStatus(phase: .done, finishedAt: Date())),
        ]
        for language in ["ja", "en"] {
            let locale = Locale(identifier: language)
            for (state, status) in states {
                let rows = Card {
                    VStack(spacing: 0) {
                        CalendarActionRows(status: status, onResync: {}, onAbout: {})
                    }
                }
                .padding(16)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
                .background(Color(uiColor: .systemGroupedBackground))
                .environment(\.locale, locale)
                // NOTE: 低いと行が押しつぶされ、上下に流せる本物の画面と違う絵になる
                try await shoot("calendar-actions-\(language)-\(state)-light", rows, width: 320, height: 320)
                try await shoot("calendar-actions-\(language)-\(state)-dark", rows, width: 320, height: 320, style: .dark)
                try await shoot(
                    "calendar-actions-\(language)-\(state)-large-text",
                    rows.dynamicTypeSize(.accessibility2), width: 320, height: 420)
            }
            try await shoot(
                "settings-calendar-\(language)", settingsSection(.calendars).environment(\.locale, locale),
                width: 360, height: 1600)
        }
    }

    /// 日付と時刻の出し方 (#294) と設定の言葉 (#295)。言葉と時刻は、試験を流す端末の言語で出る
    func testDateAndTimeText() async throws {
        engine.store.setCalendars([CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0)])
        let noon = try XCTUnwrap(Calendar.current.date(bySettingHour: 12, minute: 0, second: 0, of: Date().addingTimeInterval(86_400)))
        let events = [(-2, "朝の打ち合わせ"), (1, "歯科検診"), (3, "買い物")].map { hour, title in
            let start = Int64(noon.addingTimeInterval(TimeInterval(hour * 3600)).timeIntervalSince1970 * 1000)
            return CalendarEventDTO(id: title, calendarId: "work", title: title, startMillis: start, endMillis: start + 3_600_000, allDay: false)
        }
        // 0:00〜翌 0:00 の予定は、12時間表示でも「終日」と出る
        let midnight = Calendar.current.startOfDay(for: noon.addingTimeInterval(86_400))
        let nextMidnight = try XCTUnwrap(Calendar.current.date(byAdding: .day, value: 1, to: midnight))
        let wholeDay = CalendarEventDTO(
            id: "引っ越し", calendarId: "work", title: "引っ越し", startMillis: Int64(midnight.timeIntervalSince1970 * 1000),
            endMillis: Int64(nextMidnight.timeIntervalSince1970 * 1000), allDay: false)
        engine.store.setLastEvents(events + [wholeDay], importedAtMillis: Engine.nowMillis)
        _ = engine.store.upsertAlarm(StandaloneAlarmDTO(hour: 6, minute: 30, label: "起きる", repeatMode: "ONCE"))
        engine.store.addExtraReminderOffset(1530)
        let shown = events.map { DisplayEvent(event: $0, calendarName: "仕事", calendarColor: 0, muted: false, effectiveMinutes: 0) }
        for (suffix, type) in [("normal", DynamicTypeSize.large), ("large-text", .accessibility2)] {
            try await shoot("date-agenda-\(suffix)", AgendaView().dynamicTypeSize(type), width: 360)
            try await shoot("date-alarms-\(suffix)", AlarmsView().dynamicTypeSize(type), width: 360)
            try await shoot(
                "date-detail-\(suffix)", EventDetailSheet(display: shown[1]).dynamicTypeSize(type), width: 360)
            try await shoot("date-timeline-\(suffix)", ScrollViewReader { proxy in
                ScrollView {
                    DayTimelineViewIOS(date: noon, events: shown, calendarColor: { _ in .blue }, onSelect: { _ in }, pageScroll: proxy)
                }
            }.dynamicTypeSize(type), width: 360)
            try await shoot(
                "date-three-day-\(suffix)",
                ThreeDayColumnsView(startDate: Date(), events: shown, calendarColor: { _ in .blue }, onSelect: { _ in }).dynamicTypeSize(type),
                width: 360, height: 400)
            try await shoot("settings-top-\(suffix)", SettingsView().dynamicTypeSize(type), width: 360, height: 2000)
            try await shoot("settings-calendars-\(suffix)", settingsSection(.calendars).dynamicTypeSize(type), width: 360, height: 2000)
            for mode in ["WEEKLY", "INTERVAL_DAYS"] {
                let alarm = StandaloneAlarmDTO(hour: 6, minute: 30, daysOfWeek: ["MONDAY"], label: "起きる", repeatMode: mode)
                // 320pt は、画面表示を拡大した iPhone の幅 (#204)
                try await shoot("alarm-edit-\(mode)-\(suffix)", AlarmEditView(alarm: alarm, isNew: false).dynamicTypeSize(type), width: 320)
            }
            let log = [("MISSED", "朝の打ち合わせ"), ("DISMISS", "買い物")].enumerated().map { i, row in
                AuditEntry(id: Int64(i), atMillis: shown[0].event.startMillis, type: row.0, detail: "", title: row.1)
            }
            try await shoot("date-ring-log-\(suffix)", VStack { ForEach(log) { RingLogRow(entry: $0) } }.padding().dynamicTypeSize(type),
                            width: 360, height: 300)
            try await shoot("date-missed-\(suffix)", NavigationStack { MissedAlarmsView(records: [log[0]]) }.dynamicTypeSize(type),
                            width: 360, height: 500)
            try await shoot("settings-reminder-\(suffix)", ExtraReminderSheet(existing: [], palette: .amber, onAdd: { _ in }).dynamicTypeSize(type), width: 360)
        }
    }

    /// 予定の画面の ↻ と下の知らせ (#222)
    func testManualSyncFeedback() async throws {
        let messages: [(String, LocalizedStringResource)] = [
            ("done", "取り込み直しました。アラームを更新しました。"), ("same", "取り込み直しました。変更はありません。"),
            ("refused", "予約できなかったアラームがあります。"),
            ("refused-permission", "予約できなかったアラームがあります。許可を確かめてください。"), ("no-permission", "カレンダーの許可が無いので、予定を取り込めません。"),
            ("slow", "取り込みに時間がかかっています。終わったら知らせます。"),
            ("test-ring-refused", TestRingButton.refusedMessage), ("test-ring-failed", TestRingButton.failedMessage),
        ]
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("agenda-sync-idle-\(suffix)", AgendaView(), width: 320, style: style)
            for (state, message) in messages {
                let toast = ToastCenter(visible: .seconds(60))
                toast.show(message)
                try await shoot("toast-\(state)-\(suffix)", ToastView(center: toast), width: 320, height: 160, style: style)
                try await shoot(
                    "toast-\(state)-large-text-\(suffix)",
                    ToastView(center: toast).dynamicTypeSize(.accessibility2), width: 320, height: 320, style: style)
            }
            let overSheet = ToastCenter(visible: .seconds(60))
            overSheet.show("取り込み直しました。変更はありません。")
            try await shoot("toast-over-sheet-\(suffix)", ExtraReminderSheet(existing: [], palette: .amber, onAdd: { _ in }).showsToast(overSheet), width: 320, style: style)
            for (size, type) in [("normal", DynamicTypeSize.large), ("large-text", .accessibility2)] {
                // NOTE: 高さは、半分の高さで出るシートに合わせる
                try await shoot(
                    "toast-over-permission-\(size)-\(suffix)",
                    PermissionAskSheet(permission: .notify, retry: false, needsSettings: false, palette: .indigo) { _ in }
                        .showsToast(overSheet, at: .top).dynamicTypeSize(type),
                    width: 320, height: 426, style: style)
                try await shoot(
                    "toast-over-ready-\(size)-\(suffix)",
                    ReadySheet(palette: .indigo, onTest: {}, onClose: {}).showsToast(overSheet, at: .top).dynamicTypeSize(type),
                    width: 320, height: 426, style: style)
            }
            for phase in [ManualSyncStatus.Phase.idle, .running] {
                try await shoot(
                    "sync-button-\(phase)-\(suffix)", SyncButton(status: ManualSyncStatus(phase: phase)) {},
                    width: 120, height: 120, style: style)
            }
        }
    }

    /// タイマーの分の選択とラップ (#415)、狭い幅の「○分前」の札 (#331)、題の無い記録 (#312)
    func testTimerAndNarrowRows() async throws {
        let laps: [TimeInterval] = [372.4, 301.25, 243.08, 181.9, 122.33, 61.07]
        let start = Int64(Date().addingTimeInterval(3600).timeIntervalSince1970 * 1000)
        let rows = VStack(spacing: 0) {
            ForEach([("定例ミーティング", "仕事", 10), ("歯科検診", "", 0), ("買い物", "", 15)], id: \.0) { title, calendar, minutes in
                let event = CalendarEventDTO(id: title, calendarId: "work", title: title, startMillis: start, endMillis: start + 3_600_000, allDay: false)
                EventRow(ev: DisplayEvent(event: event, calendarName: calendar, calendarColor: 0, muted: false, effectiveMinutes: minutes),
                         calendarColor: AppPalette.amber.accent) { _ in }
            }
        }
        .background(NightTheme.nightSurface)
        .frame(maxHeight: .infinity, alignment: .top)
        let missed = MissedAlarmsView(records: [
            AuditEntry(id: 1, atMillis: start, type: "MISSED", detail: ""),
            AuditEntry(id: 2, atMillis: start, type: "MISSED", detail: "", title: "会議"),
        ])
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("timer-\(suffix)", TimerView(), style: style)
            // 選んだ「5分」(5番目の行) が、ホイールの真ん中に来ている
            let row = MinuteWheel.rowHeight
            XCTAssertEqual(wheelOffsets(height: row * 3, in: try XCTUnwrap(window)), [row * 4], suffix)
            // 20分が登録済みなので、知らせが出て「追加」を押せない形になる
            try await shoot("extra-reminder-duplicate-\(suffix)", ExtraReminderSheet(existing: [20], palette: .amber, onAdd: { _ in }), width: 390, height: 400, style: style)
            try await shoot("extra-reminder-\(suffix)", ExtraReminderSheet(existing: [], palette: .amber, onAdd: { _ in }), width: 390, height: 380, style: style)
            try await shoot("stopwatch-\(suffix)", TimerView(mode: .stopwatch), style: style)
            try await shoot("stopwatch-laps-\(suffix)", StopwatchFace(laps: laps), height: 640, style: style)
            try await shoot("event-row-narrow-\(suffix)", rows, width: 320, height: 260, style: style)
            try await shoot("missed-no-title-\(suffix)", NavigationStack { missed }, width: 360, height: 420, style: style)
        }
    }

    /// 権限の画面では下タブを隠し、戻ると出す (#409)
    func testTabBarOnPushedPermissions() async throws {
        try enableAccessibilityTree()
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            let frame = NightTabFrame(tab: .constant(3), accent: AppPalette.indigo.accent, toast: ToastCenter()) { SettingsView() }
            try await shoot("tab-bar-root-\(suffix)", frame, width: 360, height: 780, style: style)
            let root = try XCTUnwrap(window)
            XCTAssertNotNil(accessibilityNode(identified: "tab.settings", in: root), suffix)
            let title = String(localized: "権限画面を開く")
            let link = try XCTUnwrap(accessibilityNode(in: root) { $0.accessibilityLabel?.contains(title) == true }, suffix)
            XCTAssertTrue(link.accessibilityActivate(), suffix)
            try await Task.sleep(nanoseconds: 1_500_000_000)
            XCTAssertNil(accessibilityNode(identified: "tab.settings", in: root), suffix)
            try drawWindow("tab-bar-pushed-\(suffix)")
        }
    }

    /// 端末の外からの試験が部品を探す名前 (#353 #351)
    func testAccessibilityIdentifiers() async throws {
        try enableAccessibilityTree()
        let tabs = NightTabFrame(tab: .constant(1), accent: AppPalette.amber.accent, toast: ToastCenter()) { Color.clear }
        try await shoot("identifier-tab-bar", tabs)
        for id in ["tab.agenda", "tab.alarms", "tab.timer", "tab.settings"] {
            XCTAssertNotNil(accessibilityNode(identified: id, in: try XCTUnwrap(window)), id)
        }
        let ask = PermissionAskSheet(permission: .calendar, retry: false, needsSettings: false, palette: .amber) { _ in }
        try await shoot("identifier-ask", ask, width: 390, height: 426)
        for id in ["permission.cta", "permission.later"] {
            XCTAssertNotNil(accessibilityNode(identified: id, in: try XCTUnwrap(window)), id)
        }
    }

    /// 権限の画面の操作 (#349)。スイッチは押した許可だけを伝え、全部そろうとボタンを押せない
    func testPermissionsListActions() async throws {
        try enableAccessibilityTree()
        var toggled: [String] = []
        func list(_ alarm: PermissionState) -> PermissionsList {
            PermissionsList(states: [.calendar: .granted, .alarm: alarm, .notify: .granted], palette: .amber, onRequestAll: {},
                            onToggle: { toggled.append("\($0) \($1)") })
        }
        try await shoot("permissions-actions", list(.denied), height: 640)
        let alarm = NSLocalizedString(AppPermission.alarm.label, comment: "")
        let row = try XCTUnwrap(accessibilityNode(in: try XCTUnwrap(window)) { $0.accessibilityLabel?.hasPrefix(alarm) == true })
        XCTAssertTrue(row.accessibilityActivate())
        XCTAssertEqual(toggled, ["alarm true"])

        try await shoot("permissions-actions-granted", list(.granted), height: 640)
        let done = try XCTUnwrap(accessibilityNode(labeled: String(localized: "すべて許可済み"), in: try XCTUnwrap(window)))
        XCTAssertTrue(done.accessibilityTraits.contains(.notEnabled))
    }

    /// 許可を頼むシートと準備完了のシート (#351)。高さは、半分の高さで出るシートに合わせる
    func testAskSheets() async throws {
        func ask(_ permission: AppPermission, retry: Bool = false) -> PermissionAskSheet {
            PermissionAskSheet(permission: permission, retry: retry, needsSettings: false, palette: .amber) { _ in }
        }
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            for (name, sheet) in [("calendar", ask(.calendar)), ("alarm", ask(.alarm)), ("notify", ask(.notify)), ("retry", ask(.alarm, retry: true))] {
                try await shoot("ask-\(name)-\(suffix)", sheet, width: 390, height: 426, style: style)
            }
            try await shoot("ask-ready-\(suffix)", ReadySheet(palette: .amber, onTest: {}, onClose: {}), width: 390, height: 426, style: style)
        }
        try await shoot("ask-large-text-end", ask(.calendar).dynamicTypeSize(.accessibility5), width: 390, height: 426, scrolledToEnd: true)
    }

    /// 権限の画面 (#349)。1つ足りない形と、全部そろった形
    func testPermissionsList() async throws {
        func list(_ alarm: PermissionState) -> some View {
            NavigationStack {
                PermissionsList(states: [.calendar: .granted, .alarm: alarm, .notify: .granted], palette: .amber, onRequestAll: {}, onToggle: { _, _ in })
                    .navigationTitle(Text("権限")).navigationBarTitleDisplayMode(.inline)
            }
        }
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("permissions-missing-\(suffix)", list(.denied), height: 640, style: style)
            try await shoot("permissions-granted-\(suffix)", list(.granted), height: 640, style: style)
        }
        try await shoot("permissions-large-text", list(.denied).dynamicTypeSize(.accessibility3), width: 320, height: 1100)
    }

    /// 鳴らない行の下の段に出る理由 (#334)
    func testSilenceReasonRows() async throws {
        let start = Int64(Date().addingTimeInterval(3600).timeIntervalSince1970 * 1000)
        let rows = VStack(spacing: 0) {
            ForEach(SilenceReason.allCases, id: \.self) { reason in
                let event = CalendarEventDTO(id: reason.rawValue, calendarId: "work", title: "定例ミーティング", startMillis: start, endMillis: start + 3_600_000, allDay: false)
                EventRow(ev: DisplayEvent(event: event, calendarName: "仕事", calendarColor: 0, muted: true, effectiveMinutes: 0, silenceReason: reason),
                         calendarColor: AppPalette.amber.accent) { _ in }
            }
        }
        .background(NightTheme.nightSurface)
        .frame(maxHeight: .infinity, alignment: .top)
        try await shoot("silence-reason-light", rows, width: 360, height: 760)
        try await shoot("silence-reason-dark", rows, width: 360, height: 760, style: .dark)
        try await shoot("silence-reason-large-text", rows.dynamicTypeSize(.accessibility2), width: 360, height: 2000)
    }

    /// 下タブの4つを選んだ形と、いちばん下まで送った中身 (#353)
    func testTabBarOnEveryTab() async throws {
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            for (index, name) in ["agenda", "alarms", "timer", "settings"].enumerated() {
                let frame = NightTabFrame(tab: .constant(index), accent: AppPalette.amber.accent, toast: ToastCenter()) {
                    switch index {
                    case 0: AgendaView()
                    case 1: AlarmsView()
                    case 2: TimerView()
                    default: SettingsView()
                    }
                }
                try await shoot("tab-\(name)-\(suffix)", frame, style: style, scrolledToEnd: index == 3)
            }
        }
    }

    /// 日付の見出しと、鳴らせなかった知らせから原因の画面へ進む形 (#404)
    func testDayHeadersAndMissedBanner() async throws {
        engine.store.setCalendars([CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0)])
        engine.store.setShowWeekNumbers(true)
        let noon = try XCTUnwrap(Calendar.current.date(bySettingHour: 12, minute: 0, second: 0, of: Date()))
        engine.store.setLastEvents([(0, "定例"), (1, "歯科検診"), (3, "買い物")].map { days, title in
            let start = Int64(noon.addingTimeInterval(TimeInterval(days * 86_400)).timeIntervalSince1970 * 1000)
            return CalendarEventDTO(id: title, calendarId: "work", title: title, startMillis: start, endMillis: start + 3_600_000, allDay: false)
        }, importedAtMillis: Engine.nowMillis)
        engine.store.audit("MISSED", "", atMillis: Engine.nowMillis - 3_600_000)
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("agenda-days-\(suffix)", AgendaView(), width: 360, height: 1000, style: style)
            try await shoot("diagnostics-missed-\(suffix)", NavigationStack { DiagnosticsView() }, height: 1300, style: style)
        }
        try await shoot("agenda-days-large-text", AgendaView().dynamicTypeSize(.accessibility2), width: 320, height: 1300)
    }

    /// 板の予定の列 (#339)。切り替えの先は AgendaView の中の状態なので、月・3日・時間軸はそれぞれの部品を描く
    func testAgendaBoardColumns() async throws {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: Date())
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("board-empty-\(suffix)", AgendaView(), width: 360, height: 740, style: style)
        }
        engine.store.setCalendars([
            CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0xFF8AB4F8),
            CalendarSource(id: "home", name: "プライベート", accountName: "home@example.com", color: 0xFFF4A3B5),
        ])
        func event(_ title: String, _ calendarId: String, day: Int, from: Double, hours: Double, place: String = "") throws -> CalendarEventDTO {
            let base = try XCTUnwrap(calendar.date(byAdding: .day, value: day, to: today)).addingTimeInterval(from * 3600)
            let start = Int64(base.timeIntervalSince1970 * 1000)
            return CalendarEventDTO(id: title, calendarId: calendarId, title: title, location: place,
                                    startMillis: start, endMillis: start + Int64(hours * 3_600_000), allDay: false)
        }
        // NOTE: 終わった予定は一覧に出ないので、流す時刻に左右されないよう明日の予定で並べる
        let events = try [
            event("定例ミーティング", "work", day: 1, from: 9, hours: 1, place: "会議室A"),
            event("歯医者", "home", day: 1, from: 13.5, hours: 0.5),
            event("ジム", "home", day: 1, from: 18, hours: 1, place: "駅前ジム"),
            event("出張の準備", "work", day: 2, from: 10, hours: 2, place: "大阪"),
        ]
        engine.store.setLastEvents(events, importedAtMillis: Engine.nowMillis)
        engine.store.replaceOverride(instanceKey: events[2].instanceKey, with: EventOverrideDTO(action: EventAction.mute.rawValue))
        // 板の行と同じ「10分前 +1」「30分前」
        engine.store.replaceOverride(instanceKey: events[0].instanceKey, with: EventOverrideDTO(minutesBefore: 10, extraOffsets: [5]))
        engine.store.replaceOverride(instanceKey: events[1].instanceKey, with: EventOverrideDTO(minutesBefore: 30))
        await engine.resync(reason: "screen shot")
        let shown = engine.store.displayEvents(nowMillis: Engine.nowMillis)
        XCTAssertEqual(shown.prefix(2).map(\.effectiveMinutes), [10, 30])
        XCTAssertEqual(shown.prefix(2).map(\.extraCount), [1, 0])
        let tomorrow = try XCTUnwrap(calendar.date(byAdding: .day, value: 1, to: today))
        let color = { (ev: DisplayEvent) in Color(argb: ev.calendarColor) }
        let detail = try XCTUnwrap(shown.first)
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            func page<V: View>(_ content: V) -> some View {
                content.padding(16).frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top).background(NightTheme.nightBg)
            }
            try await shoot("board-list-\(suffix)", AgendaView(), width: 360, height: 740, style: style)
            try await shoot("board-month-\(suffix)", page(MonthGridView(
                month: tomorrow, events: shown, focusDate: .constant(tomorrow), calendarColor: color, onSelect: { _ in })),
                            width: 360, height: 600, style: style)
            try await shoot("board-three-day-\(suffix)", page(ThreeDayColumnsView(
                startDate: today, events: shown, calendarColor: color, onSelect: { _ in })), width: 360, height: 400, style: style)
            try await shoot("board-timeline-\(suffix)", ScrollViewReader { proxy in
                ScrollView {
                    DayTimelineViewIOS(date: tomorrow, events: shown, calendarColor: color, onSelect: { _ in }, pageScroll: proxy).padding(.horizontal, 16)
                }
                .background(NightTheme.nightBg)
            }, width: 360, height: 1200, style: style)
            try await shoot("board-timeline-now-\(suffix)", ScrollViewReader { proxy in
                ScrollView {
                    DayTimelineViewIOS(date: today, events: shown, calendarColor: color, onSelect: { _ in }, pageScroll: proxy).padding(.horizontal, 16)
                }
                .background(NightTheme.nightBg)
            }, width: 360, height: 500, style: style)
            let nears: [(minute: Int, size: String, type: DynamicTypeSize)] = [
                (54, "normal", .large), (66, "normal", .large), (78, "normal", .large),
                (66, "large-text", .accessibility2), (78, "large-text", .accessibility2),
            ]
            let shorter = try [event("四十五分", "work", day: 1, from: 6, hours: 0.75), event("三十分", "home", day: 1, from: 7, hours: 0.5)]
                .map { DisplayEvent(event: $0, calendarName: "仕事", calendarColor: 0xFF8FB4F0, muted: false, effectiveMinutes: 0) }
            for (minute, size, type) in nears {
                try await shoot("timeline-now-near-\(minute)-\(size)-\(suffix)", ScrollViewReader { proxy in
                    DayTimelineViewIOS(date: tomorrow, events: shown + shorter, calendarColor: color, onSelect: { _ in }, pageScroll: proxy,
                                       clock: { _ in calendar.startOfDay(for: tomorrow).addingTimeInterval(Double(minute) * 60) })
                        .padding(.horizontal, 16)
                        .background(NightTheme.nightBg)
                }.dynamicTypeSize(type), width: 360, height: 1200, style: style)
            }
            try await shoot("board-detail-\(suffix)", EventDetailSheet(display: detail)
                .background(NightTheme.nightSurface), width: 360, height: 600, style: style)
        }
    }

    /// 板のアラームのタブと編集の列 (#341)
    func testAlarmsBoardColumns() async throws {
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("board-alarms-empty-\(suffix)", AlarmsView(), width: 360, height: 740, style: style)
        }
        let weekdays: Set<String> = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY"]
        let wake = StandaloneAlarmDTO(hour: 7, minute: 0, daysOfWeek: weekdays, label: "起床", repeatMode: "WEEKLY")
        var trash = StandaloneAlarmDTO(hour: 8, minute: 30, daysOfWeek: ["TUESDAY", "FRIDAY"], label: "ゴミ出し", repeatMode: "WEEKLY")
        trash.exceptions = [AlarmEditView.dateKey(Date().addingTimeInterval(20 * 86_400))]
        let pill = StandaloneAlarmDTO(enabled: false, hour: 22, minute: 30, label: "薬", repeatMode: "ONCE")
        for alarm in [wake, trash, pill] { _ = engine.store.upsertAlarm(alarm) }
        await engine.resync(reason: "screen shot")
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("board-alarms-\(suffix)", AlarmsView(), width: 360, height: 740, style: style)
            try await shoot("board-alarm-edit-\(suffix)", AlarmEditView(alarm: trash, isNew: false), width: 360, height: 740, style: style)
            // WHY: 中身が 740 より長いので、送らずに下まで入る高さで撮る
            try await shoot("board-alarm-edit-whole-\(suffix)", AlarmEditView(alarm: trash, isNew: false), width: 360, height: 1100, style: style)
        }
    }

    func testSettingsThemeMark() async throws {
        for theme in ["default", "indigo"] {
            engine.store.setThemeId(theme)
            for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
                try await shoot("settings-theme-\(theme)-\(suffix)", settingsSection(.appearance), style: style)
            }
        }
    }

    /// 次のアラーム欄に時刻が出ている形と、週番号・次のアラーム欄を両方消した形 (#316 の p151 列2・3)
    func testAgendaNextAlarmColumns() async throws {
        let tomorrow = try XCTUnwrap(Calendar.current.date(byAdding: .day, value: 1, to: Calendar.current.startOfDay(for: Date())))
        let events = [(1, 9.0, "定例ミーティング"), (1, 13.5, "歯医者"), (9, 10.0, "健康診断")].map { day, hour, title in
            let start = Int64(tomorrow.timeIntervalSince1970 * 1000) + Int64((Double(day - 1) * 24 + hour) * 3_600_000)
            return CalendarEventDTO(id: title, calendarId: "work", title: title, startMillis: start, endMillis: start + 3_600_000, allDay: false)
        }
        let work = CalendarSource(id: "work", name: "仕事", accountName: "work@example.com", color: 0xFF8AB4F8)
        engine = makeEngine(FakeScheduler(), calendar: ScreenShotCalendar(source: [work], shown: events))
        await engine.resync(reason: "screen shot")
        let next = try XCTUnwrap(engine.store.state.scheduled.values.map(\.instance).min { $0.triggerAtMillis < $1.triggerAtMillis })
        XCTAssertEqual(next.title, "定例ミーティング")
        // NOTE: 試験の端末には許可が無く、画面では「許可が足りない」が出る。許可がそろった形は欄だけを描く
        let ready = RingStatusSummary(missingPermissions: 0, recentMissed: 0, hasNextAlarm: true)
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            for (name, on) in [("on", true), ("off", false)] {
                engine.store.setShowWeekNumbers(on)
                engine.store.setShowNextEvent(on)
                try await shoot("board-next-\(name)-\(suffix)", AgendaView(), width: 360, height: 740, style: style)
                try await shoot("board-next-card-\(name)-\(suffix)", AgendaNextAlarmCard(
                    instance: next, accent: AppPalette.byId(engine.store.state.themeId).accent, status: ready, showEvent: on)
                    .padding(16).frame(maxWidth: .infinity, maxHeight: .infinity).background(NightTheme.nightBg),
                                width: 360, height: 180, style: style)
            }
        }
    }

    func testRemovedTitleWordsNotice() async throws {
        let words = RemovedTitleWords(alwaysCodes: ["面接"], neverCodes: ["ランチ"])
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("removed-title-words-\(suffix)", SettingsView().removedTitleWordsAlert(words) {}, style: style)
        }
    }

    func testNextAlarmWidget() async throws {
        // NOTE: 撮るたびに絵が変わらないよう、時刻は決めておく
        let alarm: Int64 = 1_798_419_600_000
        let imported = alarm - 86_400_000
        let entries = [
            ("alarm", NextAlarmEntry(date: .now, title: "定例ミーティング", triggerAtMillis: alarm, importedAtMillis: imported)),
            ("none", NextAlarmEntry(date: .now, title: "", triggerAtMillis: 0, importedAtMillis: imported)),
            ("not-imported", NextAlarmEntry(date: .now, title: "", triggerAtMillis: 0)),
        ]
        let plugIn = try XCTUnwrap(Bundle.main.builtInPlugInsURL?.appendingPathComponent("CalendarAlarmWidget.appex"))
        let english = try XCTUnwrap(Bundle(url: plugIn)?.url(forResource: "en", withExtension: "lproj").flatMap(Bundle.init(url:)))
        // NOTE: 元の言葉が日本語なので、訳を持たない試験の入れ物を渡すと日本語のまま出る
        let languages = [("en", "en_US", english), ("ja", "ja_JP", Bundle(for: ScreenShotTests.self))]
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            for (language, locale, bundle) in languages {
                for (name, entry) in entries {
                    // NOTE: 158 は 393 幅の iPhone の小さいウィジェットの大きさ。ホーム画面の外では OS が余白と下地を付けないので、同じ物をここで敷く
                    let shown = WidgetView(entry: entry, bundle: bundle)
                        .padding(16)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .background(.fill.tertiary)
                        .background(Color(uiColor: .systemBackground))
                        .ignoresSafeArea()
                        .environment(\.locale, Locale(identifier: locale))
                    try await shoot("widget-\(name)-\(language)-\(suffix)", shown, width: 158, height: 158, style: style)
                }
            }
        }
    }

    func testToggleStates() async throws {
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            for palette in [AppPalette.amber, .indigo] {
                let states = VStack(spacing: 24) {
                    ForEach([true, false], id: \.self) { enabled in
                        ForEach([false, true], id: \.self) { on in
                            Toggle("\(on ? "ON" : "OFF")\(enabled ? "" : " disabled")", isOn: .constant(on))
                                .toggleStyle(NightToggleStyle(palette: palette, showsLabel: true))
                                .disabled(!enabled)
                        }
                    }
                }
                .padding(16)
                .background(NightTheme.nightSurface)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
                .background(NightTheme.nightBg)
                try await shoot("toggle-\(palette.rawValue)-\(suffix)", states, height: 320, style: style)
            }
            try await shoot("toggle-permissions-\(suffix)", NavigationStack { PermissionsView() }, style: style)
            try await shoot(
                "toggle-permissions-large-text-\(suffix)",
                NavigationStack { PermissionsView() }.dynamicTypeSize(.accessibility2), height: 1300, style: style
            )
        }
    }

    func testDiagnosticsCapacityWait() async throws {
        engine = makeEngine(CapacityFakeScheduler())
        try await shoot("diagnostics-no-wait", NavigationStack { DiagnosticsView() }, height: 1300)
        let through = Int64(Date().addingTimeInterval(6 * 86_400).timeIntervalSince1970 * 1000)
        engine.store.setCapacityWait(CapacityWait(count: 3, reservedThroughMillis: through))
        engine.store.audit("FIRED", "朝の打ち合わせ", atMillis: through - 7 * 86_400_000)
        try await shoot("diagnostics-wait-light", NavigationStack { DiagnosticsView() }, height: 1300)
        try await shoot("diagnostics-wait-dark", NavigationStack { DiagnosticsView() }, height: 1300, style: .dark)
        engine.store.setCapacityWait(CapacityWait(count: 3, reservedThroughMillis: nil))
        try await shoot("diagnostics-wait-unknown", NavigationStack { DiagnosticsView() }, height: 1300)
        engine.store.setCapacityWait(CapacityWait(count: 3, reservedThroughMillis: nil, nearerIsWaiting: true))
        try await shoot("diagnostics-wait-nearer", NavigationStack { DiagnosticsView() }, height: 1300)
    }

    func testDiagnosticShare() async throws {
        engine.store.audit("MISSED", "打ち合わせ @10/28 09:00", atMillis: Engine.nowMillis - 3_600_000)
        let report = SharedDomain.diagnosticReport(DiagnosticShare.collect(
            state: engine.store.state, items: [DiagnosisItem(id: "calendar", state: .ok, title: "", detail: "", fix: nil)],
            ringStatus: RingStatusSummary(missingPermissions: 0, recentMissed: 1, hasNextAlarm: false),
            usesRealAlarms: true, nowMillis: Engine.nowMillis))
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("diagnostic-share-\(suffix)", DiagnosticShareSheet(report: report), style: style)
        }
        try await shoot("diagnostic-share-failed", DiagnosticShareSheet(report: nil), height: 400)
        try await shoot("diagnostic-share-row", NavigationStack { DiagnosticsView() }, height: 1300, scrolledToEnd: true)
    }

    func testMuteAllBannerAndNextRingDay() async throws {
        let calendar = Calendar.current
        let past = calendar.dateComponents([.hour, .minute], from: Date().addingTimeInterval(-2 * 3600))
        let names = ["SUNDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"]
        let tomorrow = names[calendar.component(.weekday, from: Date()) % 7]
        let inThreeDays = names[(calendar.component(.weekday, from: Date()) + 2) % 7]
        _ = engine.store.upsertAlarm(StandaloneAlarmDTO(
            hour: try XCTUnwrap(past.hour), minute: try XCTUnwrap(past.minute), label: "1回だけ", repeatMode: "ONCE"))
        _ = engine.store.upsertAlarm(StandaloneAlarmDTO(
            hour: 6, minute: 30, daysOfWeek: [tomorrow], label: "明日", repeatMode: "WEEKLY"))
        _ = engine.store.upsertAlarm(StandaloneAlarmDTO(
            hour: 7, minute: 0, daysOfWeek: [inThreeDays], label: "3日後", repeatMode: "WEEKLY"))
        _ = engine.store.upsertAlarm(StandaloneAlarmDTO(
            enabled: false, hour: 8, minute: 0, label: "オフ", repeatMode: "ONCE"))
        await engine.resync(reason: "screen shot")
        try await shoot("alarms-next-day-light", AlarmsView())
        try await shoot("alarms-next-day-dark", AlarmsView(), style: .dark)
        let next = try XCTUnwrap(engine.store.state.scheduled.values.map { $0.instance.triggerAtMillis }.min())
        for (name, notice) in [
            ("rings", AlarmSavedNotice.rings(NextRingDay.of(triggerAtMillis: next, nowMillis: Engine.nowMillis))),
            ("not-booked", AlarmSavedNotice.notBooked),
        ] {
            try await shoot("alarms-saved-\(name)", AlarmsView().overlay(alignment: .bottom) {
                SavedNoticeCapsule(text: notice.text) {}
            })
        }
        engine.store.setMuteAll(true)
        await engine.resync(reason: "screen shot")
        for (suffix, style) in [("light", UIUserInterfaceStyle.light), ("dark", .dark)] {
            try await shoot("alarms-muted-\(suffix)", AlarmsView(), style: style)
            try await shoot("agenda-muted-\(suffix)", AgendaView(), style: style)
            try await shoot("settings-muted-\(suffix)", SettingsView(), style: style)
        }
        // 帯の「解除」を押すと、設定が戻って帯が消える (#273)
        try enableAccessibilityTree()
        for (name, screen) in [("alarms", AnyView(AlarmsView())), ("agenda", AnyView(AgendaView()))] {
            engine.store.setMuteAll(true)
            try await shoot("\(name)-before-unmute", screen)
            let root = try XCTUnwrap(window)
            let unmute = String(localized: "解除")
            let button = try XCTUnwrap(accessibilityNode(labeled: unmute, in: root), name)
            XCTAssertTrue(button.accessibilityActivate(), name)
            try await Task.sleep(nanoseconds: 1_000_000_000)
            XCTAssertFalse(engine.store.state.muteAll, name)
            XCTAssertNil(accessibilityNode(labeled: unmute, in: root), name)
            try drawWindow("\(name)-after-unmute")
        }
    }
}
