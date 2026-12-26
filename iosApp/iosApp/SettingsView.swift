import SwiftUI
import AVFoundation
import PhotosUI
import UniformTypeIdentifiers

/// 設定タブ: Android 版のアイコン主導UIと同構成。
/// どの行にも何の設定かを示す名前を付ける (#482)。
struct SettingsView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @EnvironmentObject var center: PermissionCenter
    @EnvironmentObject var manualSync: ManualSync
    @EnvironmentObject var toast: ToastCenter
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var expandedCal: String?
    @State private var showPerms = false
    @State private var showLog = false
    @State private var showRingLog = false
    /// 見逃しの24時間の窓を、設定を開いたままでも1分ごとに進める (予定画面と同じ)
    @State private var clockTick = Date()
    private static let minuteTimer = Timer.publish(every: 60, on: .main, in: .common).autoconnect()
    @State private var showImportHelp = false
    @State private var photoItem: PhotosPickerItem? = nil
    @State private var weatherLocDraft = ""
    @State private var showExtraReminderSheet = false

    /// 畳んだアカウント。形は AccountGrouping.collapsed が読む
    @SceneStorage("settings.collapsedAccounts") private var collapsedAccountsRaw = ""

    /// WHY: 開いたカレンダーの行と畳んだアカウントは押さないと出ない。撮影の試験 (screen-shot-test) がその形を描けるよう、始めの状態を渡せるようにする
    init(startsWithExpandedCalendar id: String? = nil, collapsedAccounts: String = "") {
        _expandedCal = State(initialValue: id)
        _collapsedAccountsRaw = SceneStorage(wrappedValue: collapsedAccounts, "settings.collapsedAccounts")
    }

    private let minutesOptions = [0, 5, 10, 15, 30]
    private let snoozeOptions = [5, 10, 15]
    /// -1 = 終日の予定を鳴らさない
    private let allDayOptions = [-1, 480, 540, 720]

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: 16) {

                    // 先頭: 鳴る時刻 (決定8, #121): Google の通知とアプリの時刻の両方で鳴ることを見せる
                    RingTimesCard(appMinutesBefore: store.state.defaultMinutesBefore,
                                  useCalendarReminders: store.state.importEventReminders,
                                  followCalendarReminders: store.state.followCalendarReminders)

                    // 鳴動の状態 (前の権限カード) と最近の鳴動記録 (#51 PR3)。#121 の完了条件で先頭は鳴る時刻なので、その直下に置く
                    ringStatusCard

                    // 既定値カード: 🔔タイミング / 😴スヌーズ / ☀天気
                    Card {
                        VStack(spacing: 14) {
                            // 何の設定か分かるよう見出しを付ける (#482)
                            Text("予定の何分前に鳴らすか")
                                .font(NightTheme.font(13, weight: .semibold))
                                .frame(maxWidth: .infinity, alignment: .leading)
                            let follow = store.state.followCalendarReminders
                            // 「カレンダーの通知どおり」: アプリの何分前は使わず、各予定のカレンダーの通知の時刻にだけ鳴らす (#482)。
                            // 名前が長く何分前と一列に並べると画面からはみ出すので、一つ上の行に置く
                            IconRow("calendar.badge.clock") {
                                Chips(items: [true], current: follow) { _ in
                                    store.setFollowCalendarReminders(true)
                                } label: { _ in "カレンダーの通知どおり" }
                            }
                            IconRow("bell.fill") {
                                // 通知どおりの間は、どの何分前も選んでいない見た目にする (押すと何分前へ戻る)
                                Chips(items: minutesOptions, current: follow ? -1 : store.state.defaultMinutesBefore) { m in
                                    store.setDefaultMinutes(m)
                                } label: { m in m == 0 ? "開始時" : "\(m)分前" }
                            }
                            if follow {
                                PreviewLine(sample: "\(PreviewClock.clock(9 * 60)) の予定",
                                            result: "\(PreviewClock.clock(9 * 60 - PreviewClock.sampleGoogleReminderMinutes)) に鳴る（5分前の通知の場合）",
                                            note: nil)
                                Text("各予定のカレンダーの通知の時刻にだけ鳴ります。通知の無い予定は開始時刻に鳴ります。カレンダーや予定ごとに「何分前」を選んだ物は、その時刻で鳴ります")
                                    .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .fixedSize(horizontal: false, vertical: true)
                            } else {
                                PreviewLine(sample: "\(PreviewClock.clock(9 * 60)) の予定",
                                            result: "\(PreviewClock.clock(9 * 60 - store.state.defaultMinutesBefore)) に鳴る",
                                            // 「カレンダーの通知設定を使う」を切ると通知の時刻では鳴らないので、注記も出さない
                                            note: store.state.importEventReminders ? "＋ カレンダーの通知（重なれば1回）" : nil)
                            }
                            Text("いつものスヌーズ")
                                .font(NightTheme.font(13, weight: .semibold))
                                .frame(maxWidth: .infinity, alignment: .leading)
                            IconRow("zzz") {
                                Chips(items: snoozeOptions, current: store.state.defaultSnoozeMinutes) { m in
                                    store.setDefaultSnooze(m)
                                } label: { "\($0)分" }
                            }
                            PreviewLine(sample: "\(PreviewClock.clock(6 * 60 + 30)) に鳴ってスヌーズ",
                                        result: "\(PreviewClock.clock(6 * 60 + 30 + store.state.defaultSnoozeMinutes)) にもう一度",
                                        note: nil)
                            IconRow("list.bullet") {
                                SnoozePresetSection(selected: store.state.snoozePresets) { store.toggleSnoozePreset($0) }
                                Spacer(minLength: 0)
                            }
                            IconRow("sun.max.fill") {
                                Text("天気を出す")
                                    .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                                Spacer()
                                Toggle("", isOn: Binding(get: { store.state.weatherEnabled },
                                                         set: { store.setWeatherEnabled($0) })).labelsHidden()
                                    .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                            }
                            // 全アラームの一括ミュート (通知・タイマーは止まらない)
                            IconRow("bell.slash.fill") {
                                Text("アラームをすべてミュート")
                                    .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                                Spacer()
                                Toggle("", isOn: Binding(
                                    get: { store.state.muteAll },
                                    set: { store.setMuteAll($0) }
                                )).labelsHidden()
                                    .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                            }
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

                    // 外観カード: テーマ10種 + 背景画像 + 天気地点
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
                                Text("背景画像").font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                                Spacer()
                                PhotosPicker(
                                    selection: $photoItem,
                                    matching: .images,
                                    photoLibrary: .shared()
                                ) {
                                    Image(systemName: "ellipsis")
                                        .font(.system(size: 16)).foregroundStyle(NightTheme.indigo)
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
                                        Image(systemName: "xmark")
                                            .font(.system(size: 13)).foregroundStyle(NightTheme.muted)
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
                            if !store.state.weatherLocation.isEmpty {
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
                    .onAppear {
                        weatherLocDraft = store.state.weatherLocation
                    }

                    // 予定ルールカード (既定アクション/招待フィルタ/リマインダー取込)
                    Card {
                        VStack(spacing: 14) {
                            DefaultActionRows()
                            // 招待予定フィルタ (複数選択)
                            IconRow("person.2.fill") {
                                let f = store.state.inviteFilter
                                VStack(alignment: .leading, spacing: 6) {
                                    Text("どの返事の招待を鳴らすか").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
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
                            // 予定側リマインダー取込 (既定ON: 元カレンダー通知の「何分前」で鳴らす)
                            IconRow("bell.badge.fill") {
                                VStack(alignment: .leading, spacing: 1) {
                                    Text("カレンダーの通知設定を使う")
                                        .font(NightTheme.font(13))
                                    Text("開始時刻の鳴動に加えて、予定の「○分前」通知時刻でも鳴らします。取得できない既定通知は既定値（\(store.state.defaultMinutesBefore)分前）として扱います")
                                        .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                                }
                                Spacer()
                                Toggle("", isOn: Binding(
                                    get: { store.state.importEventReminders },
                                    set: { store.setImportEventReminders($0) }
                                )).labelsHidden()
                                    .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                            }
                            // 全イベント共通の追加リマインダー (競合の Default Alarms, #143)。
                            // 日:時:分のホイールで登録。個別予定の設定で上書き可能
                            IconRow("bell.and.waveform.fill") {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text("全イベントへの追加リマインダー")
                                        .font(NightTheme.font(13))
                                    Text("全ての予定に共通で鳴らす時刻。同じ時刻は1回だけ鳴ります")
                                        .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                                    ScrollView(.horizontal) {
                                        HStack(spacing: 6) {
                                            ForEach(store.state.extraReminderOffsets, id: \.self) { m in
                                                Button {
                                                    store.removeExtraReminderOffset(m)
                                                } label: {
                                                    HStack(spacing: 3) {
                                                        Text(reminderOffsetLabel(m))
                                                        Image(systemName: "xmark.circle.fill")
                                                    }
                                                    .font(NightTheme.font(11))
                                                    .padding(.horizontal, 8).padding(.vertical, 4)
                                                    .background(NightTheme.nightSurface, in: Capsule())
                                                }
                                                .buttonStyle(.plain)
                                            }
                                            Button { showExtraReminderSheet = true } label: {
                                                Text("＋ 追加").font(NightTheme.font(11))
                                                    .padding(.horizontal, 8).padding(.vertical, 4)
                                                    .background(NightTheme.indigo.opacity(0.18), in: Capsule())
                                            }
                                            .buttonStyle(.plain)
                                        }
                                    }
                                }
                            }
                            .sheet(isPresented: $showExtraReminderSheet) {
                                ExtraReminderSheet(existing: store.state.extraReminderOffsets,
                                                   palette: AppPalette.byId(store.state.themeId)) { m in
                                    store.addExtraReminderOffset(m)
                                }
                                .showsToast(toast)
                            }
                        }
                    }

                    accountCards

                    // カレンダーの操作 (#218)。#205・#206 でカードが分かれても、カレンダーの欄の最後に置く
                    Card {
                        VStack(spacing: 0) {
                            CalendarActionRows(status: manualSync.status, onResync: {
                                manualSync.request { await engine.resyncOutcome(reason: "manual") }
                            }, onAbout: { showImportHelp = true })
                            #if DEBUG
                            // 検証用: デモ予定を端末カレンダーへ投入して即 resync
                            ActionRow(icon: "ladybug", title: "見本の予定を入れる（開発用）") {
                                _ = engine.reader.seedDemoEvents()
                                Task { await engine.resync(reason: "debug-seed") }
                            }
                            #endif
                        }
                    }

                    // 鳴動ログ (畳み)
                    Card {
                        VStack(alignment: .leading, spacing: 0) {
                            Button { showLog.toggle() } label: {
                                HStack {
                                    Image(systemName: "list.bullet").frame(width: 22).foregroundStyle(NightTheme.muted)
                                    Text("鳴動ログ")
                                        .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                                    Spacer()
                                    Text("直近 \(store.state.audit.count) 件")
                                        .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                                    Image(systemName: showLog ? "chevron.up" : "chevron.down")
                                        .font(.system(size: 12)).foregroundStyle(NightTheme.muted)
                                }
                            }
                            if showLog {
                                Divider().padding(.vertical, 8)
                                ForEach(store.state.audit.suffix(50).reversed()) { e in
                                    HStack {
                                        Text(DateText.dateTime(.shortDate, millis: e.atMillis)).font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                                        Text(e.type).font(NightTheme.font(11, weight: .medium)).foregroundStyle(NightTheme.indigo)
                                        Text(e.detail).font(NightTheme.font(11)).foregroundStyle(NightTheme.muted).lineLimit(1)
                                    }
                                    .padding(.vertical, 2)
                                }
                            }
                        }
                    }
                }
                .padding()
            }
            .background(Color(uiColor: .systemGroupedBackground))
            .alert("取り込みについて", isPresented: $showImportHelp) {
                Button("OK") {}
            } message: {
                Text("iPhone に登録したアカウントのカレンダーを全部読みます。予定の変更は、アプリを開いた時と開いている間に取り込みます。使っていない間は、iPhone が許した時に裏で取り込みます。すぐ反映したい時は「今すぐ取り込み直す」を押してください。iCloud や Microsoft（Outlook・Exchange）のアカウントは、iPhone の「設定」のカレンダーのアカウントから足します。")
            }
        }
    }

    // MARK: - 鳴動の状態カード (#51 PR3)

    /// 許可の1行。NOTE: 大きい文字で横に並べると、名前の幅が足りず「Notification / s」と単語の途中で割れる。
    /// その大きさでは状態を名前の下へ置く
    private func permissionRow(_ p: AppPermission, ok: Bool, needed: Bool) -> some View {
        let state = Text(ok ? "OK" : (needed ? "足りない" : "未許可"))
            .font(NightTheme.font(12, weight: .semibold))
            .foregroundStyle(ok ? NightTheme.statusOk : (needed ? NightTheme.statusWarn : NightTheme.muted))
        let stacked = typeSize.isAccessibilitySize
        return HStack {
            Image(systemName: p.icon).frame(width: 22).foregroundStyle(NightTheme.muted)
            VStack(alignment: .leading, spacing: 1) {
                Text(LocalizedStringKey(p.label)).font(NightTheme.font(13))
                if !ok && !needed {
                    Text(p.detail).font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                }
                if stacked { state }
            }
            Spacer()
            if !stacked { state }
        }
    }

    /// 設定の先頭「鳴動の状態」。前の権限カードをここへ移して名前を変えた。
    /// 予定画面と同じ1行の状態、許可の一覧、テストで鳴らす、最近の鳴動3件を1枚に置く。
    /// テストで鳴らすは全部 OK の時も押せる (前は足りない許可がある時しか開けず押せなかった)。
    private var ringStatusCard: some View {
        _ = clockTick
        let now = Engine.nowMillis
        // 通知で届く予定がこの先にある時だけ通知の許可も数える。予定画面と同じ予定の一覧から決める
        let notifyAhead = store.displayEvents(nowMillis: now).contains { $0.notifies }
        let missingCount = PermissionPlan.missingForRinging(center.states, notifyDeliveryAhead: notifyAhead,
                                                            alarmMirrorsNotify: !engine.usesRealAlarms)
        let status = RingStatusSummary(
            missingPermissions: missingCount,
            recentMissed: store.recentMissedCount(nowMillis: now),
            hasNextAlarm: store.state.nextBooked(after: now) != nil,
            allMuted: store.state.muteAll)
        let statusColor: Color = missingCount == 0 && status.recentMissed == 0 && !status.allMuted
            ? (status.hasNextAlarm ? NightTheme.statusOk : NightTheme.muted)
            : NightTheme.statusWarn
        let recent = RingHistory.newestFirst(store.state.ringHistory, limit: 3)
        return Card {
            VStack(alignment: .leading, spacing: 0) {
                Button { showPerms.toggle() } label: {
                    HStack(spacing: 12) {
                        Image(systemName: "checkmark.shield.fill").frame(width: 22).foregroundStyle(statusColor)
                        VStack(alignment: .leading, spacing: 2) {
                            Text("鳴動の状態").font(NightTheme.font(14, weight: .semibold)).foregroundStyle(.primary)
                            Text(status.line).font(NightTheme.font(13)).foregroundStyle(statusColor)
                                .multilineTextAlignment(.leading)
                        }
                        Spacer()
                        Image(systemName: showPerms ? "chevron.up" : "chevron.down")
                            .font(.system(size: 12)).foregroundStyle(NightTheme.muted)
                    }
                }
                .accessibilityLabel("鳴動の状態: \(status.line)")
                if showPerms {
                    Divider().padding(.vertical, 8)
                    VStack(spacing: 8) {
                        ForEach(AppPermission.allCases) { p in
                            let ok = center.states[p] == .granted
                            // 見出しの数と同じ規則で、鳴らすのに要る許可だけを「足りない」と赤く出す。
                            // 要らない許可 (通知だけで届く予約が無い時の通知) は、何に使うかを添えて灰色で出す
                            let needed = PermissionPlan.neededForRinging(p, notifyDeliveryAhead: notifyAhead,
                                                                         alarmMirrorsNotify: !engine.usesRealAlarms)
                            permissionRow(p, ok: ok, needed: needed)
                        }
                    }
                }
                // 権限画面はカードの開閉に関係なく入れるようにする。通知だけ断られている時も直せるように
                Divider().padding(.vertical, 8)
                NavigationLink {
                    PermissionsView()
                } label: {
                    HStack {
                        Image(systemName: "checkmark.shield").frame(width: 22).foregroundStyle(NightTheme.muted)
                        Text("権限画面を開く").font(NightTheme.font(13))
                            .multilineTextAlignment(.leading)
                        Spacer()
                        Image(systemName: "chevron.right").font(.system(size: 11)).foregroundStyle(NightTheme.muted)
                    }
                }
                // 鳴らなかった時の自己診断 (#104): 許可・集中モード・裏の更新・予約の状態をまとめて見る
                Divider().padding(.vertical, 8)
                NavigationLink {
                    DiagnosticsView()
                } label: {
                    HStack {
                        Image(systemName: "stethoscope").frame(width: 22).foregroundStyle(NightTheme.muted)
                        Text("鳴らない時の診断").font(NightTheme.font(13))
                            .multilineTextAlignment(.leading)
                        Spacer()
                        Image(systemName: "chevron.right").font(.system(size: 11)).foregroundStyle(NightTheme.muted)
                    }
                }
                Divider().padding(.vertical, 8)
                // 鳴らない時の最終確認: 10秒後に実際に鳴らして経路全体を確かめる。全部 OK の時も出す
                TestRingButton {
                    await engine.bookTimer(durationMillis: TestRingButton.delayMillis, label: String(localized: "テスト鳴動"))
                } onRefused: {
                    toast.show($0)
                }
                Divider().padding(.vertical, 8)
                HStack {
                    Text("最近の鳴動").font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                    Spacer()
                    Button("すべて見る") { showRingLog = true }
                        .font(NightTheme.font(12, weight: .medium))
                }
                if recent.isEmpty {
                    Text("まだ記録がありません").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                        .padding(.top, 4)
                }
                ForEach(recent) { RingLogRow(entry: $0) }
            }
        }
        .onReceive(Self.minuteTimer) { clockTick = $0 }
        .task {
            await center.refresh(engine)
            // 足りない許可がある時だけ一覧を開いておく
            if AppPermission.allCases.contains(where: { center.states[$0] != .granted }) { showPerms = true }
        }
        .sheet(isPresented: $showRingLog) {
            NavigationStack {
                List {
                    if store.state.ringHistory.isEmpty {
                        Text("まだ記録がありません").font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    }
                    // 7日分の停止・スヌーズ・鳴らずを新しい順に全部
                    ForEach(RingHistory.newestFirst(store.state.ringHistory, limit: Int.max)) { RingLogRow(entry: $0) }
                }
                .navigationTitle("鳴動の記録")
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .topBarTrailing) { Button("閉じる") { showRingLog = false } }
                }
            }
            .showsToast(toast)
        }
    }

    // MARK: - カレンダー行

    /// アカウントごとに1枚のカード (#205)
    private var accountCards: some View {
        VStack(spacing: 10) {
            ForEach(AccountGrouping.groups(store.state.calendars), id: \.key) { group in
                accountCard(group.key, group.calendars)
            }
            if store.state.calendars.isEmpty {
                Card {
                    IconRow("calendar") {
                        Text("カレンダー権限が必要")
                            .font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                    }
                }
            }
        }
    }

    private func accountCard(_ account: String, _ cals: [CalendarSource]) -> some View {
        let s = store.state.accountSettings[account] ?? AccountSettingDTO()
        let collapsed = AccountGrouping.collapsed(collapsedAccountsRaw).contains(account)
        return Card {
            VStack(alignment: .leading, spacing: 0) {
                accountHeader(account, cals, setting: s, collapsed: collapsed)
                if !collapsed {
                    // 使わないアカウントは見出しと「使う」の行だけ残す (#74)
                    if s.use {
                        ForEach(cals) { cal in
                            calendarRow(cal, accountStopped: !s.ring)
                            if cal.id != cals.last?.id { Divider().padding(.leading, 40) }
                        }
                        if !s.ring {
                            Text("戻すと、カレンダーごとの設定は前のまま戻ります。iCloud や Google 側の通知やメールは変えません。")
                                .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                                .fixedSize(horizontal: false, vertical: true)
                                .padding(.vertical, 8)
                        }
                    }
                    Divider()
                    accountUseRow(account, setting: s)
                }
            }
        }
    }

    /// アカウントの見出し: 名前と開閉 / 鳴らす / 何分前 (アカウントの既定)
    private func accountHeader(_ account: String, _ cals: [CalendarSource], setting s: AccountSettingDTO, collapsed: Bool) -> some View {
        // キーは識別子なので、見出しには表示名を出す
        let name = cals.first?.accountName ?? ""
        let title = name.isEmpty ? String(localized: "端末のカレンダー") : name
        return VStack(alignment: .leading, spacing: 6) {
            HStack(spacing: 10) {
                Button { collapsedAccountsRaw = AccountGrouping.toggled(collapsedAccountsRaw, account: account) } label: {
                    HStack(spacing: 10) {
                        accountAvatar(title)
                        VStack(alignment: .leading, spacing: 2) {
                            Text(title).font(NightTheme.font(14, weight: .semibold))
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                            accountStatus(cals, setting: s)
                                .font(NightTheme.font(11))
                                .multilineTextAlignment(.leading)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        Spacer(minLength: 0)
                        Image(systemName: collapsed ? "chevron.down" : "chevron.up")
                            .font(.system(size: 11)).foregroundStyle(NightTheme.muted)
                            .accessibilityHidden(true)
                    }
                    .frame(minHeight: 44)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityValue(Text(collapsed ? "畳んでいます" : "開いています"))
                .accessibilityHint(Text("カレンダーの一覧を開閉する"))
                Toggle("\(title) の予定で鳴らす", isOn: Binding(get: { s.ring }, set: { var n = s; n.ring = $0; store.setAccountSetting(account, n) }))
                    .labelsHidden()
                    .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                    .disabled(!s.use)
            }
            if s.use && s.ring {
                Text("何分前に鳴らすか").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                Chips(items: [-1] + minutesOptions, current: s.minutesBefore ?? -1) { m in
                    var n = s; n.minutesBefore = m < 0 ? nil : m; store.setAccountSetting(account, n)
                } label: { m in
                    m < 0 ? "既定" : (m == 0 ? "開始時" : "\(m)分前")
                }
            }
        }
        .padding(.bottom, 4)
    }

    /// 見出しの2行目。鳴らさない間に数を出すと、鳴ると読めてしまうので、数は鳴らす時だけ出す
    private func accountStatus(_ cals: [CalendarSource], setting s: AccountSettingDTO) -> Text {
        if !s.use {
            return Text("このアプリでは使っていません（iPhone からは消していません）").foregroundStyle(NightTheme.muted)
        }
        if !s.ring {
            return Text("このアカウントは止めています").foregroundStyle(NightTheme.statusWarn)
        }
        let count = AccountGrouping.ringCount(cals) { store.rule(for: $0).enabled }
        return Text("\(count.total)つのうち\(count.ringing)つで鳴らす").foregroundStyle(NightTheme.muted)
    }

    private func accountAvatar(_ title: String) -> some View {
        Text(title.prefix(1).uppercased())
            .font(NightTheme.font(14, weight: .semibold))
            .lineLimit(1).minimumScaleFactor(0.5)
            .frame(width: 32, height: 32)
            .background(Color(uiColor: .tertiarySystemGroupedBackground), in: Circle())
            // NOTE: 隣に名前があるので、頭文字は読み上げない
            .accessibilityHidden(true)
    }

    private func accountUseRow(_ account: String, setting s: AccountSettingDTO) -> some View {
        Toggle(isOn: Binding(get: { s.use }, set: { var n = s; n.use = $0; store.setAccountSetting(account, n) })) {
            VStack(alignment: .leading, spacing: 2) {
                Text("このアカウントを使う").font(NightTheme.font(14))
                Text("オフにすると、このアカウントの予定を予定画面にも出しません。iPhone からは消しません。")
                    .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
            }
            .fixedSize(horizontal: false, vertical: true)
        }
        .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId), showsLabel: true))
        .padding(.top, 10)
    }

    private func calendarRow(_ cal: CalendarSource, accountStopped: Bool) -> some View {
        let rule = store.rule(for: cal.id)
        // 「既定」を選んだ時の分数 (アカウントの既定、無ければアプリの既定)
        let inherited = store.accountSetting(forCalendar: cal.id).minutesBefore ?? store.state.defaultMinutesBefore
        let expanded = !accountStopped && expandedCal == cal.id
        return VStack(spacing: 0) {
            if accountStopped {
                calendarRowHead(cal, rule, expanded: false, accountStopped: true)
            } else {
                Button { expandedCal = expanded ? nil : cal.id } label: {
                    calendarRowHead(cal, rule, expanded: expanded, accountStopped: false)
                }
            }
            if expanded {
                VStack(alignment: .leading, spacing: 10) {
                    IconRow("bell.fill") {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("何分前に鳴らすか").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                            // -1 = 既定 (アカウントの既定、無ければアプリの既定)。選んだ時だけカレンダーの値として残す (#74)
                            Chips(items: [-1] + minutesOptions,
                                  current: store.isCalendarMinutesChosen(cal.id) ? rule.minutesBefore : -1) { m in
                                store.setCalendarMinutes(cal.id, m < 0 ? nil : m)
                            } label: { m in
                                m < 0 ? "既定（\(inherited == 0 ? String(localized: "開始時") : String(localized: "\(inherited)分前"))）"
                                    : (m == 0 ? "開始時" : "\(m)分前")
                            }
                        }
                    }
                    IconRow("calendar.badge.clock") {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("終日").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                            Chips(items: allDayOptions, current: rule.allDayMinutes) { m in
                                var r = rule; r.allDayMinutes = m
                                store.setCalendarRule(cal.id, r)
                            } label: { m in
                                m < 0 ? EventAction.mute.label : LocalizedStringKey(DateText.clock(minuteOfDay: m))
                            }
                            if rule.startAction != EventAction.mute.rawValue {
                                AllDayPreview(allDayMinutes: rule.allDayMinutes, minutesBefore: AllDayPreview.lead(cal.id, rule, store.state),
                                              palette: AppPalette.byId(store.state.themeId))
                                    .padding(.top, 2)
                            }
                        }
                    }
                    // 予定の開始 / 「○分前」の通知それぞれのアクション (Android と同じ3択)。
                    // 何の設定か分かるよう、Android のカレンダー行と同じく見出しを字で出す (#224)
                    IconRow("alarm.fill") {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("予定の開始").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                            Chips(items: EventAction.allCases,
                                  current: EventAction(rawValue: rule.startAction) ?? .alarm) { a in
                                var r = rule; r.startAction = a.rawValue
                                store.setCalendarRule(cal.id, r)
                            } label: { $0.label }
                        }
                    }
                    IconRow("bell.badge.fill") {
                        VStack(alignment: .leading, spacing: 6) {
                            Text("「○分前」の通知").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                            Chips(items: EventAction.allCases,
                                  current: EventAction(rawValue: rule.reminderAction) ?? .alarm) { a in
                                var r = rule; r.reminderAction = a.rawValue
                                store.setCalendarRule(cal.id, r)
                            } label: { $0.label }
                        }
                    }
                }
                .padding(.bottom, 10)
            }
        }
    }

    /// カレンダーの行の、いつも見えている所
    private func calendarRowHead(_ cal: CalendarSource, _ rule: AlarmRuleDTO, expanded: Bool, accountStopped: Bool) -> some View {
        let switchLabel: LocalizedStringKey = accountStopped ? "\(cal.name) で鳴らす（アカウントを止めている）" : ""
        return HStack(spacing: 10) {
            HStack(spacing: 10) {
                Circle().fill(Color(argb: cal.color)).frame(width: 10, height: 10)
                VStack(alignment: .leading, spacing: 2) {
                    // WHY: 行ごと押せるので、色を決めないとテーマの色が付き、名前がリンクに見える
                    Text(cal.name).font(NightTheme.font(14, weight: .medium)).foregroundStyle(NightTheme.onNight).lineLimit(1)
                    // 差し込む言葉は String(localized:) で先に訳す (そのまま差し込むと翻訳が効かない)
                    let minutesLabel = rule.minutesBefore == 0
                        ? String(localized: "開始時") : String(localized: "\(rule.minutesBefore)分前")
                    let allDayLabel = rule.allDayMinutes < 0
                        ? String(localized: "鳴らさない") : DateText.clock(minuteOfDay: rule.allDayMinutes)
                    Text("\(cal.accountName) · \(minutesLabel) · 終日は\(allDayLabel)")
                        .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
                        .multilineTextAlignment(.leading)
                }
            }
            // WHY: 押せないスイッチは自分で薄くなる。行ごと薄くすると二重に薄くなり、保存した ON と OFF が見分けられない
            .opacity(accountStopped ? 0.5 : 1)
            Spacer()
            Toggle(switchLabel, isOn: Binding(get: { rule.enabled }, set: { on in
                var r = rule; r.enabled = on
                store.setCalendarRule(cal.id, r)
            })).labelsHidden()
                .toggleStyle(NightToggleStyle(palette: AppPalette.byId(store.state.themeId)))
                .disabled(accountStopped)
            if !accountStopped {
                Image(systemName: expanded ? "chevron.up" : "chevron.down").font(.system(size: 11)).foregroundStyle(NightTheme.muted)
            }
        }
        .padding(.vertical, 10)
    }
}

