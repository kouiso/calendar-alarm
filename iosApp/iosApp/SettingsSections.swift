import SwiftUI
import PhotosUI

/// 設定のトップに並べる入口 (板 ⑤ の列1, #211)。並びは宣言の順。Android の SettingsSection と同じ分け方
enum SettingsSection: String, CaseIterable, Hashable {
    case ringTimes, ringActions, ringTargets, calendars, snooze, sound, appearance

    func title(bundle: Bundle = .main) -> String {
        switch self {
        case .ringTimes: String(localized: "鳴らす時刻", bundle: bundle)
        case .ringActions: String(localized: "鳴らし方", bundle: bundle)
        case .ringTargets: String(localized: "鳴らす予定", bundle: bundle)
        // NOTE: 「カレンダー」の鍵は許可の行が使っていて、英語が単数になる
        case .calendars: String(localized: "カレンダー（設定の入口）", bundle: bundle)
        case .snooze: String(localized: "スヌーズ", bundle: bundle)
        case .sound: String(localized: "音", bundle: bundle)
        case .appearance: String(localized: "見た目", bundle: bundle)
        }
    }
}

enum InviteSummary { case acceptedOnly, all, none, some }

func inviteSummary(_ f: InviteFilter) -> InviteSummary {
    switch (f.accepted, f.tentative, f.needsAction, f.declined) {
    case (false, false, false, false): .none
    case (true, false, false, false): .acceptedOnly
    case (true, true, true, true): .all
    default: .some
    }
}

/// 入口に出す今の値。accountCount はアカウントのまとまりの数
@MainActor
func settingsSectionSummary(
    _ section: SettingsSection, state: Store.Persisted, accountCount: Int, bundle: Bundle = .main
) -> String {
    switch section {
    case .ringTimes:
        if state.followCalendarReminders { return String(localized: "カレンダーの通知どおり", bundle: bundle) }
        return state.defaultMinutesBefore == 0
            ? String(localized: "開始時", bundle: bundle)
            : String(localized: "\(state.defaultMinutesBefore)分前", bundle: bundle)
    case .ringActions:
        switch EventAction(rawValue: state.defaultStartAction) ?? .alarm {
        case .alarm: return String(localized: "アラーム（鳴らし方）", bundle: bundle)
        case .notify: return String(localized: "通知のみ", bundle: bundle)
        case .mute: return String(localized: "鳴らさない", bundle: bundle)
        }
    case .ringTargets:
        switch inviteSummary(state.inviteFilter) {
        case .acceptedOnly: return String(localized: "招待は出席だけ", bundle: bundle)
        case .all: return String(localized: "招待は全部", bundle: bundle)
        case .none: return String(localized: "招待は鳴らさない", bundle: bundle)
        case .some: return String(localized: "招待は一部", bundle: bundle)
        }
    case .calendars:
        return accountCount == 0 ? "—" : String(localized: "\(accountCount)アカウント", bundle: bundle)
    case .snooze:
        return String(localized: "\(state.defaultSnoozeMinutes)分", bundle: bundle)
    case .sound:
        return AlarmSoundLibrary.effectiveSound(state.alarmSoundFile) == nil
            ? String(localized: "標準の音", bundle: bundle) : String(localized: "選んだ音", bundle: bundle)
    case .appearance:
        return AppPalette.byId(state.themeId).name(bundle: bundle)
    }
}

/// 入口の一覧
struct SettingsEntriesCard: View {
    let state: Store.Persisted
    let accountCount: Int
    var bundle: Bundle = .main

    var body: some View {
        NightListCard {
            ForEach(SettingsSection.allCases, id: \.self) { section in
                if section != SettingsSection.allCases.first { NightDivider() }
                NavigationLink(value: section) {
                    row(title: section.title(bundle: bundle),
                        summary: settingsSectionSummary(section, state: state, accountCount: accountCount, bundle: bundle))
                }
                .buttonStyle(.plain)
                .accessibilityIdentifier("settings.entry.\(section.rawValue)")
            }
        }
    }

