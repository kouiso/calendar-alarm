import Foundation
import Combine

/// アプリの永続状態。Android 側 Room DB (settings/calendar_prefs/event_overrides/
/// standalone_alarms/scheduled_instances/audit_log) に相当。
/// JSON ファイル1本にまとめて原子的に書き出す (件数が小さいため)。
@MainActor
final class Store: ObservableObject {

    struct Persisted: Codable {
        // settings
        var defaultMinutesBefore: Int = 0
        var defaultSnoozeMinutes: Int = 10
        /// 鳴動画面の「スヌーズ時間を選ぶ」に出す分数。Android の snoozePresets と同じ既定値
        var snoozePresets: [Int] = SnoozePresets.defaults
        var weatherEnabled: Bool = true
        var defaultStartAction: String = EventAction.alarm.rawValue
        var defaultReminderAction: String = EventAction.alarm.rawValue
        /// 消したタイトルコードの設定 (#203) に登録されていた言葉。知らせを閉じるまで残し、鳴らし方の判定には使わない
        var removedTitleWords: RemovedTitleWords? = nil
        var inviteFilter: InviteFilter = InviteFilter()
        var eventTypeFilter: EventTypeFilter = EventTypeFilter()
        /// 元カレンダー通知の「何分前」を正本として鳴らす仕様のため既定 ON。
        /// 旧版は未操作でも false が store.json に書き込まれており、保存済み false には
        /// 「明示OFF」と「旧版の未操作」の区別が付かない。識別不能なため既存値は
        /// そのまま維持し (明示OFFの可能性を尊重)、取込ON化は新規のみに適用する。
        var importEventReminders: Bool = true
        /// 全アラームの一括ミュート (通知・タイマーには効かない)
        var muteAll: Bool = false
        /// 「カレンダーの通知どおり」(#482)。アプリの「何分前」は使わず、各予定のカレンダーの通知の時刻にだけ鳴らす。
        /// 新しく入れた端末だけ ON (Android の FollowCalendarDefaultMigration と同じ)。保存済みの端末はキーが無いので OFF のまま
        var followCalendarReminders: Bool = true
        /// 予定のアラームを止めた後に予定名と残りを出し、「確認した」まで鳴り直す (#483)。Android の confirmAfterStop と同じ既定 ON
        var confirmAfterStop: Bool = true
        /// 確認を待っている鳴動の鎖 (元の id → 鳴り直しの状態, #483)
        var stopConfirms: [String: StopConfirmDTO] = [:]
        /// テーマ id ("default" は琥珀。AppPalette.byId で解決)
        var themeId: String = "default"
        /// カスタム背景画像を設定済みか (実体は Application Support/background.jpg 固定)
        var hasCustomBackground: Bool = false
        /// 天気の地点 (空=天気UI非表示)
        var weatherLocation: String = ""
        var weatherHeaderEnabled: Bool = true
        var weatherOnAlarmScreen: Bool = true
        /// 既定のアラーム音 (Library/Sounds のファイル名)。nil = iPhone の既定音 (#101)
        var alarmSoundFile: String? = nil
        /// 取り込んだ時の元のファイル名 (画面表示用)
        var alarmSoundLabel: String? = nil
        /// 予定一覧に週番号を出すか (旧版の「Show Calendar Week」)
        var showWeekNumbers: Bool = false
        /// 全イベント共通の追加リマインダー (開始何分前かの分数リスト, #143)
        var extraReminderOffsets: [Int] = []
        /// メイン画面に次の予定 (次のアラーム欄) を出すか。競合の Show upcoming event 相当 (#151)
        var showNextEvent: Bool = true
        /// 週の開始曜日 (ISO: 1=月 … 7=日)。既定はこれまでの月表示と同じ日曜
        var firstWeekday: Int = WeekDisplay.defaultFirstWeekday
        var timerPresets: [TimerPresetDTO] = TimerPresets.defaults
        /// OpenRouter APIキー (AI機能用)
        // calendar_prefs: calendarId -> AlarmRuleDTO
        var calendarRules: [String: AlarmRuleDTO] = [:]
        // 何分前をカレンダーで選んだ calendarId。含まれないカレンダーの何分前はアカウントの既定、
        // 無ければアプリの既定に従う (#74)。スイッチ等で calendarRules に行ができても既定は効き続ける
        var calendarMinutesChosen: Set<String> = []
        // CalendarSource.accountKey (EventKit のソース識別子) -> AccountSettingDTO (#74)
        var accountSettings: [String: AccountSettingDTO] = [:]
        // event_overrides: instanceKey -> EventOverrideDTO
        var overrides: [String: EventOverrideDTO] = [:]
        var standaloneAlarms: [StandaloneAlarmDTO] = []
        // scheduled_instances: id -> ScheduledRecord
        var scheduled: [String: ScheduledRecord] = [:]
        var audit: [AuditEntry] = []
        /// アプリを開いていない間に「停止した」とみなした行のうち、書き残しが無く
        /// 「起動し続けた + 予約だけ消えた」で拾った (via=boot) 累計 (#136)。
        /// 監査ログ50件を超えると切れて数えられなくなるので永続カウンタで持つ
        var offAppBootDismissedCount: Int = 0
        /// 見張りの予約が鳴る時刻 (ms, #136)。nil = 置いていないので、無くても「OS が予約を消した」とは言えない
        var reservationWatchRingsAtMillis: Int64? = nil
        /// NOTE: 記録は50件で切れるので、診断に出す件数は別に持つ。nil は予約待ちなし (#263)
        var capacityWait: CapacityWait? = nil
        /// 停止・スヌーズ・鳴らずの記録 (7日分)。監査ログ (50件) や予約の行
        /// (単発を使い直すと消える) とは別に持ち、設定先頭の「最近の鳴動」と見逃しの数に使う
        var ringHistory: [AuditEntry] = []
        var nextAlarmId: Int64 = 1
        var nextAuditId: Int64 = 1
        /// 終日の予定の時刻の形の版。1 = その日付の UTC 0時 (#276)。nil = 現地0時のままの、前の版の保存データ
        var allDayContract: Int? = 1
        // 直近に読み取ったカレンダー/イベントのキャッシュ (予定画面表示用)
        var calendars: [CalendarSource] = []
        var lastEvents: [CalendarEventDTO] = []
        /// 再同期が最後にカレンダーを読めた時刻 (#262)。nil = まだ読めた事が無い
        var lastImportedAtMillis: Int64? = nil
    }

    @Published private(set) var state = Persisted()