/// 背景画像を選んだ後の動き
enum BackgroundPick {
    static let failedMessage: LocalizedStringResource = "画像を読み込めませんでした"

    /// 読んで保存する。できなかった時に出す言葉を返し、できた時と、読む間に別の写真を選び直した時は nil
    @MainActor
    static func failure(
        load: () async throws -> Data?,
        isCurrent: () -> Bool,
        save: (Data) -> Bool
    ) async -> LocalizedStringResource? {
        let data = try? await load()
        guard isCurrent() else { return nil }
        guard let data, save(data) else { return failedMessage }
        return nil
    }
}

/// アラーム音の画面 (#147, デザイン p147 の列2)。「iPhone の標準」→ 同梱の音の順のラジオの一覧と、
/// その下の「ファイルから選ぶ」(取り込み, #101)。同梱の音は「聞く」で、選ぶ前に音を確かめられる
struct AlarmSoundView: View {
    @EnvironmentObject var engine: Engine
    @EnvironmentObject var store: Store
    @StateObject private var preview = SoundPreviewPlayer()
    @State private var showSoundPicker = false
    @State private var soundError: String? = nil

    var body: some View {
        // ファイルが無い音は既定音で鳴るので、選んであっても「iPhone の標準」を選んだ形で見せる
        let current = AlarmSoundLibrary.effectiveSound(store.state.alarmSoundFile)
        List {
            Section {
                row(file: nil, name: AlarmSoundLibrary.displayName(file: nil, label: nil), selected: current == nil, previewable: false)
                ForEach(AlarmSoundLibrary.installedPresets, id: \.self) { name in
                    row(file: name, name: AlarmSoundLibrary.presetLabel(name) ?? name, selected: current == name, previewable: true)
                }
                // 取り込んだ音は選んでいる間だけ並べる。選び直すと Engine が使われなくなった音を消すため
                if let current, !AlarmSoundLibrary.bundledPresets.contains(current) {
                    row(file: current, name: AlarmSoundLibrary.displayName(file: current, label: store.state.alarmSoundLabel),
                        selected: true, previewable: false)
                }
            }
            Section {
                Button { showSoundPicker = true } label: {
                    Text("ファイルから選ぶ")
                        .font(NightTheme.font(15, weight: .medium))
                        .frame(maxWidth: .infinity)
                }
            } footer: {
                // 取り込める音の説明。長い音は AlarmSoundLibrary.maxSeconds で切る
                VStack(alignment: .leading, spacing: 4) {
                    Text("使える形式は mp3・m4a・wav・aiff・caf などです。長い音は先頭の約30秒だけ鳴ります。")
                    if let soundError {
                        Text(soundError).foregroundStyle(.orange)
                    }
                }
            }
        }
        .navigationTitle("アラーム音")
        .navigationBarTitleDisplayMode(.inline)
        .fileImporter(isPresented: $showSoundPicker, allowedContentTypes: [.audio]) { result in
            switch result {
            case .success(let url):
                do {
                    let name = try AlarmSoundLibrary.importSound(from: url)
                    changeSound(file: name, label: url.deletingPathExtension().lastPathComponent)
                } catch {
                    soundError = String(localized: "この音声は使えませんでした: \(error.localizedDescription)")
                }
            case .failure(let error):
                soundError = String(localized: "音声を開けませんでした: \(error.localizedDescription)")
            }
        }
        .onDisappear { preview.stop() }
        // 本物のアラームが鳴り出したら試し聞きを止める。鳴動の音と重ねない
        .onChange(of: engine.alertingIds.isEmpty) { _, idle in
            if !idle { preview.stop() }
        }
    }