    private func row(title: String, summary: String) -> some View {
        let name = Text(verbatim: title).nightType(NightType.rowTitle).foregroundStyle(NightTheme.onNight)
        let value = Text(verbatim: summary).font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
        return HStack(spacing: 8) {
            // 大きい文字で題と値が1行に並ばない時は、値を下へ送る
            ViewThatFits(in: .horizontal) {
                HStack(spacing: 12) {
                    name
                    Spacer(minLength: 0)
                    value
                }
                VStack(alignment: .leading, spacing: 2) {
                    name
                    value
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            Image(systemName: "chevron.right").font(.system(size: 12)).foregroundStyle(NightTheme.muted)
                .accessibilityHidden(true)
        }
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
        .contentShape(Rectangle())
    }
}

/// 入口を押した先の画面 (#211)
struct SettingsSectionView: View {
    let section: SettingsSection
    /// WHY: 開いたカレンダーの行と畳んだアカウントは押さないと出ない。撮影の試験 (screen-shot-test) がその形を描けるよう、始めの状態を渡せるようにする
    var startsWithExpandedCalendar: String?
    var collapsedAccounts = ""

    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                switch section {
                case .ringTimes: RingTimesSettings()
                case .ringActions: RingActionSettings()
                case .ringTargets: RingTargetSettings()
                case .calendars:
                    CalendarSettings(startsWithExpandedCalendar: startsWithExpandedCalendar, collapsedAccounts: collapsedAccounts)
                case .snooze: SnoozeSettings()
                case .sound: SoundSettings()
                case .appearance: AppearanceSettings()
                }
            }
            .padding()
        }
        .background(Color(uiColor: .systemGroupedBackground))
        .navigationTitle(section.title())
        .navigationBarTitleDisplayMode(.inline)
        .hidesNightTabBar()
    }
}

private struct RingTimesSettings: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var toast: ToastCenter
    @State private var showExtraReminderSheet = false

    var body: some View {

        RingTimeSection(
            followCalendar: store.usesCalendarReminders,
            calendarOnly: store.state.followCalendarReminders,
            minutesBefore: store.state.defaultMinutesBefore,
            extraOffsets: store.state.extraReminderOffsets,
            palette: AppPalette.byId(store.state.themeId),
            startSilenced: RingTimePreview.silenced(action: store.state.defaultStartAction, muteAll: store.state.muteAll),
            reminderSilenced: RingTimePreview.silenced(action: store.state.defaultReminderAction, muteAll: store.state.muteAll),
            onFollowCalendarChange: { store.setImportEventReminders($0) },
            onCalendarOnly: { store.setFollowCalendarReminders(true) },
            onMinutesBeforeChange: { store.setDefaultMinutes($0) },
            onRemoveExtra: { store.removeExtraReminderOffset($0) },
            onAddExtra: { showExtraReminderSheet = true }
        )
        .sheet(isPresented: $showExtraReminderSheet) {
            ExtraReminderSheet(existing: store.state.extraReminderOffsets,
                               palette: AppPalette.byId(store.state.themeId)) { m in
                store.addExtraReminderOffset(m)
            }
            .showsToast(toast)
        }
    }
}