    private let fileURL: URL
    /// いまの state をディスクから読んだ時刻。これより後に置かれたファイルを、この写しは知らない
    private(set) var loadedAt = Date()
    /// 保存は直列キューに流す。並列 detached だと古いスナップショットが後勝ちで残る
    /// (書き込み順序が呼び出し順と逆転する) のを防ぐため FIFO にする。
    private let saveQueue = DispatchQueue(label: "calendaralarm.store.save")
    private let lastSave = LastSave()

    /// 保存データのファイルはあるのに、まだ1度も読めていない。再起動後の初めてのロック解除より前に、裏で起きた時など。
    /// WHY: この間の state は空で、本物ではない。書き出すと、解除された後にアラームと設定が全部消える。なので save は何も書かない
    /// 画面はこの間、中身の代わりに案内を出す (RootView)
    @Published private(set) var isUnread = false
    /// isUnread の間に書かなかった保存の数。読めた後の初めての保存で監査へ残す
    private(set) var skippedSaves = 0
    private let read: (URL) throws -> Data
    /// 読めていなかった保存データを、初めて読めた時に1回だけ呼ぶ
    var onFirstRead: (() -> Void)?

    /// [fileURL] [read] はテストで端末の保存データを上書きしないためと、読めない状態を作るための差し替え口。アプリは渡さない
    init(fileURL: URL? = nil, read: @escaping (URL) throws -> Data = { try Data(contentsOf: $0) }) {
        self.read = read
        if let fileURL {
            self.fileURL = fileURL
        } else {
            let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
                .appendingPathComponent("CalendarAlarm", isDirectory: true)
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            self.fileURL = dir.appendingPathComponent("store.json")
        }
        // 同梱プリセット (#147) を Library/Sounds へ先に置く。選択肢の表示と
        // AlertSound.named の参照が、音の有無を Library/Sounds で見るため
        let presetFailures = AlarmSoundLibrary.installBundledPresets()
        if let data = load(isFirst: true) {
            // 旧版で保存した AI のキーとモデルを端末から消す。読み込みでは落ちるだけで
            // ファイルに残るので、決定7のとおり起動時に書き直す
            if let raw = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
               raw["openRouterApiKey"] != nil || raw["openRouterModel"] != nil {
                save()
            }
        }
        // 置けなかった同梱の音は一覧に出さず、選んであれば既定音で鳴る。
        // 何も残さないと「ベルのはずが標準の音で鳴った」の原因を追えないので、読み込んだ記録の後ろへ足す
        for failure in presetFailures {
            audit("SOUND_ERR", "preset \(failure)")
        }
    }

    /// ディスクの状態を読み直し、loadedAt を進める。
    /// WHY: 音の片付けは loadedAt より後に置かれたファイルを残す。長く生きているアプリで読み直さないと、使わなくなった音が溜まり続ける。
    /// 保存キューの未完了書き込みを先に flush してから読む。最後の保存が失敗している間は、読まずに loadedAt も進めない
    func reload() {
        if holdsReload, !isUnread {
            reloadWaiting = true
            return
        }
        // WHY: 保存に失敗した後のディスクは手元より古い。読み直すと、OS に予約したタイマーの行が消え、止める術が無いまま鳴る
        guard flush() else { return }
        load(isFirst: false)
    }

    /// true の間の reload は、false に戻した時まで待たせる。
    /// WHY: 再同期は始めに読んだ状態で要る予約を決め、最後に手元の行と比べて余りを取り消す。途中で中身が入れ替わると、
    /// 計画に無い行が全部余りに見える。タイマーとスヌーズの子は、取り消すと作り直せない
    var holdsReload = false {
        didSet {
            guard !holdsReload, reloadWaiting else { return }
            reloadWaiting = false
            reload()
        }
    }
    private var reloadWaiting = false

    /// まだ読めていなければ読み直す。state が本物なら true
    @discardableResult
    func loadIfUnread() -> Bool {
        if isUnread { load(isFirst: false) }
        return !isUnread
    }

    /// 読めて state に入れた時だけ、その中身を返す
    @discardableResult
    private func load(isFirst: Bool) -> Data? {
        loadedAt = Date()
        let data: Data
        do {
            data = try read(fileURL)
        } catch {
            let code = (error as? CocoaError)?.code
            if code == .fileReadNoSuchFile || code == .fileNoSuchFile {
                // 初回の起動。守る保存データが無いので、空から始めて書いてよい
                if isUnread { isUnread = false }
                skippedSaves = 0
            } else if isFirst {
                // NOTE: 1度読めた後に読めなくなっても、手元の state は本物なので印を付けない
                isUnread = true
            }
            return nil
        }
        let wasUnread = isUnread
        if wasUnread { isUnread = false }
        guard let loaded = Self.decodePersisted(data) else { return nil }
        state = loaded
        AlarmSoundLibrary.currentDefault = loaded.alarmSoundFile
        if wasUnread { onFirstRead?() }
        return data
    }

    /// 保存済みの状態のファイルがあるか
    var hasSavedFile: Bool { FileManager.default.fileExists(atPath: fileURL.path) }

    /// ディスクに保存済みの状態。保存が失敗していれば手元の state と違う。手元の state は変えない
    func savedState() -> Persisted? {
        saveQueue.sync {}
        guard let data = try? read(fileURL) else { return nil }
        return Self.decodePersisted(data)
    }

    /// 前の版の形なら、読んだ所で今の形に直して返す。次の保存で新しい形がディスクに載る
    nonisolated static func decodePersisted(_ data: Data, zone: TimeZone = .current) -> Persisted? {
        guard let loaded = try? JSONDecoder().decode(Persisted.self, from: data) else { return nil }
        return AllDayMigration.apply(loaded, zone: zone)
    }

    /// 保存の列を書き切るまで待つ。最後の保存がディスクに載らなかったら false
    @discardableResult
    func flush() -> Bool { saveQueue.sync { lastSave.succeeded } }

    /// 書き出しは直列キューで原子的に (tmp → rename)。呼び出し順=書き込み順なので最後の保存が常に最新。
    func save() {
        if isUnread {
            skippedSaves += 1
            return
        }
        // WHY: 読めた時にすぐ書くと、利用者が何も変えていないのに保存データ全体を書き直す。次の保存に載せる
        if skippedSaves > 0 {
            let skipped = skippedSaves
            skippedSaves = 0
            Self.appendAudit(&state, "STORE_UNREAD", "保存データを読めない間の保存 \(skipped)件を書かなかった")
        }
        let snapshot = state
        saveQueue.async { [fileURL, lastSave] in
            do {
                let data = try JSONEncoder().encode(snapshot)
                let tmp = fileURL.appendingPathExtension("tmp")
                try data.write(to: tmp, options: .atomic)
                _ = try FileManager.default.replaceItemAt(fileURL, withItemAt: tmp)
                lastSave.succeeded = true
            } catch {
                lastSave.succeeded = false
            }
        }
    }