    /// 1 行: ラジオ + 名前 (押すと選ぶ)。同梱の音だけ右に「聞く」
    private func row(file: String?, name: String, selected: Bool, previewable: Bool) -> some View {
        HStack(spacing: 12) {
            Button {
                // 表示の selected ではなく保存した値と比べる。ファイルの無い音を保存したまま「iPhone の標準」に
                // 見えている時も、押せば保存した値を標準にそろえ、後でファイルが戻っても前の音に戻らないようにする
                if store.state.alarmSoundFile != file { choose(file) }
            } label: {
                HStack(spacing: 12) {
                    Image(systemName: selected ? "largecircle.fill.circle" : "circle")
                        .font(.system(size: 20))
                        .foregroundStyle(selected ? NightTheme.indigo : NightTheme.muted)
                    Text(name).font(NightTheme.font(15)).foregroundStyle(.primary).lineLimit(1)
                    Spacer(minLength: 0)
                }
                .contentShape(Rectangle())
            }
            // 行の中にボタンが 2 つあるので、List が行全体を 1 つのボタンにしないよう borderless にする
            .buttonStyle(.borderless)
            .accessibilityAddTraits(selected ? .isSelected : [])
            if previewable, let file {
                let on = preview.playing == file
                Button { preview.toggle(file) } label: {
                    Label(on ? "止める" : "聞く", systemImage: on ? "stop.fill" : "play.fill")
                        .font(NightTheme.font(13, weight: .medium))
                        .padding(.horizontal, 12).padding(.vertical, 6)
                        .background(NightTheme.surfaceVariant, in: Capsule())
                }
                .buttonStyle(.borderless)
                // 鳴動中は試し聞きを出さない (本物のアラームの音と重なる)
                .disabled(!engine.alertingIds.isEmpty)
            }
        }
        .padding(.vertical, 4)
    }