private struct RingActionSettings: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 16) {
                choice("予定の開始", saved: store.state.defaultStartAction) { store.setDefaultStartAction($0) }
                choice("「○分前」の通知", saved: store.state.defaultReminderAction) { store.setDefaultReminderAction($0) }
            }
        }
        legend
        overrides
        Card {
            VStack(spacing: 14) {
                // 止めた後に予定を確認する (#483)。予定のアラームを止めると予定名と残りを出し、
                // 「確認した」を押すまで2分おきに最大3回鳴り直す。切ると待っている鳴り直しも取り消す
                IconRow("checkmark.circle.fill") {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("止めた後に予定を確認する")
                            .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                        Text("予定のアラームを止めると予定名と開始までの残りを出し、「確認した」を押すまで2分おきに最大3回鳴り直します。目覚ましのアラームは変わりません")
                            .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                    Spacer()
                    Toggle("", isOn: Binding(
                        get: { store.state.confirmAfterStop },
                        set: { on in
                            store.setConfirmAfterStop(on)
                            if !on { Task { await engine.cancelStopConfirms() } }
                        }
                    )).labelsHidden()
                        .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                }
            }
        }
    }

    private var palette: AppPalette { AppPalette.byId(store.state.themeId) }

    /// 鳴らし方の3択と、どの時刻に効くかの見出し
    private func choice(_ title: LocalizedStringKey, saved: String, onSelect: @escaping (EventAction) -> Void) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            rowTitle(title).accessibilityAddTraits(.isHeader)
            EventActionPicker(current: EventAction(rawValue: saved) ?? .alarm, palette: palette, onSelect: onSelect)
        }
    }

    /// 3つの鳴らし方で何が起きるか (板 ⑤ の列3 の .prev)
    private var legend: some View {
        VStack(alignment: .leading, spacing: 8) {
            legendRow(.alarm, "全画面で鳴らす", palette.accent)
            legendRow(.notify, "通知だけ出す（全画面にはしない）", NightTheme.google)
            legendRow(.mute, "何もしない", NightTheme.muted)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(.vertical, 12).padding(.horizontal, 14)
        .background(NightTheme.raised, in: RoundedRectangle(cornerRadius: 16))
    }

    private func legendRow(_ action: EventAction, _ result: LocalizedStringKey, _ color: Color) -> some View {
        _FlowLayout(spacing: 8) {
            Text(action.label).font(NightTheme.font(13, weight: .semibold)).foregroundStyle(color)
            Text(result).font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
        }
        .accessibilityElement(children: .combine)
    }

    /// ここで選んだ鳴らし方を、カレンダーや予定ごとに変える場所の案内
    private var overrides: some View {
        NightListCard {
            NavigationLink(value: SettingsSection.calendars) {
                HStack(spacing: 8) {
                    overrideRow("カレンダーごとに変える", "設定の「カレンダー」で、行を開く")
                    Image(systemName: "chevron.right").font(.system(size: 12)).foregroundStyle(NightTheme.muted)
                        .accessibilityHidden(true)
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            NightDivider()
            overrideRow("予定ごとに変える", "予定画面で、予定を押す")
        }
    }

    private func overrideRow(_ title: LocalizedStringKey, _ note: LocalizedStringKey) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            rowTitle(title)
            Text(note).font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
        }
        .multilineTextAlignment(.leading)
        .fixedSize(horizontal: false, vertical: true)
        .padding(.vertical, 8)
        .frame(maxWidth: .infinity, minHeight: 56, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    private func rowTitle(_ key: LocalizedStringKey) -> some View {
        Text(key).nightType(NightType.rowTitle).foregroundStyle(NightTheme.onNight)
    }
}

private struct RingTargetSettings: View {
    @EnvironmentObject var store: Store

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 14) {
                // 招待予定フィルタ (複数選択)
                let f = store.state.inviteFilter
                VStack(alignment: .leading, spacing: 6) {
                    Text("どの返事の招待を鳴らすか").font(NightTheme.font(13, weight: .semibold))
                    Text("いくつでも選べます").font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                    MultiChips(
                        items: [InviteStatus.accepted, .tentative, .needsAction, .declined],
                        isOn: { s in
                            switch s {
                            case .accepted: return f.accepted
                            case .tentative: return f.tentative
                            case .needsAction: return f.needsAction
                            case .declined: return f.declined
                            }
                        },
                        onToggle: { s in store.toggleInviteStatus(s) },
                        label: { s in
                            switch s {
                            case .accepted: return "出席"
                            case .tentative: return "未定"
                            case .needsAction: return "未回答"
                            case .declined: return "辞退"
                            }
                        })
                }
                // 鳴らす予定の種類と「予定なし」を一か所でまとめて切り替える (#79)
                VStack(alignment: .leading, spacing: 6) {
                    Text("鳴らす予定の種類").font(NightTheme.font(13, weight: .semibold))
                    // iOS は予定の種類を OS から取れない。誕生日カレンダー以外はタイトルから推定する
                    Text("種類は予定のタイトルから推定します（誕生日カレンダーの予定は誕生日として扱います）。")
                        .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                    ForEach([EventType.event, .task, .absence, .focusTime, .workplace, .birthday], id: \.self) { t in
                        Toggle(t.label, isOn: Binding(
                            get: { store.state.eventTypeFilter.allows(t) },
                            set: { _ in store.toggleEventType(t) }
                        ))
                        .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId), showsLabel: true))
                        .font(NightTheme.font(13))
                    }
                    Toggle("「予定なし」にした予定", isOn: Binding(
                        get: { store.state.eventTypeFilter.free },
                        set: { v in store.setRingFree(v) }
                    ))
                    .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId), showsLabel: true))
                    .font(NightTheme.font(13))
                }
            }
        }
    }
}

private struct SnoozeSettings: View {
    @EnvironmentObject var store: Store
    private let snoozeOptions = [5, 10, 15]