    func mutate(_ f: (inout Persisted) -> Void) {
        // WHY: 空の state に足すと、次に読めた時に上書きされて消える。読めるようになっていれば、本物に足す
        loadIfUnread()
        f(&state)
        save()
    }

    /// NOTE: Engine が Store を持つので、Store からは参照せずここで知らせる。引数は再同期の理由 (#256)
    /// mutate では知らせない。再同期自身が mutate で書くため、止まらなくなる
    var onScheduleSettingsChanged: ((String) -> Void)?

    private func scheduleSettingsChanged(_ reason: String) { onScheduleSettingsChanged?(reason) }

    // MARK: - settings

    /// 「何分前」を選んだら「カレンダーの通知どおり」は外す (Android の setDefaultMinutesBefore と同じ, #482)
    func setDefaultMinutes(_ v: Int) {
        mutate {
            // WHY: 「通知どおり」の間は取り込みが OFF でも通知で鳴り、スイッチも入って見える。外した途端に通知が鳴らなくなるのを防ぐ
            if $0.followCalendarReminders { $0.importEventReminders = true }
            $0.defaultMinutesBefore = v
            $0.followCalendarReminders = false
        }
        scheduleSettingsChanged("default")
    }
    /// 「カレンダーの通知どおり」を選ぶ・外す (#482)。保存済みの「何分前」は残す (外した時に戻る)
    func setFollowCalendarReminders(_ v: Bool) {
        mutate {
            $0.followCalendarReminders = v
            // WHY: 「何分前」を選んだカレンダーは「通知どおり」でも取り込みの値を見る。OFF のまま残すと、スイッチは入って見えるのに通知で鳴らない (#207)
            if v { $0.importEventReminders = true }
        }
        scheduleSettingsChanged("follow calendar")
    }
    /// 新しく作るアラームの初期値。スヌーズは「いつものスヌーズ」から始める (#217)
    var newAlarmDraft: StandaloneAlarmDTO {
        StandaloneAlarmDTO(hour: 8, minute: 0, snoozeMinutes: state.defaultSnoozeMinutes)
    }
    func setDefaultSnooze(_ v: Int) {
        mutate { $0.defaultSnoozeMinutes = v }
        scheduleSettingsChanged("default")
    }
    func toggleSnoozePreset(_ m: Int) { mutate { $0.snoozePresets = SnoozePresets.toggled($0.snoozePresets, m) } }
    func setWeatherEnabled(_ v: Bool) { mutate { $0.weatherEnabled = v } }
    /// 既定のアラーム音を変える。前の音のファイルは、どの予約の記録も指さなくなってから Engine が消す
    /// (鳴る直前・鳴動中・スヌーズ中の予約は前の音のまま鳴るため)
    func setAlarmSound(file: String?, label: String?) {
        mutate { $0.alarmSoundFile = file; $0.alarmSoundLabel = label }
        AlarmSoundLibrary.currentDefault = file
    }
    func setShowWeekNumbers(_ v: Bool) { mutate { $0.showWeekNumbers = v } }
    func setFirstWeekday(_ v: Int) { mutate { $0.firstWeekday = WeekDisplay.normalize(v) } }
    func setShowNextEvent(_ v: Bool) { mutate { $0.showNextEvent = v } }
    func setDefaultStartAction(_ a: EventAction) {
        mutate { $0.defaultStartAction = a.rawValue }
        scheduleSettingsChanged("default action")
    }
    func setDefaultReminderAction(_ a: EventAction) {
        mutate { $0.defaultReminderAction = a.rawValue }
        scheduleSettingsChanged("default action")
    }
    func clearRemovedTitleWords() { mutate { $0.removedTitleWords = nil } }
    func setEventTypeFilter(_ v: EventTypeFilter) {
        mutate { $0.eventTypeFilter = v }
        scheduleSettingsChanged("event type filter")
    }
    func setRingFree(_ v: Bool) {
        mutate { $0.eventTypeFilter.free = v }
        scheduleSettingsChanged("free events")
    }
    func toggleEventType(_ t: EventType) {
        // WHY: mutate の前に読んだ値で作ると、mutate の中で本物を読めた時に、ほかの種類の設定を初期値で上書きする
        mutate { s in
            switch t {
            case .birthday: s.eventTypeFilter.birthday.toggle()
            case .absence: s.eventTypeFilter.absence.toggle()
            case .workplace: s.eventTypeFilter.workplace.toggle()
            case .focusTime: s.eventTypeFilter.focusTime.toggle()
            case .task: s.eventTypeFilter.task.toggle()
            case .event: s.eventTypeFilter.event.toggle()
            }
        }
        scheduleSettingsChanged("event type filter")
    }
    func toggleInviteStatus(_ s: InviteStatus) {
        mutate { f in
            switch s {
            case .accepted: f.inviteFilter.accepted.toggle()
            case .tentative: f.inviteFilter.tentative.toggle()
            case .needsAction: f.inviteFilter.needsAction.toggle()
            case .declined: f.inviteFilter.declined.toggle()
            }
        }
        scheduleSettingsChanged("invite filter")
    }
    /// カレンダーの通知で鳴らすか。「カレンダーの通知どおり」は取り込みの設定に関わらず通知を使う (#482)
    var usesCalendarReminders: Bool { state.importEventReminders || state.followCalendarReminders }
    /// WHY: 「通知どおり」のまま取り込みだけ切っても、通知の時刻で鳴り続ける。切る時は一緒に外し、アプリの「何分前」に戻す (#207)。
    /// 入れ直しても「通知どおり」には戻さない。切っている間に見えていた「何分前」の札が、黙って外れるため
    func setImportEventReminders(_ v: Bool) {
        mutate {
            $0.importEventReminders = v
            if !v { $0.followCalendarReminders = false }
        }
        scheduleSettingsChanged("import reminders")
    }
    /// 全イベント共通の追加リマインダー (分リスト, #143)。重複は展開側で弾く
    func addExtraReminderOffset(_ m: Int) {
        mutate { $0.extraReminderOffsets = Array(Set($0.extraReminderOffsets + [m])).sorted() }
        scheduleSettingsChanged("common reminders")
    }
    func removeExtraReminderOffset(_ m: Int) {
        mutate { $0.extraReminderOffsets.removeAll { $0 == m } }
        scheduleSettingsChanged("common reminders")
    }
    func setMuteAll(_ v: Bool) {
        mutate { $0.muteAll = v }
        scheduleSettingsChanged("mute all")
    }
    func setConfirmAfterStop(_ v: Bool) { mutate { $0.confirmAfterStop = v } }
    func putStopConfirm(_ root: String, _ v: StopConfirmDTO) { mutate { $0.stopConfirms[root] = v } }
    func removeStopConfirm(_ root: String) { mutate { $0.stopConfirms.removeValue(forKey: root) } }
    func setThemeId(_ v: String) { mutate { $0.themeId = v } }
    func setWeatherLocation(_ v: String) { mutate { $0.weatherLocation = v.trimmingCharacters(in: .whitespacesAndNewlines) } }
    func setWeatherHeaderEnabled(_ v: Bool) { mutate { $0.weatherHeaderEnabled = v } }
    func setWeatherOnAlarmScreen(_ v: Bool) { mutate { $0.weatherOnAlarmScreen = v } }
    func addTimerPreset(_ p: TimerPresetDTO) { mutate { $0.timerPresets.append(p) } }
    func removeTimerPreset(_ p: TimerPresetDTO) { mutate { $0.timerPresets.removeAll { $0 == p } } }