    /// 一覧から選ぶのは iPhone の標準 (nil) か同梱の音。同梱の音は名前を保存しない (displayName が表示のたびに引く)
    private func choose(_ file: String?) {
        changeSound(file: file, label: nil)
    }

    /// 既定の音を変え、入っている予約を新しい音で入れ直す (AlarmKit は予約時に音が決まる)
    private func changeSound(file: String?, label: String?) {
        soundError = nil
        Task { await engine.changeDefaultSound(file: file, label: label) }
    }
}

/// 「聞く」で同梱の .caf を鳴らす。予約とは関係なく、アラーム音の画面の中だけで鳴る
@MainActor
final class SoundPreviewPlayer: ObservableObject {
    @Published private(set) var playing: String? = nil
    private var player: AVAudioPlayer? = nil

    /// 同じ音をもう一度押したら止める。別の音なら前の音を止めてから鳴らす
    func toggle(_ name: String) {
        if playing == name { stop(); return }
        halt()
        // 既定の soloAmbient は消音スイッチに従い無音になる (アラーム本体は消音でも鳴るので、試し聞きも鳴らす)。
        // 他のアプリの音楽は止めずに下げ、stop で戻す
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .default, options: [.duckOthers])
        try? session.setActive(true)
        guard let url = Bundle.main.url(forResource: name, withExtension: nil),
              let p = try? AVAudioPlayer(contentsOf: url), p.play() else {
            deactivate()
            return
        }
        player = p
        playing = name
        let seconds = p.duration
        Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64((seconds + 0.2) * 1_000_000_000))
            // 鳴り終わった後に「止める」のまま残さない。別の音へ替わっていたら触らない
            if let self, self.player === p { self.stop() }
        }
    }

    func stop() {
        let wasPlaying = player != nil
        halt()
        // 鳴らしていない時 (画面を離れただけ等) はセッションに触らない
        if wasPlaying { deactivate() }
    }

    /// セッションは手放さずに止める。別の音へ替える時に、下げた音楽を一瞬戻さないため
    private func halt() {
        player?.stop()
        player = nil
        playing = nil
    }

    /// 下げた他のアプリの音を戻す
    private func deactivate() {
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }
}