    var body: some View {
        Card {
            VStack(spacing: 14) {
                // 何の設定か分かるよう見出しを付ける (#482)
                Text("いつものスヌーズ")
                    .font(NightTheme.font(13, weight: .semibold))
                    .frame(maxWidth: .infinity, alignment: .leading)
                IconRow("zzz") {
                    Chips(items: snoozeOptions, current: store.state.defaultSnoozeMinutes) { m in
                        store.setDefaultSnooze(m)
                    } label: { "\($0)分" }
                }
                PreviewLine(sample: "\(PreviewClock.clock(6 * 60 + 30)) に鳴ってスヌーズ",
                            result: "\(PreviewClock.clock(6 * 60 + 30 + store.state.defaultSnoozeMinutes)) にもう一度")
            }
        }
        Card {
            IconRow("list.bullet") {
                SnoozePresetSection(selected: store.state.snoozePresets) { store.toggleSnoozePreset($0) }
                Spacer(minLength: 0)
            }
        }
    }
}

private struct SoundSettings: View {
    @EnvironmentObject var store: Store

    var body: some View {
        Card {
            VStack(spacing: 14) {
                // アラーム音 (#101)。AlarmKit で指定できるのは音だけ。
                // 選ぶのは別の画面 (デザイン p147 の列2, #147)。ここは今の音の名前とその入口だけ
                NavigationLink {
                    AlarmSoundView()
                } label: {
                    IconRow("music.note") {
                        Text("アラーム音: \(AlarmSoundLibrary.displayName(file: store.state.alarmSoundFile, label: store.state.alarmSoundLabel))")
                            .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                            .lineLimit(1)
                        Spacer()
                        Image(systemName: "chevron.right").font(.system(size: 11)).foregroundStyle(NightTheme.muted)
                    }
                }
                // AlarmKit が受け付けない項目は、出来ないと画面に書く (Android にはある設定)
                Text("音量・だんだん大きくする・バイブは、iPhone の「サウンドと触覚」の設定に従います。iPhone のアラーム機能では、アプリから変えられるのは音だけです。")
                    .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
        }
        Card {
            // 全アラームの一括ミュート (通知・タイマーは止まらない)
            IconRow("bell.slash.fill") {
                Text("すべてのアラームをミュート")
                    .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                Spacer()
                Toggle("", isOn: Binding(
                    get: { store.state.muteAll },
                    set: { store.setMuteAll($0) }
                )).labelsHidden()
                    .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
            }
        }
    }
}

private struct AppearanceSettings: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var toast: ToastCenter
    @State private var photoItem: PhotosPickerItem?

    var body: some View {
        Card {
            VStack(spacing: 14) {
                // テーマ (10種の色スウォッチ)
                IconRow("paintpalette.fill") {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("テーマ").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                        ScrollView(.horizontal) {
                            HStack(spacing: 10) {
                                ForEach(AppPalette.allCases, id: \.self) { p in
                                    let sel = AppPalette.selected(forThemeId: store.state.themeId) == p
                                    Button { store.setThemeId(p.themeIdToSave) } label: {
                                        VStack(spacing: 3) {
                                            Circle()
                                                .fill(p.accent)
                                                .frame(width: 26, height: 26)
                                                .overlay {
                                                    if sel {
                                                        Image(systemName: "checkmark")
                                                            .font(.system(size: 11, weight: .bold))
                                                            .foregroundStyle(.white)
                                                    }
                                                }
                                            Text(p.label)
                                                .nightType(NightType.caption)
                                                .foregroundStyle(NightTheme.muted)
                                        }
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                        }
                        .scrollIndicators(.hidden)
                    }
                }
                // カスタム背景
                IconRow("photo.fill") {
                    Text(store.state.hasCustomBackground ? "背景: 設定済み" : "背景画像").font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    Spacer()
                    PhotosPicker(
                        selection: $photoItem,
                        matching: .images,
                        photoLibrary: .shared()
                    ) {
                        Text("選ぶ").font(NightTheme.font(13, weight: .medium)).foregroundStyle(NightTheme.indigo)
                            .frame(minWidth: 44, minHeight: 44)
                    }
                    .accessibilityLabel("背景画像を選ぶ")
                    .onChange(of: photoItem) { _, item in
                        guard let item else { return }
                        Task {
                            let message = await BackgroundPick.failure(
                                load: { try await item.loadTransferable(type: Data.self) },
                                isCurrent: { photoItem == item },
                                save: { store.setCustomBackground(data: $0) }
                            )
                            // WHY: 選んだままだと、同じ写真を選び直しても値が変わらず、やり直せない
                            if photoItem == item { photoItem = nil }
                            if let message { toast.show(message) }
                        }
                    }
                    if store.state.hasCustomBackground {
                        Button { store.setCustomBackground(data: nil) } label: {
                            Text("削除").font(NightTheme.font(13, weight: .medium)).foregroundStyle(NightTheme.muted)
                                .frame(minWidth: 44, minHeight: 44)
                        }
                        .accessibilityLabel("背景画像を削除")
                    }
                }
                // 週番号と週の始まり (旧版の「Show Calendar Week」「First day of week」, #106)
                IconRow("number") {
                    Text("予定一覧に週番号を出す")
                        .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    Spacer()
                    Toggle("", isOn: Binding(get: { store.state.showWeekNumbers },
                                             set: { store.setShowWeekNumbers($0) })).labelsHidden()
                        .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                }
                // 競合の「Show upcoming event」相当 (#151)
                IconRow("calendar.badge.clock") {
                    Text("メイン画面に次のアラームを出す")
                        .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    Spacer()
                    Toggle("", isOn: Binding(get: { store.state.showNextEvent },
                                             set: { store.setShowNextEvent($0) })).labelsHidden()
                        .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                }
                IconRow("calendar") {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("週の始まり")
                            .font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                        Chips(items: WeekDisplay.order(1), current: store.state.firstWeekday) { iso in
                            store.setFirstWeekday(iso)
                        } label: { LocalizedStringKey(WeekDisplay.label($0)) }
                        // 見た目のプレビュー (決定5): 月表示の曜日の並び
                        HStack(spacing: 0) {
                            ForEach(WeekDisplay.order(store.state.firstWeekday), id: \.self) { iso in
                                Text(WeekDisplay.label(iso))
                                    .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                                    .frame(maxWidth: .infinity)
                            }
                        }
                    }
                }
            }
        }
    }
}

/// 天気。入口に行き先が無いので設定のトップに置く
struct WeatherSettings: View {
    @EnvironmentObject var store: Store
    @EnvironmentObject var toast: ToastCenter
    @State private var weatherLocDraft = ""