    /// カスタム背景画像の保存先 (固定パス)。
    static var backgroundImageURL: URL {
        FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("CalendarAlarm/background.jpg")
    }

    /// 背景画像を固定パスに保存 (PhotosPicker からの Data をそのまま書く)。nil なら消す。書けなければ何も変えずに false を返す。
    /// [target] は試験の差し替え口。アプリは渡さない
    @discardableResult
    func setCustomBackground(data: Data?, to target: URL? = nil) -> Bool {
        let url = target ?? Store.backgroundImageURL
        if let data {
            do { try data.write(to: url, options: .atomic) } catch { return false }
        } else {
            try? FileManager.default.removeItem(at: url)
        }
        mutate { $0.hasCustomBackground = (data != nil) }
        return true
    }

    // MARK: - calendar prefs

    /// カレンダー単位のルール。何分前はカレンダーで選んだ値、無ければアカウントの「何分前」→ アプリの既定の順
    func rule(for calendarId: String) -> AlarmRuleDTO {
        // 保存したルールが無いカレンダーは、展開 (SharedBridge の defaultRule) と同じ全体の既定を使う
        var r = state.calendarRules[calendarId] ?? AlarmRuleDTO(minutesBefore: state.defaultMinutesBefore,
                                                                startAction: state.defaultStartAction,
                                                                reminderAction: state.defaultReminderAction)
        if !state.calendarMinutesChosen.contains(calendarId) {
            r.minutesBefore = accountSetting(forCalendar: calendarId).minutesBefore ?? state.defaultMinutesBefore
        }
        return r
    }

    /// このカレンダーで何分前を選んだか (false = 既定に従う)
    func isCalendarMinutesChosen(_ calendarId: String) -> Bool { state.calendarMinutesChosen.contains(calendarId) }

    /// カレンダーの何分前を選ぶ。nil で既定 (アカウント → アプリ) に戻す
    func setCalendarMinutes(_ calendarId: String, _ minutes: Int?) {
        mutate {
            var r = $0.calendarRules[calendarId] ?? AlarmRuleDTO(minutesBefore: $0.defaultMinutesBefore)
            if let m = minutes {
                r.minutesBefore = m
                $0.calendarMinutesChosen.insert(calendarId)
            } else {
                $0.calendarMinutesChosen.remove(calendarId)
            }
            $0.calendarRules[calendarId] = r
        }
        scheduleSettingsChanged("cal pref")
    }

    // MARK: - account settings (#74)

    func accountSetting(forCalendar calendarId: String) -> AccountSettingDTO {
        let account = state.calendars.first { $0.id == calendarId }?.accountKey ?? ""
        return state.accountSettings[account] ?? AccountSettingDTO()
    }

    func setAccountSetting(_ accountKey: String, _ setting: AccountSettingDTO) {
        mutate { $0.accountSettings[accountKey] = setting }
        scheduleSettingsChanged("account setting")
    }

    /// アカウントの「使う」「鳴らす」が両方 ON か
    func accountAllowsRing(_ calendarId: String) -> Bool {
        let a = accountSetting(forCalendar: calendarId)
        return a.use && a.ring
    }

    /// このアプリで使わないアカウントのカレンダーか (一覧にも出さない)
    func isHiddenCalendar(_ calendarId: String) -> Bool { !accountSetting(forCalendar: calendarId).use }

    /// 展開に渡すカレンダー単位のルール。アカウント設定を配下カレンダーへ当てはめる
    /// (Android の `AccountRules.apply` と同じ規則: 鳴らさないアカウントは止め、何分前はカレンダーで選んだ時だけそちらが勝つ)
    func effectiveCalendarRules() -> [String: AlarmRuleDTO] {
        // 選んでいない行の何分前は、ここでアプリの既定に揃えてからアカウントの既定を重ねる
        var out = state.calendarRules
        for (id, rule) in state.calendarRules where !state.calendarMinutesChosen.contains(id) {
            var r = rule; r.minutesBefore = state.defaultMinutesBefore; out[id] = r
        }
        for cal in state.calendars {
            let account = state.accountSettings[cal.accountKey] ?? AccountSettingDTO()
            let allows = account.use && account.ring
            if allows && account.minutesBefore == nil { continue }
            // 何も決めていないカレンダーはアプリ既定の動作 (開始/リマインダーの既定アクション) を引き継ぐ
            var r = out[cal.id] ?? AlarmRuleDTO(
                minutesBefore: state.defaultMinutesBefore,
                startAction: state.defaultStartAction,
                reminderAction: state.defaultReminderAction)
            if let m = account.minutesBefore, !state.calendarMinutesChosen.contains(cal.id) { r.minutesBefore = m }
            if !allows { r.enabled = false }
            out[cal.id] = r
        }
        return out
    }

    /// 「カレンダーの通知どおり」でも、選んだ「何分前」で鳴らすカレンダー (#482)。
    /// カレンダーで何分前を選んだ物と、アカウントで何分前を選んだ物 (shared の AccountRules と同じく通知どおりより具体的な指定)
    /// 保存値だけから決める純粋な計算なので、MainActor の外 (試験など) からも呼べるようにする
    nonisolated static func appOffsetCalendarIds(_ s: Persisted) -> Set<String> {
        var ids = s.calendarMinutesChosen
        for cal in s.calendars where s.accountSettings[cal.accountKey]?.minutesBefore != nil { ids.insert(cal.id) }
        return ids
    }