// MARK: - 共通部品

/// 最近の鳴動1行: 鳴るはずだった時刻 + 色付きラベル (停止/スヌーズ/鳴らず) + 予定名 (#51 PR3)
struct RingLogRow: View {
    // WHY: 渡される値は変わらないので、読んでおかないと 12/24時間を切り替えて戻った時に描き直されない
    @Environment(\.locale) private var locale
    let entry: AuditEntry

    var body: some View {
        let _ = locale
        let (label, fg, bg): (LocalizedStringKey, Color, Color) = {
            switch entry.type {
            case "DISMISS", "DISMISS_OFFAPP": return ("停止（記録）", NightTheme.statusOk, NightTheme.statusOk.opacity(0.14))
            case "MISSED": return ("鳴らず", NightTheme.statusWarn, NightTheme.statusWarnBackground)
            default: return ("スヌーズ（記録）", NightTheme.muted, NightTheme.surfaceVariant)
            }
        }()
        HStack(spacing: 8) {
            Text(DateText.dateTime(.shortDate, millis: entry.triggerAtMillis ?? entry.atMillis))
                .font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                .frame(width: DateText.is24Hour() ? 92 : 112, alignment: .leading)
            Text(label)
                .font(NightTheme.font(11, weight: .semibold))
                .foregroundStyle(fg)
                .padding(.horizontal, 8).padding(.vertical, 2)
                .background(bg, in: RoundedRectangle(cornerRadius: 8))
            Text(entry.title ?? "").font(NightTheme.font(12)).lineLimit(1)
            Spacer(minLength: 0)
        }
        .padding(.vertical, 3)
    }
}