    var body: some View {
        Card {
            VStack(spacing: 14) {
                IconRow("sun.max.fill") {
                    Text("天気を出す")
                        .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    Spacer()
                    Toggle("", isOn: Binding(get: { store.state.weatherEnabled },
                                             set: { store.setWeatherEnabled($0) })).labelsHidden()
                        .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                }
                // 天気地点 (空=天気UI非表示) + 表示先
                IconRow("location.fill") {
                    // 欄の名前 (#482)。空欄だと何を入れるか分からないため
                    Text("天気の地点")
                        .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    TextField("例: 東京", text: $weatherLocDraft)
                        .font(NightTheme.font(14))
                        .textFieldStyle(.roundedBorder)
                    Button {
                        store.setWeatherLocation(weatherLocDraft)
                        let cleared = weatherLocDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        toast.show(cleared ? "地点を消しました。この地点の天気は出しません。" : "地点を保存しました")
                    } label: {
                        Text("保存").font(NightTheme.font(13)).foregroundStyle(NightTheme.indigo)
                    }
                }
                IconRow("rectangle.topthird.inset.filled") {
                    // 何が変わるかを一行で添える (#482)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("ヘッダー").font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                        Text("予定の画面の上に、今日の天気を出します").font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                    }
                    Spacer()
                    Toggle("", isOn: Binding(get: { store.state.weatherHeaderEnabled },
                                              set: { store.setWeatherHeaderEnabled($0) })).labelsHidden()
                        .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                }
                IconRow("alarm.fill") {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("鳴動画面").font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                        Text("アラームが鳴っている画面に、天気を出します").font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                    }
                    Spacer()
                    Toggle("", isOn: Binding(get: { store.state.weatherOnAlarmScreen },
                                              set: { store.setWeatherOnAlarmScreen($0) })).labelsHidden()
                        .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                }
                // Open-Meteo の利用条件（CC-BY 4.0）が求める出典の表示。地点が空でも天気を切っていても出す（#448）
                Text("天気のデータ: Open-Meteo.com")
                    .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                    .underline()
                    .frame(maxWidth: .infinity, alignment: .leading)
                    .onTapGesture {
                        // CC-BY 4.0 の出典は提供元へのリンクを要求するのでタップで開けるようにする
                        if let url = URL(string: "https://open-meteo.com/") {
                            UIApplication.shared.open(url)
                        }
                    }
            }
        }
        .onAppear { weatherLocDraft = store.state.weatherLocation }
    }
}