    func setCalendarRule(_ calendarId: String, _ rule: AlarmRuleDTO) {
        mutate { $0.calendarRules[calendarId] = rule }
        scheduleSettingsChanged("cal pref")
    }

    // MARK: - event overrides

    /// 今の指定の、触った項目だけを変える。指定が空になれば消す
    func updateOverride(instanceKey: String, _ change: (inout EventOverrideDTO) -> Void) {
        mutate { s in
            var ov = s.overrides[instanceKey] ?? EventOverrideDTO()
            // WHY: 印だけが残った指定を空と見分けるため、外してから比べる
            let originKey = ov.originKey
            ov.originKey = nil
            change(&ov)
            let isEmpty = ov == EventOverrideDTO()
            ov.originKey = originKey
            s.overrides[instanceKey] = isEmpty ? nil : ov
        }
    }
    func removeOverride(instanceKey: String) { mutate { $0.overrides.removeValue(forKey: instanceKey) } }
    /// 予定ごとの個別指定を丸ごと置き換える。元の回の印だけは今の物を残す。nil なら指定ごと消す
    func replaceOverride(instanceKey: String, with ov: EventOverrideDTO?) {
        mutate { s in
            if var ov {
                ov.originKey = ov.originKey ?? s.overrides[instanceKey]?.originKey
                s.overrides[instanceKey] = ov
            } else {
                s.overrides.removeValue(forKey: instanceKey)
            }
        }
    }
    func applyOverrideCarry(_ result: CarryResult) {
        guard !result.moved.isEmpty || !result.dropped.isEmpty || !result.originAdded.isEmpty else { return }
        mutate { $0.overrides = result.overrides }
        audit("OVERRIDE_CARRY", "moved=\(result.moved.count) dropped=\(result.dropped.count) origin=\(result.originAdded.count)")
    }

    // MARK: - standalone alarms

    /// 単発アラームの終端到達行を消す (消費リセット)。
    /// 再編集・再有効化で「1回のみ」が復活できるようにするためのもの。
    func deleteTerminalByAlarmId(_ alarmId: Int64) {
        mutate { Self.dropTerminal(&$0, alarmId: alarmId) }
    }

    private static func dropTerminal(_ s: inout Persisted, alarmId: Int64) {
        s.scheduled = s.scheduled.filter {
            $0.value.state == .pending || $0.value.instance.standaloneAlarmId != alarmId
        }
    }

    func upsertAlarm(_ a: StandaloneAlarmDTO) -> Int64 {
        var id = a.id
        mutate { s in
            if id == 0 {
                id = s.nextAlarmId
                s.nextAlarmId += 1
            }
            var copy = a; copy.id = id
            s.standaloneAlarms.removeAll { $0.id == id }
            s.standaloneAlarms.append(copy)
            // 有効な単発の保存は消費のリセット (Android upsertStandaloneAlarm と同じ)。
            // WHY: mutate を分けると、間で本物を読めた時に、空の状態で決めた番号で本物の別のアラームの行を消す
            if a.enabled && a.effectiveRepeatMode == "ONCE" { Self.dropTerminal(&s, alarmId: id) }
        }
        return id
    }
    func deleteAlarm(id: Int64) { mutate { $0.standaloneAlarms.removeAll { $0.id == id } } }
    func setAlarmEnabled(id: Int64, _ enabled: Bool) {
        var oneShot = false
        mutate { s in
            guard let i = s.standaloneAlarms.firstIndex(where: { $0.id == id }) else { return }
            s.standaloneAlarms[i].enabled = enabled
            oneShot = s.standaloneAlarms[i].effectiveRepeatMode == "ONCE"
        }
        // 単発の再有効化は消費のリセット
        if enabled && oneShot { deleteTerminalByAlarmId(id) }
    }

    // MARK: - scheduled instances

    func pendingScheduled() -> [String: Int64] {
        state.scheduled.compactMapValues { $0.state == .pending ? $0.instance.triggerAtMillis : nil }
    }

    /// via=boot で停止とみなした累計を1つ進める (#136)
    func incrementOffAppBootDismissed() { mutate { $0.offAppBootDismissedCount += 1 } }

    func setCapacityWait(_ v: CapacityWait?) {
        guard state.capacityWait != v else { return }
        mutate { $0.capacityWait = v }
    }

    func markState(_ id: String, _ st: InstanceState) {
        mutate { s in
            guard var r = s.scheduled[id] else { return }
            r.state = st
            s.scheduled[id] = r
        }
    }

    /// 予約した時刻の時計。試験で「予約が過去」の行を作るために差し替える
    var reservedClockMillis: () -> Int64 = { Int64(Date().timeIntervalSince1970 * 1000) }
    /// 端末の起動時刻の読み口。読むたびに聞く (時計を変えると値が動くため)。試験で再起動を再現するために差し替える
    var bootClockMillis: () -> Int64? = { SystemBoot.millis }

    /// 予約 id が新しく入った行 (初回・付け替え) と、OS へ予約を入れ直した直後 (`reserved: true`) には予約した時刻を押す。
    /// それ以外で同じ id のままなら前の時刻を引き継ぐ。呼び出し側が時刻を持ち回らなくても、再起動の前後を判定できるようにするため (#118)
    /// 同じ UUID で予約し直した時に前の時刻のままだと、再起動をまたいだ行を起動し続けた扱いにしてしまう
    func putScheduled(_ r: ScheduledRecord, reserved: Bool = false) {
        let reservedNow = reservedClockMillis()
        let bootNow = bootClockMillis()
        mutate {
            var rec = r
            if rec.alarmKitId == nil {
                rec.reservedAtMillis = nil
                rec.reservedBootMillis = nil
            } else if !reserved, let old = $0.scheduled[r.instance.id], old.alarmKitId == rec.alarmKitId {
                rec.reservedAtMillis = old.reservedAtMillis
                rec.reservedBootMillis = old.reservedBootMillis
            } else {
                rec.reservedAtMillis = reservedNow
                rec.reservedBootMillis = bootNow
            }
            $0.scheduled[r.instance.id] = rec
        }
    }

    /// WHY: 起動時刻は端末の時計を変えると動く。予約した時の値のままだと、時計を直した後に鳴って止めたアラームが
    /// 「予約のあとに再起動した」行に見えて鳴り直す。OS に予約が残っているのを見た時に、今の起動時刻へ揃える (#136)
    func confirmReservations(_ ids: [String], bootMillis: Int64) {
        let stale = ids.filter { state.scheduled[$0].map { $0.reservedBootMillis != bootMillis } ?? false }
        guard !stale.isEmpty else { return }
        mutate { s in
            for id in stale { s.scheduled[id]?.reservedBootMillis = bootMillis }
        }
    }