struct Card<Content: View>: View {
    @ViewBuilder let content: Content
    var body: some View {
        content
            .padding(14)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(NightTheme.nightSurface, in: RoundedRectangle(cornerRadius: 22))
    }
}

struct IconRow<Content: View>: View {
    let icon: String
    @ViewBuilder let content: Content
    init(_ icon: String, @ViewBuilder content: () -> Content) { self.icon = icon; self.content = content() }
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: icon).frame(width: 22).foregroundStyle(NightTheme.muted)
            content
        }
    }
}

/// カレンダーの欄の最後の操作 (#218)
struct CalendarActionRows: View {
    let status: ManualSyncStatus
    let onResync: () -> Void
    let onAbout: () -> Void
    /// 今日の回かを決める日。開いたまま日付が変わったら替える
    @State var today = Date()
    @State private var presses = 0

    /// WHY: 走っている間に前の回の結果が残っていると、もう終わったように見える
    var note: LocalizedStringKey? {
        switch status.phase {
        case .idle, .running: return nil
        case .noCalendarPermission: return "カレンダーの許可が無いので、予定を取り込めません。"
        case .refused:
            return status.refusedForPermission
                ? "予約できなかったアラームがあります。許可を確かめてください。" : "予約できなかったアラームがあります。"
        case .failed: return "取り込み直せませんでした。もう一度押してください。"
        case .done:
            guard let at = status.finishedAt else { return nil }
            let time = Date.FormatStyle.dateTime.hour().minute()
            let sameDay = Calendar.current.isDate(at, inSameDayAs: today)
            return "取り込み直しました（\(at, format: sameDay ? time : time.month(.defaultDigits).day())）"
        }
    }

    var body: some View {
        ActionRow(icon: "arrow.clockwise", title: status.phase == .running ? "取り込み直しています…" : "今すぐ取り込み直す",
                  note: note, noteColor: status.phase == .done ? NightTheme.muted : NightTheme.statusWarn,
                  running: status.phase == .running) {
            presses += 1
            onResync()
        }
        .sensoryFeedback(.impact(weight: .light), trigger: presses)
        .onReceive(NotificationCenter.default.publisher(for: .NSCalendarDayChanged).receive(on: DispatchQueue.main)) { _ in
            today = Date()
        }
        ActionRow(icon: "info.circle", title: "取り込みについて", action: onAbout)
    }
}

/// 印と言葉の1行の操作。running の間は印を回る輪に替え、押せなくする
struct ActionRow: View {
    let icon: String
    let title: LocalizedStringKey
    var note: LocalizedStringKey?
    var noteColor: Color = NightTheme.muted
    var running = false
    let action: () -> Void

    var body: some View {
        Button(action: action) {
            HStack(spacing: 12) {
                Group {
                    if running {
                        ProgressView()
                    } else {
                        Image(systemName: icon).font(.system(size: 17)).foregroundStyle(NightTheme.indigo)
                    }
                }
                .frame(width: 22)
                // NOTE: 隣に同じ意味の言葉があるので、印は読み上げない
                .accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title).font(NightTheme.font(14)).foregroundStyle(.primary)
                    if let note {
                        Text(note).font(NightTheme.font(12)).foregroundStyle(noteColor)
                    }
                }
                .multilineTextAlignment(.leading)
                .fixedSize(horizontal: false, vertical: true)
                Spacer(minLength: 0)
            }
            .padding(.vertical, 6)
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            // WHY: 言葉の右の空いた所も押せるようにする
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .disabled(running)
    }
}

/// 鳴らし方の既定の2行 (#224)
struct DefaultActionRows: View {
    @EnvironmentObject var store: Store

    var body: some View {
        IconRow("alarm.fill") {
            VStack(alignment: .leading, spacing: 6) {
                Text("予定の開始").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                Chips(items: EventAction.allCases,
                      current: EventAction(rawValue: store.state.defaultStartAction) ?? .alarm) { a in
                    store.setDefaultStartAction(a)
                } label: { $0.label }
            }
        }
        IconRow("bell.fill") {
            VStack(alignment: .leading, spacing: 6) {
                Text("「○分前」の通知").font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                Chips(items: EventAction.allCases,
                      current: EventAction(rawValue: store.state.defaultReminderAction) ?? .alarm) { a in
                    store.setDefaultReminderAction(a)
                } label: { $0.label }
            }
        }
    }
}

extension EventAction {
    /// 鳴らし方の3択の言葉 (#224)。設定と予定の詳細が同じ言葉を出す
    // NOTE: LocalizedStringKey で返すと、Text が Localizable.xcstrings の英訳を引く
    var label: LocalizedStringKey {
        switch self {
        case .alarm: "アラーム（鳴らし方）"
        case .notify: "通知のみ"
        case .mute: "鳴らさない"
        }
    }
}

struct Chips<T: Hashable>: View {
    let items: [T]
    let current: T
    let onSelect: (T) -> Void
    // LocalizedStringKey で返すと Text がカタログの訳を引く。String だとリテラル表示になる
    let label: (T) -> LocalizedStringKey
    var body: some View {
        _FlowLayout {
            ForEach(items, id: \.self) { item in
                let on = item == current
                Button { onSelect(item) } label: {
                    Text(label(item))
                        .font(NightTheme.font(11, weight: .medium))
                        .padding(.horizontal, 9).padding(.vertical, 6)
                        .background(on ? NightTheme.indigo.opacity(0.2) : Color(uiColor: .tertiarySystemGroupedBackground), in: Capsule())
                        .foregroundStyle(on ? NightTheme.indigo : NightTheme.muted)
                }.buttonStyle(.plain)
            }
        }
    }
}

/// 複数選択トグル用のチップ列 (招待フィルタ等)
struct MultiChips<T: Hashable>: View {
    let items: [T]
    let isOn: (T) -> Bool
    let onToggle: (T) -> Void
    let label: (T) -> LocalizedStringKey
    var body: some View {
        _FlowLayout {
            ForEach(items, id: \.self) { item in
                let on = isOn(item)
                Button { onToggle(item) } label: {
                    Text(label(item))
                        .font(NightTheme.font(11, weight: .medium))
                        .padding(.horizontal, 9).padding(.vertical, 6)
                        .background(on ? NightTheme.indigo.opacity(0.2) : Color(uiColor: .tertiarySystemGroupedBackground), in: Capsule())
                        .foregroundStyle(on ? NightTheme.indigo : NightTheme.muted)
                }.buttonStyle(.plain)
            }
        }
    }
}