    func setReservationWatch(ringsAtMillis: Int64?) {
        guard state.reservationWatchRingsAtMillis != ringsAtMillis else { return }
        mutate { $0.reservationWatchRingsAtMillis = ringsAtMillis }
    }
    func removeScheduled(_ id: String) { mutate { $0.scheduled.removeValue(forKey: id) } }

    /// 7日より古い終了行を実削除 (Android 側と同じ保持期間)。
    func pruneOldInstances(nowMillis: Int64) {
        mutate { s in
            let cutoff = nowMillis - 7 * 24 * 3600 * 1000
            s.scheduled = s.scheduled.filter {
                $0.value.state == .pending || $0.value.instance.triggerAtMillis > cutoff
            }
        }
    }

    // MARK: - audit

    /// 鳴動時刻が直近24時間の「鳴らず」の件数 (予定画面と設定の「鳴動の状態」で同じものを使う)
    func recentMissedCount(nowMillis: Int64) -> Int {
        RingHistory.recentMissedCount(state.ringHistory, nowMillis: nowMillis)
    }

    /// atMillis は後から分かった出来事 (閉じている間に届いた通知) を起きた時刻で残す時だけ渡す。
    /// 一覧が時刻順のままになるよう、その時刻の位置に差し込む。
    /// ring には停止・スヌーズ・鳴らずの対象の予約を渡す。予約の行が後で消えても記録に残すため
    /// NOTE: detail に予定の題を書く種類を足したら、共有で題を伏せる shared の DiagnosticReport.TITLE_IN_DETAIL の "ios" にも足す (#287)
    func audit(_ type: String, _ detail: String, atMillis: Int64? = nil, ring: AlarmInstanceDTO? = nil) {
        mutate { Self.appendAudit(&$0, type, detail, atMillis: atMillis, ring: ring) }
    }

    private static func appendAudit(_ s: inout Persisted, _ type: String, _ detail: String, atMillis: Int64? = nil,
                                    ring: AlarmInstanceDTO? = nil) {
        let at = atMillis ?? Int64(Date().timeIntervalSince1970 * 1000)
        let entry = AuditEntry(id: s.nextAuditId, atMillis: at, type: type, detail: detail, instanceId: ring?.id,
                               triggerAtMillis: ring?.triggerAtMillis, title: ring?.title)
        let index = s.audit.lastIndex { $0.atMillis <= at }.map { $0 + 1 } ?? 0
        s.audit.insert(entry, at: index)
        s.nextAuditId += 1
        if s.audit.count > 50 { s.audit.removeFirst(s.audit.count - 50) }
        s.ringHistory = RingHistory.appending(s.ringHistory, entry)
    }

    // MARK: - cache

    func setCalendars(_ c: [CalendarSource]) { mutate { $0.calendars = c } }
    /// カレンダーから読めた予定を、読んだ時刻と一緒に残す
    func setLastEvents(_ e: [CalendarEventDTO], importedAtMillis: Int64) {
        mutate {
            $0.lastEvents = e
            $0.lastImportedAtMillis = importedAtMillis
        }
    }

    // MARK: - widget snapshot (App Group)

    nonisolated static func widgetPayload(next: AlarmInstanceDTO?, importedAtMillis: Int64?) -> [String: Any] {
        var payload: [String: Any] = [:]
        if let next {
            payload["title"] = next.title
            payload["triggerAtMillis"] = next.triggerAtMillis
        }
        payload["importedAtMillis"] = importedAtMillis
        return payload
    }

    /// ウィジェットが読む「次のアラーム」スナップショットを共有コンテナに書く。
    func writeWidgetSnapshot() {
        guard let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: "group.com.calendaralarm.ios") else { return }
        let next = state.nextBooked(after: Int64(Date().timeIntervalSince1970 * 1000))
        let payload = Self.widgetPayload(next: next, importedAtMillis: state.lastImportedAtMillis)
        let url = container.appendingPathComponent("next_alarm.json")
        try? JSONSerialization.data(withJSONObject: payload).write(to: url, options: .atomic)
    }
}

extension ScheduledRecord {
    /// NOTE: OS に断られた行も待機中のまま残るが、予約 id が無いので鳴らない
    func isBooked(after nowMillis: Int64) -> Bool {
        state == .pending && alarmKitId != nil && instance.triggerAtMillis > nowMillis
    }
}

extension Store.Persisted {
    /// 次に鳴る予約。設定・予定の画面とウィジェットで同じ判定を使う
    func nextBooked(after nowMillis: Int64) -> AlarmInstanceDTO? {
        scheduled.values.filter { $0.isBooked(after: nowMillis) }.map { $0.instance }
            .min { $0.triggerAtMillis < $1.triggerAtMillis }
    }
}

// MARK: - 後方互換デコード
// フィールド追加時に旧 store.json の欠落キーで全体が初期化されるのを防ぐ。
// extension 内 init なので memberwise init は残る。

extension Store.Persisted {
    /// 前の版の保存データにだけある欄
    private enum OldCodingKeys: String, CodingKey { case titleCodes }

    init(from decoder: Decoder) throws {
        let c = try decoder.container(keyedBy: CodingKeys.self)
        defaultMinutesBefore = try c.decodeIfPresent(Int.self, forKey: .defaultMinutesBefore) ?? 0
        defaultSnoozeMinutes = try c.decodeIfPresent(Int.self, forKey: .defaultSnoozeMinutes) ?? 10
        snoozePresets = try c.decodeIfPresent([Int].self, forKey: .snoozePresets) ?? SnoozePresets.defaults
        weatherEnabled = try c.decodeIfPresent(Bool.self, forKey: .weatherEnabled) ?? true
        defaultStartAction = try c.decodeIfPresent(String.self, forKey: .defaultStartAction) ?? EventAction.alarm.rawValue
        defaultReminderAction = try c.decodeIfPresent(String.self, forKey: .defaultReminderAction) ?? EventAction.alarm.rawValue
        // WHY: 知らせのためだけの欄なので、形が違って読めなくても、ほかの設定とアラームは残す
        let words = (try? c.decodeIfPresent(RemovedTitleWords.self, forKey: .removedTitleWords))
            ?? (try? decoder.container(keyedBy: OldCodingKeys.self).decodeIfPresent(RemovedTitleWords.self, forKey: .titleCodes))
        removedTitleWords = words.flatMap { $0.isEmpty ? nil : $0 }
        inviteFilter = try c.decodeIfPresent(InviteFilter.self, forKey: .inviteFilter)
            ?? InviteFilter(accepted: true, tentative: true, needsAction: true, declined: false)
        eventTypeFilter = try c.decodeIfPresent(EventTypeFilter.self, forKey: .eventTypeFilter) ?? EventTypeFilter()
        // キーが無い=新規のみ ON。旧データに保存済みの値は識別不能のため維持する
        importEventReminders = try c.decodeIfPresent(Bool.self, forKey: .importEventReminders) ?? true
        muteAll = try c.decodeIfPresent(Bool.self, forKey: .muteAll) ?? false
        // キーが無い=この版より前から使っている端末。鳴る時刻が勝手に変わらないよう OFF のまま (#482)
        followCalendarReminders = try c.decodeIfPresent(Bool.self, forKey: .followCalendarReminders) ?? false
        confirmAfterStop = try c.decodeIfPresent(Bool.self, forKey: .confirmAfterStop) ?? true
        stopConfirms = try c.decodeIfPresent([String: StopConfirmDTO].self, forKey: .stopConfirms) ?? [:]
        themeId = try c.decodeIfPresent(String.self, forKey: .themeId) ?? "default"
        hasCustomBackground = try c.decodeIfPresent(Bool.self, forKey: .hasCustomBackground) ?? false
        weatherLocation = try c.decodeIfPresent(String.self, forKey: .weatherLocation) ?? ""
        weatherHeaderEnabled = try c.decodeIfPresent(Bool.self, forKey: .weatherHeaderEnabled) ?? true
        weatherOnAlarmScreen = try c.decodeIfPresent(Bool.self, forKey: .weatherOnAlarmScreen) ?? true
        alarmSoundFile = try c.decodeIfPresent(String.self, forKey: .alarmSoundFile)
        alarmSoundLabel = try c.decodeIfPresent(String.self, forKey: .alarmSoundLabel)
        showWeekNumbers = try c.decodeIfPresent(Bool.self, forKey: .showWeekNumbers) ?? false
        extraReminderOffsets = try c.decodeIfPresent([Int].self, forKey: .extraReminderOffsets) ?? []
        showNextEvent = try c.decodeIfPresent(Bool.self, forKey: .showNextEvent) ?? true
        firstWeekday = WeekDisplay.normalize(try c.decodeIfPresent(Int.self, forKey: .firstWeekday) ?? WeekDisplay.defaultFirstWeekday)
        timerPresets = try c.decodeIfPresent([TimerPresetDTO].self, forKey: .timerPresets) ?? TimerPresets.defaults
        calendarRules = try c.decodeIfPresent([String: AlarmRuleDTO].self, forKey: .calendarRules) ?? [:]
        // キーが無い旧データは、アプリ既定と違う分数の行だけを選んだ値とみなす。旧版はスイッチ等を触っただけでも
        // その時の既定を書き込んでいたため、既定と同じ値は「選んでいない」と扱う (Android の v5→v6 移行と同じ規則)
        calendarMinutesChosen = try c.decodeIfPresent(Set<String>.self, forKey: .calendarMinutesChosen)
            ?? Set(calendarRules.filter { $0.value.minutesBefore != defaultMinutesBefore }.keys)
        accountSettings = try c.decodeIfPresent([String: AccountSettingDTO].self, forKey: .accountSettings) ?? [:]
        overrides = try c.decodeIfPresent([String: EventOverrideDTO].self, forKey: .overrides) ?? [:]
        standaloneAlarms = try c.decodeIfPresent([StandaloneAlarmDTO].self, forKey: .standaloneAlarms) ?? []
        scheduled = try c.decodeIfPresent([String: ScheduledRecord].self, forKey: .scheduled) ?? [:]
        audit = try c.decodeIfPresent([AuditEntry].self, forKey: .audit) ?? []
        offAppBootDismissedCount = try c.decodeIfPresent(Int.self, forKey: .offAppBootDismissedCount) ?? 0
        reservationWatchRingsAtMillis = try c.decodeIfPresent(Int64.self, forKey: .reservationWatchRingsAtMillis)
        capacityWait = try c.decodeIfPresent(CapacityWait.self, forKey: .capacityWait)
        if let saved = try c.decodeIfPresent([AuditEntry].self, forKey: .ringHistory) {
            ringHistory = saved
        } else {
            // 前の版の保存データ: 記録が無いので、残っている予約の行と監査ログから作り直す。
            // detail は Engine の MISSED と同じ書式 (Engine は MainActor なのでここでは自前で整形する)
            let fmt = DateFormatter()
            fmt.dateFormat = "M/d HH:mm"
            ringHistory = RingHistory.seed(
                audit: audit,
                missed: scheduled.values.filter { $0.state == .missed }.map {
                    let at = Date(timeIntervalSince1970: TimeInterval($0.instance.triggerAtMillis) / 1000)
                    return ($0.instance.id, $0.instance.triggerAtMillis, $0.instance.title,
                            "\($0.instance.title) @\(fmt.string(from: at))")
                },
                nowMillis: Int64(Date().timeIntervalSince1970 * 1000),
                titleById: Dictionary(scheduled.values.map { ($0.instance.id, $0.instance.title) }, uniquingKeysWith: { first, _ in first }))
        }
        nextAlarmId = try c.decodeIfPresent(Int64.self, forKey: .nextAlarmId) ?? 1
        nextAuditId = try c.decodeIfPresent(Int64.self, forKey: .nextAuditId) ?? 1
        allDayContract = try c.decodeIfPresent(Int.self, forKey: .allDayContract)
        calendars = try c.decodeIfPresent([CalendarSource].self, forKey: .calendars) ?? []
        lastEvents = try c.decodeIfPresent([CalendarEventDTO].self, forKey: .lastEvents) ?? []
        lastImportedAtMillis = try c.decodeIfPresent(Int64.self, forKey: .lastImportedAtMillis)
    }
}

/// 前の版のタイトルコードの設定に登録されていた言葉 (#203)。欄の名前は前の版の保存データと同じ
struct RemovedTitleWords: Codable, Hashable {
    var alwaysCodes: [String] = []
    var neverCodes: [String] = []

    var isEmpty: Bool { alwaysCodes.isEmpty && neverCodes.isEmpty }

    /// 知らせの本文
    var message: String {
        var lines: [String] = []
        if !alwaysCodes.isEmpty { lines.append(String(localized: "鳴らす言葉: \(alwaysCodes.joined(separator: " / "))\nこの言葉で鳴っていた予定は、カレンダーを「鳴らさない」にしていると鳴らなくなり、「通知のみ」にしていると通知だけになります。")) }
        if !neverCodes.isEmpty { lines.append(String(localized: "鳴らさない言葉: \(neverCodes.joined(separator: " / "))\nこの言葉で止めていた予定は、これから鳴ることがあります。")) }
        lines.append(String(localized: "この言葉での鳴らし分けは無くなりました。これからはカレンダーごとの設定のとおりに鳴ります。"))
        return lines.joined(separator: "\n\n")
    }
}