/// 鳴動画面で選べるスヌーズ (#217)。選んだ分数が鳴動画面に出ない時は、その理由を札の下に出す
struct SnoozePresetSection: View {
    let selected: [Int]
    let onToggle: (Int) -> Void

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Text("鳴動画面で選べるスヌーズ").font(NightTheme.font(13, weight: .semibold))
            note("鳴った時に、あと何分後にもう一度鳴らすかを選べます（\(SnoozePresets.maxOnRingingScreen)つまで）。")
            FlowChips(items: SnoozePresets.choices) { m in
                let on = selected.contains(m)
                Button { onToggle(m) } label: {
                    Text("\(m)分")
                        .font(NightTheme.font(11, weight: .medium))
                        .padding(.horizontal, 9).padding(.vertical, 6)
                        .background(on ? NightTheme.indigo.opacity(0.2) : Color(uiColor: .tertiarySystemGroupedBackground), in: Capsule())
                        .foregroundStyle(on ? NightTheme.indigo : NightTheme.muted)
                }
                .buttonStyle(SnoozeChipStyle())
                .disabled(!on && !SnoozePresets.canAdd(selected))
                .accessibilityAddTraits(on ? .isSelected : [])
            }
            if selected.isEmpty {
                note("1つも選んでいない時は、鳴動画面に「スヌーズ時間を選ぶ」を出しません。")
            }
            if SnoozePresets.isOverLimit(selected) {
                note("鳴動画面に出るのは、小さい方から\(SnoozePresets.maxOnRingingScreen)つです。")
            }
        }
    }

    private func note(_ text: LocalizedStringKey) -> some View {
        Text(text)
            .font(NightTheme.font(11)).foregroundStyle(NightTheme.muted)
            .fixedSize(horizontal: false, vertical: true)
    }
}

/// WHY: 押せない札を薄くする。.plain の薄さは OS 任せなので、ここで決める
private struct SnoozeChipStyle: ButtonStyle {
    @Environment(\.isEnabled) private var isEnabled

    func makeBody(configuration: Configuration) -> some View {
        configuration.label.opacity(isEnabled ? (configuration.isPressed ? 0.6 : 1) : 0.4)
    }
}

/// 設定の選択肢の下に、選んだ結果を例の時刻で見せる1行 (局長決定 2026-10-17 の5)。
/// 計算は Android と同じ shared の SettingsPreview と揃える。
struct PreviewLine: View {
    let sample: LocalizedStringKey
    let result: LocalizedStringKey
    let note: LocalizedStringKey?
    var body: some View {
        HStack(spacing: 6) {
            Text(sample).foregroundStyle(NightTheme.muted)
            Image(systemName: "arrow.right").font(.system(size: 10)).foregroundStyle(NightTheme.muted)
            Text(result).fontWeight(.semibold).foregroundStyle(NightTheme.indigo)
            if let note { Text(note).font(NightTheme.font(10)).foregroundStyle(NightTheme.muted) }
            Spacer(minLength: 0)
        }
        .font(NightTheme.font(12))
        .padding(.leading, 34)
    }
}

/// 終日の予定がいつ鳴るかの見本 (板 p144.dc.html 列1 の .prev、#410)。鳴らさない時は何も出さない
struct AllDayPreview: View {
    let allDayMinutes: Int
    let minutesBefore: Int
    let palette: AppPalette

    /// 終日の時刻からも引く「何分前」。「カレンダーの通知どおり」の時、通知の無い予定は終日の時刻そのものに鳴る
    static func lead(_ calendarId: String, _ rule: AlarmRuleDTO, _ s: Store.Persisted) -> Int {
        s.followCalendarReminders && !Store.appOffsetCalendarIds(s).contains(calendarId) ? 0 : rule.minutesBefore
    }

    var body: some View {
        if allDayMinutes >= 0 {
            VStack(alignment: .leading, spacing: 4) {
                Text("10月28日 (水) 終日「出張」なら").font(NightTheme.font(13)).foregroundStyle(NightTheme.muted)
                Text(Self.result(time: PreviewClock.clock(SettingsPreviewBridge.ringMinute(allDayMinutes, minutesBefore: minutesBefore)), color: palette.accent))
                    .font(NightTheme.font(14, weight: .medium)).foregroundStyle(NightTheme.onNight)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.vertical, 12).padding(.horizontal, 14)
            .background(NightTheme.raised, in: RoundedRectangle(cornerRadius: 16))
        }
    }

    /// 時刻の所だけを、数字の書体とテーマ色にする
    static func result(time: String, color: Color, bundle: Bundle = .main) -> AttributedString {
        var text = AttributedString(String(localized: "10月28日 \(time) に鳴る", bundle: bundle))
        if let range = text.range(of: time) {
            text[range].font = NightTheme.numFont(17, weight: .medium)
            text[range].foregroundColor = color
        }
        return text
    }
}

enum PreviewClock {
    /// 例に使う Google カレンダーの通知 (5分前)。shared の SettingsPreview.SAMPLE_GOOGLE_REMINDER_MINUTES と同じ
    static let sampleGoogleReminderMinutes = 5

    /// 日をまたげば前日/翌日の時刻になる
    static func clock(_ minuteOfDay: Int, locale: Locale = .current) -> String {
        DateText.clock(minuteOfDay: minuteOfDay, locale: locale)
    }

    /// 例の予定で鳴る時刻の並び。shared の SettingsPreview.ringTimes と同じ規則
    /// (アプリと Google の両方、同じ時刻は1つにまとめ、早い順)。googleMinutesBefore が nil なら Google では鳴らさない
    static func ringTimesLabel(eventMinute: Int, appMinutesBefore: Int, googleMinutesBefore: Int?,
                               bundle: Bundle = .main, locale: Locale = .current) -> String {
        var sources: [Int: [String]] = [:]
        sources[eventMinute - appMinutesBefore, default: []].append(String(localized: "アプリ", bundle: bundle))
        if let g = googleMinutesBefore { sources[eventMinute - g, default: []].append("Google") }
        return sources.keys.sorted()
            .map { minute in
                let names = (sources[minute] ?? []).joined(separator: String(localized: "・（出どころの区切り）", bundle: bundle))
                return String(localized: "\(clock(minute, locale: locale))（\(names)）", bundle: bundle)
            }
            .joined(separator: String(localized: "・（時刻の区切り）", bundle: bundle))
    }
}

/// 設定の先頭カード (決定8, デザイン正本 ⑤)。予定の前に鳴る時刻が2通りあることと、
/// 同じ時刻なら1回だけ鳴ることを、例の予定の時刻で見せる
struct RingTimesCard: View {
    let appMinutesBefore: Int
    let useCalendarReminders: Bool
    /// 「カレンダーの通知どおり」(#482)。アプリの何分前は使わない
    var followCalendarReminders: Bool = false