/// 鳴動画面で選べるスヌーズの分数 (#217)。決まりは Android と同じ shared の SnoozePresetChoices を読む
enum SnoozePresets {
    static let defaults = SnoozePresetRuleBridge.defaults
    /// 設定画面で選べる分数
    static let choices = SnoozePresetRuleBridge.all
    static let maxOnRingingScreen = SnoozePresetRuleBridge.maxOnRingingScreen

    /// 鳴動画面に並べる分数 (空なら空)
    static func onRingingScreen(_ saved: [Int]) -> [Int] { SnoozePresetRuleBridge.onRingingScreen(saved) }
    static func canAdd(_ current: [Int]) -> Bool { SnoozePresetRuleBridge.canAdd(current) }
    /// 上限を入れる前の版で、上限より多く保存した一覧か
    static func isOverLimit(_ current: [Int]) -> Bool { SnoozePresetRuleBridge.isOverLimit(current) }
    static func toggled(_ current: [Int], _ m: Int) -> [Int] { SnoozePresetRuleBridge.toggled(current, m) }
}

struct CapacityWait: Codable, Hashable {
    var count: Int
    var reservedThroughMillis: Int64? = nil
    /// NOTE: 遠い予約が枠を占め、それより近い回が予約待ちになっている。前の版の保存には無いので Optional
    var nearerIsWaiting: Bool? = nil

    /// NOTE: 件数が同じ間も書くと、裏の再同期のたびに同じ行が増えて50件の記録が埋まる (#263)
    static func auditDetail(previous: CapacityWait?, waiting: Int) -> String? {
        guard waiting > 0, previous?.count != waiting else { return nil }
        return "予約待ち \(waiting)件"
    }

    /// NOTE: 近い予定が予約待ちに回り遠い予約が残ることがある。一番遠い予約の時刻を出すと、その間も予約済みに見える (#264)
    /// 同じ時刻の一部だけが待つ事もあるので、最初の待ちと同じ時刻は含めない
    static func reservedThrough(reserved: [Int64], waiting: [Int64]) -> Int64? {
        guard let first = waiting.min() else { return nil }
        return reserved.filter { $0 < first }.max()
    }

    /// NOTE: 断られた回は入れない。案内が「使わないアラームをオフにする」で、枠を空けても直らないため。断られた回は失敗の行に出る
    static func isNearerWaiting(reserved: [Int64], waiting: [Int64]) -> Bool {
        guard let firstWaiting = waiting.min(), let lastReserved = reserved.max() else { return false }
        return firstWaiting < lastReserved
    }
}

/// 最後の保存の成否。Store.saveQueue の中だけで触る
private final class LastSave: @unchecked Sendable {
    var succeeded = true
}

/// 終日の開始が現地0時だった頃の保存データを、その日付の UTC 0時に付け替える (#276)。
/// 付け替えないと、終日の予定に付けた「鳴らさない」などの指定が、予定と結び付かなくなる
enum AllDayMigration {
    private static let dayMillis: Int64 = 86_400_000

    static func apply(_ old: Store.Persisted, zone: TimeZone) -> Store.Persisted {
        guard (old.allDayContract ?? 0) < 1 else { return old }
        var s = old
        s.allDayContract = 1
        for i in s.lastEvents.indices where s.lastEvents[i].allDay {
            let event = s.lastEvents[i]
            let start = legacyContractStart(event.startMillis, zone: zone)
            // NOTE: 夏時間の1時間と「23:59:59」の1秒は、日数に丸めて吸う
            let days = max(1, (event.endMillis - event.startMillis + dayMillis / 2) / dayMillis)
            s.lastEvents[i].startMillis = start
            s.lastEvents[i].endMillis = start + days * dayMillis
            guard start != event.startMillis else { continue }

            let (oldKey, newKey) = (event.instanceKey, s.lastEvents[i].instanceKey)
            if let ov = s.overrides.removeValue(forKey: oldKey), s.overrides[newKey] == nil { s.overrides[newKey] = ov }
            // WHY: UTC より西では前から正しい日に鳴っている。止めた行の id も替えないと、更新の直後にもう1回鳴る。
            // 東では前の日に鳴った行なので、替えると正しい日の分まで止めた扱いになる
            if event.startMillis / dayMillis == start / dayMillis { rekeyFinished(&s.scheduled, from: oldKey, to: newKey) }
        }
        return s
    }

    /// 前の版の終日の開始を、その日付の UTC 0時にする。旅行などで、読んだ時と今の時間帯が違っても日付を守る
    static func legacyContractStart(_ old: Int64, zone: TimeZone) -> Int64 {
        let viaZone = AllDay.contractStart(fromEventKit: old, zone: zone)
        if viaZone == old || AllDay.localMidnight(ofContract: viaZone, zone: zone) == old { return viaZone }
        // NOTE: 現地0時は、UTC より東なら前の日の終わり側、西なら同じ日の始め側に来る。+13 (夏のニュージーランド) は前の日の11時、
        //       +13:45 (夏のチャタム諸島) は前の日の10時15分。
        //       +14 と -10 (ハワイ) は同じ10時、+13 と -11 (米領サモア) は同じ11時になり、時刻では見分けられない。
        //       どちらも住む人の多い方 (ハワイ・ニュージーランド) に合わせる。ずれるのは、もう片方で読んでから時間帯を変えて更新した時だけ
        let intoDay = old % dayMillis
        return old - intoDay + (intoDay > 10 * 3_600_000 ? dayMillis : 0)
    }

    /// NOTE: 予約待ち・鳴動中・スヌーズ中の行の id は替えない。OS の予約の識別子を行の id から作るので、つながらなくなる。
    /// 予約待ちは再同期が予約し直し、鳴動中とスヌーズ中は Engine.legacyRowId が同じ回と見分ける
    private static func rekeyFinished(_ rows: inout [String: ScheduledRecord], from oldKey: String, to newKey: String) {
        let prefix = "ev:\(oldKey):"
        for (id, row) in rows where id.hasPrefix(prefix) && row.state != .pending {
            var moved = row
            moved.instance.eventId = newKey
            guard row.state == .dismissed || row.state == .missed else {
                rows[id] = moved
                continue
            }
            rows[id] = nil
            moved.instance.id = "ev:\(newKey):" + id.dropFirst(prefix.count)
            if rows[moved.instance.id] == nil { rows[moved.instance.id] = moved }
        }
    }
}