    var body: some View {
        Card {
            VStack(alignment: .leading, spacing: 6) {
                Text("鳴る時刻").font(NightTheme.font(15, weight: .semibold))
                Text(followCalendarReminders
                     ? "カレンダーの通知の時刻にだけ鳴ります。通知の無い予定は開始時刻に鳴ります。"
                     : useCalendarReminders
                     ? "Google カレンダーの通知の時刻に鳴ります。アプリで選ぶと、その時刻にも足して鳴ります。同じ時刻なら1回だけです。"
                     : "アプリで選んだ時刻に鳴ります。「カレンダーの通知設定を使う」がオフなので、Google カレンダーの通知では鳴りません。")
                    .font(NightTheme.font(12)).foregroundStyle(NightTheme.muted)
                    .fixedSize(horizontal: false, vertical: true)
                HStack(spacing: 6) {
                    Text("\(PreviewClock.clock(9 * 60)) の予定").foregroundStyle(NightTheme.muted)
                    Image(systemName: "arrow.right").font(.system(size: 10)).foregroundStyle(NightTheme.muted)
                    Text(followCalendarReminders
                         ? PreviewClock.clock(9 * 60 - PreviewClock.sampleGoogleReminderMinutes)
                         : PreviewClock.ringTimesLabel(
                            eventMinute: 9 * 60, appMinutesBefore: appMinutesBefore,
                            googleMinutesBefore: useCalendarReminders ? PreviewClock.sampleGoogleReminderMinutes : nil))
                        .fontWeight(.semibold).foregroundStyle(NightTheme.indigo)
                }
                .font(NightTheme.font(13))
                if useCalendarReminders || followCalendarReminders {
                    Text("例の Google の時刻は「5分前」の通知の場合です。")
                        .font(NightTheme.font(10)).foregroundStyle(NightTheme.muted)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

/// オフセットの表示名 (20分前 / 2時間前 / 1日前 など)。競合の D:H:M 表記と同じ粒度 (#143)
func reminderOffsetLabel(_ minutes: Int, bundle: Bundle = .main) -> String {
    let d = minutes / 1440
    let h = (minutes % 1440) / 60
    let m = minutes % 60
    var parts: [String] = []
    if d > 0 { parts.append(String(localized: "\(d)日", bundle: bundle)) }
    if h > 0 { parts.append(String(localized: "\(h)時間", bundle: bundle)) }
    if m > 0 || parts.isEmpty { parts.append(String(localized: "\(m)分", bundle: bundle)) }
    // WHY: 日本語は詰めて並べ、英語は空白でつなぐ
    let amount = parts.dropFirst().reduce(parts[0]) { String(localized: "\($0)\($1)", bundle: bundle) }
    return String(localized: "\(amount)前", bundle: bundle)
}

/// 共通リマインダーの入力 (#143、#418)。Android の extraReminderMinutes と同じ範囲
enum ExtraReminderInput {
    static let days = 0...30
    static let hours = 0...23
    static let minutes = 0...59
    static let initialMinutes = 20

    static func total(days: Int, hours: Int, minutes: Int) -> Int { days * 1440 + hours * 60 + minutes }

    static func isDuplicate(_ total: Int, existing: [Int]) -> Bool { total > 0 && existing.contains(total) }

    /// 0分と登録済みは追加できない (0分は開始時刻の鳴動と同じ)
    static func canAdd(_ total: Int, existing: [Int]) -> Bool { total > 0 && !existing.contains(total) }
}

/// 共通リマインダーの追加シート: 競合の DAYS:HRS:MIN ホイール相当 (#143)。形は板 p143.dc.html 列3 (#418)
struct ExtraReminderSheet: View {
    let existing: [Int]
    let palette: AppPalette
    let onAdd: (Int) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var days = 0
    @State private var hours = 0
    @State private var mins = ExtraReminderInput.initialMinutes
    /// 中身を測る前に使う高さ
    @State private var sheetHeight: CGFloat = 380

    private var total: Int { ExtraReminderInput.total(days: days, hours: hours, minutes: mins) }

    var body: some View {
        // NOTE: 大きい文字では中身が画面より高くなる事がある。その時も「やめる」まで送れるようにする
        ScrollView {
            content
                .background(GeometryReader { geo in
                    Color.clear
                        .onAppear { sheetHeight = geo.size.height }
                        .onChange(of: geo.size.height) { _, height in sheetHeight = height }
                })
        }
        .scrollBounceBehavior(.basedOnSize)
        .background(NightTheme.nightSurface.ignoresSafeArea())
        .presentationDetents([.height(sheetHeight)])
        .presentationDragIndicator(.hidden)
        .presentationCornerRadius(28)
        .presentationBackground(NightTheme.nightSurface)
    }

    private var content: some View {
        VStack(spacing: 0) {
            // 板に題は無いので、読み上げにだけ何のシートかを伝える
            NightSheetHandle()
                .accessibilityElement()
                .accessibilityLabel(Text("追加リマインダー"))
                .accessibilityAddTraits(.isHeader)
            VStack(spacing: 12) {
                HStack(spacing: 8) {
                    OffsetWheel(values: ExtraReminderInput.days, unit: Text("日"), selection: $days)
                    OffsetWheel(values: ExtraReminderInput.hours, unit: Text("時間"), selection: $hours)
                    OffsetWheel(values: ExtraReminderInput.minutes, unit: Text("分"), selection: $mins)
                }
                if ExtraReminderInput.isDuplicate(total, existing: existing) {
                    Text("同じ時刻はすでに登録済みです").font(NightTheme.font(12)).foregroundStyle(NightTheme.statusWarn)
                }
                let canAdd = ExtraReminderInput.canAdd(total, existing: existing)
                Button("追加") { onAdd(total); dismiss() }
                    .buttonStyle(NightButtonStyle(palette: palette))
                    .disabled(!canAdd)
                    .opacity(canAdd ? 1 : 0.45)
                Button { dismiss() } label: {
                    Text("やめる")
                        .font(NightTheme.font(14, weight: .medium)).foregroundStyle(NightTheme.muted)
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
            }
            .padding(.horizontal, 22).padding(.bottom, 26)
        }
    }
}

/// 板 .wheel の1列。選んでいる値を面で包み、単位を右に小さく付ける
private struct OffsetWheel: View {
    let values: ClosedRange<Int>
    let unit: Text
    @Binding var selection: Int
    @State private var scrolled: Int?

    static let rowHeight: CGFloat = 38

    init(values: ClosedRange<Int>, unit: Text, selection: Binding<Int>) {
        self.values = values
        self.unit = unit
        _selection = selection
        _scrolled = State(initialValue: selection.wrappedValue)
    }

    var body: some View {
        ScrollView(.vertical) {
            LazyVStack(spacing: 0) {
                ForEach(values, id: \.self) { value in
                    row(value).frame(maxWidth: .infinity).frame(height: Self.rowHeight)
                }
            }
            .scrollTargetLayout()
            .padding(.vertical, 46)
        }
        .scrollTargetBehavior(WheelRowSnap(rowHeight: Self.rowHeight))
        .scrollPosition(id: $scrolled, anchor: .center)
        .scrollIndicators(.hidden)
        .frame(height: 46 * 2 + Self.rowHeight)
        .background(RoundedRectangle(cornerRadius: 14).fill(NightTheme.raised).frame(height: 54))
        .onChange(of: scrolled) { _, value in
            if let value, value != selection { selection = value }
        }
        // WHY: 送る面のままだと、読み上げで1つずつ行をなぞる事になる。システムのホイールと同じく上下で変えられるようにする
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(unit)
        .accessibilityValue(Text(verbatim: "\(selection)"))
        .accessibilityAdjustableAction { direction in
            let next = direction == .increment ? selection + 1 : selection - 1
            if values.contains(next) { scrolled = next }
        }
    }

    @ViewBuilder private func row(_ value: Int) -> some View {
        if value == scrolled {
            HStack(alignment: .firstTextBaseline, spacing: 4) {
                Text(verbatim: "\(value)").font(NightTheme.numFont(30, weight: .regular)).foregroundStyle(NightTheme.onNight)
                unit.font(NightTheme.font(13, weight: .medium)).foregroundStyle(NightTheme.muted)
            }
            .lineLimit(1).minimumScaleFactor(0.6)
        } else {
            Text(verbatim: "\(value)").font(NightTheme.numFont(18, weight: .regular)).foregroundStyle(NightTheme.muted)
        }
    }
}
