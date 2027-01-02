import EventKit
import Foundation
import UserNotifications
import WidgetKit
#if canImport(AlarmKit)
import AlarmKit
#endif

/// 鳴動エンジン。Android 側 AlarmRepository.resync と同じ責務:
/// カレンダー読込 → shared 展開 → 差分プラン → 予約/取消/即時鳴動/期限切れ処理。
/// AlarmKit の約64件上限に収めるため、未来インスタンスは時刻順に capacity まで予約する。
@MainActor
final class Engine: ObservableObject {

    let store: Store
    let reader = EventKitReader()
    private let calendar: CalendarReading
    private let scheduler: AlarmScheduler
    /// resync が読む・消す・足す OS の通知
    private let notifications: NotificationCenterPort

    /// 展開ホライズン (Android と同じ 14 日)
    private let horizonDays = 14

    /// NOTE: 直近の resync で、鳴る回が1つ以上あったアラームの id。予約できたかは問わない
    private(set) var alarmIdsWithOccurrence: Set<Int64> = []

    /// 端末の最終起動時刻。書き残しが無くても、起動し続けたまま消えた予約を止めた扱いにする判定に使う (#118)。
    /// テストが差し替える
    var bootMillis: Int64? {
        get { store.bootClockMillis() }
        set { store.bootClockMillis = { newValue } }
    }

    /// 展開に使う時間帯。試験が、流す時刻によらず現地の昼にするために差し替える
    var currentZone: () -> TimeZone = { .current }

    /// resync の今の時刻。試験で途中の時計を進めるための差し替え口
    var clockMillis: () -> Int64 = { Engine.nowMillis }
    /// 取り消したアラームが消えたかを見直すまでの待ち。試験で実時間を待たないために差し替える
    var waitBeforeRecheck: () async -> Void = { try? await Task.sleep(nanoseconds: 100_000_000) }

    /// 鳴動中のインスタンス id (RingingView 用)
    @Published var alertingIds: Set<String> = []

    /// OS へ予約を渡している最中の取り込み音 (名前 → 本数)。予約が記録に載る前に
    /// 音の片付けが走っても、これから鳴る音を消さないために数える。
    /// 音の置き場は端末に1つで、どの Engine の片付けも同じ場所を消すので、エンジンごとでなくアプリ全体で数える
    private static var inFlightSounds: [String: Int] = [:]

    /// 予約を書き換える処理 (resync・音の入れ直し) を1本ずつ流すための列の末尾。
    /// どちらも途中で await するので、並んで走ると片方が古い写しで相手の予約を上書きする
    private var reservationQueueTail: Task<Void, Never>?

    /// 記録だけ先に置いて、OS への予約を列で待っているスヌーズの子の id。
    /// 待っている間に走った resync は、この子を計画に入れていない (計画を作った後に置かれた) ので、
    /// 記録を外すことがある。外れても予約の側が取り直せるよう、印は記録と別に持つ
    private var snoozeChildrenAwaitingBooking: Set<String> = []
    /// 予約を待つ間に取り消された子の id。予約の側はこれを見て、書き戻さずに終わる
    private var cancelledAwaitingChildren: Set<String> = []

    /// アプリ自身が作った Engine の数 (差し替え口なしで作ったもの)。試験の母体が自分の Engine を動かしていないことの確認用
    private(set) static var appEngineCount = 0

    /// アプリが使うただ1つの Engine。画面と裏の再同期 (BackgroundResync) の両方がこれを使う。
    /// WHY: 別々に作ると、後から保存した側が古い写しで相手の分を上書きする。裏で入れて鳴り、止められた行が消え、
    /// 次の resync で入り直して鳴り直す。画面より先に裏の受け口が動くこともあるので、先に使う側が作る
    static var shared: Engine {
        if let made = sharedIfMade { return made }
        let engine = Engine()
        sharedIfMade = engine
        return engine
    }
    /// 読めていなかった保存データを初めて読めた時に呼ぶ。読めるまで待たせた通知の知らせを流す (NotificationPresenter)
    var onSavedDataFirstRead: (() -> Void)?

    /// 試験が、端末の保存データと予約に触る本物を作らせずに差し替えるための口。アプリは触らない
    static var sharedIfMade: Engine?

    /// [scheduler] [store] [notifications] [calendar] はテストで OS の予約失敗を再現し、端末の保存データと
    /// 通知の予約を触らないための差し替え口。アプリは渡さない
    init(scheduler: AlarmScheduler? = nil, store: Store? = nil, notifications: NotificationCenterPort? = nil,
         calendar: CalendarReading? = nil) {
        if scheduler == nil { Self.appEngineCount += 1 }
        self.store = store ?? Store()
        self.notifications = notifications ?? SystemNotificationCenter()
        self.calendar = calendar ?? reader
        if let scheduler {
            self.scheduler = scheduler
        } else if #available(iOS 26.0, *) {
            self.scheduler = AlarmKitScheduler()
        } else {
            self.scheduler = NotificationScheduler()
        }
        self.store.onScheduleSettingsChanged = { [weak self] reason in
            guard let self else { return }
            Task { await self.resync(reason: reason) }
        }
        // WHY: AlarmKit の知らせは状態が変わった時しか来ない。読めない間に鳴り始めたアラームは、読めた時に見直さないと
        // 鳴っているのに鳴動画面が出ず、アプリから止められない
        self.store.onFirstRead = { [weak self] in
            self?.reconcileAlarmKitState()
            self?.onSavedDataFirstRead?()
        }
        observeAlarmUpdates()
    }

    var usesRealAlarms: Bool { scheduler.usesRealAlarms }
    var schedulerAuthorized: Bool { scheduler.authorizationGranted }
    var schedulerUndetermined: Bool { scheduler.authorizationUndetermined }

    /// アラーム (AlarmKit、iOS 26 未満は通知) の許可だけを頼む。権限画面が1項目ずつ頼むのに使う
    func requestSchedulerAuthorization() async {
        await scheduler.requestAuthorization()
    }

    func authorizeScheduler() async {
        await scheduler.requestAuthorization()
        // MISSED 通知は AlarmKit とは別に UN の許可が要る。求めないと権限自体が
        // 永久に notDetermined のまま通知が一度も出ない。
        _ = try? await UNUserNotificationCenter.current()
            .requestAuthorization(options: [.alert, .sound, .badge])
    }

    // MARK: - AlarmKit 状態観測

    /// alarmUpdates を拾ってストアに反映する:
    /// alerting → FIRED / 消滅(ユーザーがアラートで停止) → DISMISSED / countdown → SNOOZED。
    private func observeAlarmUpdates() {
        guard #available(iOS 26.0, *), let ak = scheduler as? AlarmKitScheduler else { return }
        Task { [weak self] in
            for await _ in ak.updates {
                guard let self else { continue }
                self.reconcileAlarmKitState()
            }
        }
    }

    /// AlarmKit の一覧を読めず、見直しを飛ばした。知らせは状態が変わった時しか来ないので、次の resync でやり直す
    private var missedReconcile = false

    private func reconcileAlarmKitState() {
        // NOTE: 一覧を読めない時に空として進むと、鳴動中とスヌーズ中の行を全部「止めた」にする
        guard store.loadIfUnread() else { return }
        guard let live = scheduler.observedStatesIfReadable else {
            missedReconcile = true
            return
        }
        missedReconcile = false
        // UUID→instanceId は全予約行を決定的 UUID で逆引き
        for (id, rec) in store.state.scheduled {
            guard let state = live[ReservationUUID.from(id)] else {
                // 通知のみの予定は、予約時に .fired で記録され、もともと AlarmKit に無い。止めたことにして履歴に載せない
                if rec.instance.delivery == EventAction.notify.rawValue {
                    // WHY: アラームだった時の「鳴動中」が残ると、この回の予約をもう取り消せない (#222)
                    alertingIds.remove(id)
                    continue
                }
                // AlarmKit から消えた = ユーザーがアラートUIで完全に止めた
                if rec.state == .fired || rec.state == .snoozed {
                    let wasRinging = rec.state == .fired
                    store.markState(id, .dismissed)
                    store.audit("DISMISS_OFFAPP", rec.instance.title, ring: rec.instance)
                    // 鳴っていた予定のアラームを OS の画面で止めた: 確認と鳴り直しを付ける (#483)
                    if wasRinging { armStopConfirmIfNeeded(rec.instance) }
                    // スヌーズ子が pending で残っている限り単発は消費扱いにしない。
                    // ここで親を OFF にすると子の温存条件 (sa: 親 enabled) を壊し、
                    // 次回 resync で子が捨てられてスヌーズが鳴らなくなる。
                    let snoozeChildPending = rec.state == .snoozed
                        && Self.hasPendingSnoozeChild(of: id, in: store.state.scheduled)
                    if let aid = rec.instance.standaloneAlarmId, !snoozeChildPending {
                        disableConsumedOneShots([aid])
                    }
                    alertingIds.remove(id)
                    queueReservationWatchRemoval()
                }
                continue
            }
            switch state {
            case .alerting:
                if rec.state != .fired {
                    store.markState(id, .fired)
                    store.audit("FIRED", "\(rec.instance.title) (alerting)")
                    // 確認を待っていた鳴り直しが鳴り始めたら、確認の通知は消す (回数は覚えたまま, #483)
                    let root = StopConfirmRuleBridge.rootOf(id)
                    if store.state.stopConfirms[root]?.childId == id {
                        notifications.removeDelivered([Self.stopConfirmNotificationId(root)])
                    }
                }
                alertingIds.insert(id)
            case .countdown:
                // postAlert カウントダウン中 = ユーザーがアラートUIでスヌーズを押した
                if rec.state == .fired {
                    store.markState(id, .snoozed)
                    store.audit("SNOOZE", "\(id) (native)", ring: rec.instance)
                }
                alertingIds.remove(id)
            case .other:
                break
            }
        }
    }

    // MARK: - カレンダーの変更の見張り (#259)

    private var calendarChangeToken: NSObjectProtocol?
    private var calendarChangeCenter: NotificationCenter?
    /// 知らせをまとめるために待っている再同期。再同期を始める前に nil に戻す
    private var calendarChangePending: Task<Void, Never>?
    /// まとめている知らせの最初の時刻と、待っている再同期を始める時刻 (起動からのナノ秒)
    private var calendarChangeFirstAt: UInt64?
    private var calendarChangeFireAt: UInt64 = 0
    private var calendarChangeDelayNanos: UInt64 = 2_000_000_000
    private var calendarChangeMaxDelayNanos: UInt64 = 10_000_000_000
    private var calendarChangeIsForeground: @MainActor () -> Bool = { true }

    /// カレンダーの変更の知らせ (EKEventStoreChanged) の見張りを始める。もう始まっていれば何もしない。
    /// [center] [delayNanos] [maxDelayNanos] は試験の差し替え口。アプリは [isForeground] だけを渡す
    func startCalendarChangeWatch(center: NotificationCenter = .default, delayNanos: UInt64 = 2_000_000_000,
                                  maxDelayNanos: UInt64 = 10_000_000_000,
                                  isForeground: @escaping @MainActor () -> Bool) {
        guard calendarChangeToken == nil else { return }
        calendarChangeCenter = center
        calendarChangeDelayNanos = delayNanos
        calendarChangeMaxDelayNanos = maxDelayNanos
        calendarChangeIsForeground = isForeground
        calendarChangeToken = center.addObserver(forName: .EKEventStoreChanged, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor [weak self] in self?.calendarChanged() }
        }
    }

    /// 見張りをやめる。待っている再同期も取り消す
    func stopCalendarChangeWatch() {
        calendarChangePending?.cancel()
        calendarChangePending = nil
        calendarChangeFirstAt = nil
        if let token = calendarChangeToken { calendarChangeCenter?.removeObserver(token) }
        calendarChangeToken = nil
        calendarChangeCenter = nil
    }

    /// WHY: EventKit は1回の同期で知らせを続けて出すので、最後の知らせから待って1回だけ再同期する。
    /// 知らせが途切れない間も予約が古いままにならないよう、最初の知らせから数えた上限を超えては待たない。
    /// 前面にいない時の知らせは捨てる。前面に戻った時に再同期するので、裏で走らせても同じ事を2度するだけになるため
    private func calendarChanged() {
        guard calendarChangeToken != nil, calendarChangeIsForeground() else { return }
        let now = DispatchTime.now().uptimeNanoseconds
        let firstAt = calendarChangeFirstAt ?? now
        let fireAt = min(now + calendarChangeDelayNanos, firstAt + calendarChangeMaxDelayNanos)
        // NOTE: 上限まで延ばした待ちは、次の知らせで取り消さずそのまま流す
        if calendarChangePending != nil, fireAt <= calendarChangeFireAt { return }
        calendarChangeFirstAt = firstAt
        calendarChangeFireAt = fireAt
        calendarChangePending?.cancel()
        let delay = fireAt - now
        calendarChangePending = Task { @MainActor [weak self] in
            try? await Task.sleep(nanoseconds: delay)
            guard !Task.isCancelled, let self else { return }
            // WHY: 再同期の途中に来た次の知らせがこの Task を取り消すと、OS への予約の await が取り消しで落ちる
            self.calendarChangePending = nil
            self.calendarChangeFirstAt = nil
            guard self.calendarChangeIsForeground() else { return }
            await self.resync(reason: "calendar change")
        }
    }

    // MARK: - resync (中核)

    /// イベント/単発アラームを展開し、予約との差分を適用する。
    /// Android 版 resync の意味論を踏襲:
    /// - カレンダー読み取り失敗時は既存予約を維持 (「鳴らない」に倒さない)
    /// - PENDING のスヌーズ子インスタンスは desired に併合して残す
    /// - グレース幅を過ぎた PENDING は MISSED + 通知
    /// 展開に失敗して予約を直せなかった時と、保存データをまだ読めない時は nil を返す
    @discardableResult
    func resync(reason: String) async -> ResyncResult? {
        guard case .done(let result) = await resyncOutcome(reason: reason) else { return nil }
        return result
    }

    /// resync と同じ。できなかった時に、その理由が要る所で使う
    func resyncOutcome(reason: String) async -> ResyncOutcome {
        var outcome = ResyncOutcome.failed(.unread)
        // WHY: 順番を待つ間に前の回が予約を変えると、この回は「変更はありません」になる。時計のずれでやり直した分も同じ
        let changesBefore = bookingChanges
        // WHY: 順番を放した後に読むと、次の回がまた付け替えた後のキーになり、この回が断られた回の id と合わない
        var movedKeys: [String: String] = [:]
        await runExclusively {
            // WHY: 保存データを読めない間の空の状態で進むと、OS に入っている予約を「もう要らない」と見て取り消す
            guard self.store.loadIfUnread() else { return }
            outcome = await self.resyncNow(reason: reason)
            movedKeys = self.movedKeys
        }
        guard case .done(var result) = outcome else { return outcome }
        result.changed = bookingChanges != changesBefore
        result.movedKeys = movedKeys
        return .done(result)
    }

    /// 予定ごとの指定を変えた後の再同期。その予定の予約まで直せたら true
    func resyncAfterEventChange(_ instanceKey: String, reason: String) async -> Bool {
        guard case .done(let result) = await resyncOutcome(reason: reason) else { return false }
        // WHY: 予定の時刻が動いていると、指定は動いた後のキーへ移り、断られた予約もそのキーで返る。
        // 予定が元の時刻へ戻っている事もあるので、頼まれたキーも見る
        let prefixes = [instanceKey, result.movedKeys[instanceKey]].compactMap { $0 }.map { "ev:\($0):" }
        return result.calendarRead
            && !result.refusedIds.union(result.waitingIds).contains { id in prefixes.contains { id.hasPrefix($0) } }
    }

    /// 指定を付け替えた予定の、動く前のキー → 今のキー。
    /// WHY: 付け替えは、先に走っていた再同期や、時計のずれでやり直す前の試行で済んでいる事がある。1回分だけでは分からない
    private var movedKeys: [String: String] = [:]

    /// 再同期が OS の予約を入れた・取り消した回数
    private var bookingChanges = 0

    struct ResyncResult: Sendable {
        /// NOTE: 時刻で比べると、同じミリ秒に入った前の resync の予約と区別できない
        let bookedIds: Set<String>
        /// アラームの id → 枠が足りないか予約を断られて、入らなかった回のうち一番早い時刻
        let firstUnbookedMillis: [Int64: Int64]
        /// カレンダーの許可が無く、予定を読まずに終えたら false
        var calendarRead = true
        /// OS に予約を断られた回の id。通知だけの回も入れ、枠待ちは入れない
        var refusedIds: Set<String> = []
        /// 断られた回のうち、許可が無いせいの物が1つでもあった
        var refusedForPermission = false
        /// 予約の枠が空くのを待っている回の id
        var waitingIds: Set<String> = []
        /// 頼んでから終わるまでの間に、予約を入れた・入れ直した・取り消した回が1つでもあった
        var changed = false
        /// この回が終わった時の、動く前のキー → 今のキー
        var movedKeys: [String: String] = [:]
    }

    private func runExclusively(_ body: @escaping @MainActor () async -> Void) async {
        let previous = reservationQueueTail
        let task = Task { @MainActor in
            await previous?.value
            self.store.holdsReload = true
            await body()
            self.store.holdsReload = false
        }
        reservationQueueTail = task
        await task.value
    }

    enum ResyncFailure: String {
        /// 保存データをまだ読めない
        case unread
        /// 予定を展開できない
        case expand
        /// 途中で時計が大きく進み、始めに読んだ時刻で続けられない
        case stale
    }

    enum ResyncOutcome {
        case done(ResyncResult)
        case failed(ResyncFailure)
    }

    static let maxResyncAttempts = 3
    static let resyncStaleMillis: Int64 = 30_000

    /// 3回とも途中で時計がずれたら .stale。OS に入っている予約は残り、直すのは次の resync になる
    @discardableResult
    private func resyncNow(reason: String) async -> ResyncOutcome {
        for _ in 0..<Self.maxResyncAttempts {
            let outcome = await resyncOnce(reason: reason)
            if case .failed(.stale) = outcome { continue }
            return outcome
        }
        return .failed(.stale)
    }

    private func resyncOnce(reason: String) async -> ResyncOutcome {
        if missedReconcile { reconcileAlarmKitState() }
        cancellationRechecksLeft = Self.cancellationRechecksPerResync
        let now = clockMillis()
        let horizon = now + Int64(horizonDays) * 86_400_000
        let zone = currentZone().identifier

        // カレンダー読込 (権限無しでも既存予約は消さない: disabled 展開で desired から外すだけ)
        var events: [CalendarEventDTO] = []
        var calendarsOk = false
        if calendar.authorizationGranted {
            // 過去側はグレース幅でなく14日に広げる (Android と同じ)。スヌーズ連鎖が
            // 親予定の開始から長く伸びても liveEventKeys が親を見失わない。
            // 未来側は「何分前」の最大分だけ horizon より先まで読む (#143, Android と同じ)。
            // 開始が horizon より先でも、共通リマインダーなどの前倒しで鳴動が horizon 内に入るため。
            // 予約の範囲は shared の展開が鳴動時刻で horizon に切るので変わらない
            let leadMinutes = Self.fetchLeadMinutes(store.state)
            let fromMillis = now - Int64(horizonDays) * 86_400_000
            let untilMillis = horizon + Int64(leadMinutes) * 60_000
            events = calendar.events(
                from: Date(timeIntervalSince1970: TimeInterval(fromMillis) / 1000),
                to: Date(timeIntervalSince1970: TimeInterval(untilMillis) / 1000))
            store.setCalendars(calendar.calendars())
            // WHY: 繰り返しをやめた予定の指定を、残った回へ付け替えないため。前の版の記録 (nil) は分からないので繰り返しと見る
            let recurringSeries = Set(store.state.lastEvents.filter { $0.recurring != false }.map { "\($0.calendarId):\($0.id)" })
            // WHY: 読めない時に呼ぶと、どの指定も予定が消えたように見える。読めた時だけ引き継ぐ (#283)
            if let carry = SharedDomain.carryOverrides(CarryRequest(
                overrides: store.state.overrides, events: events, nowMillis: now, keepPastMillis: 86_400_000,
                fromMillis: fromMillis, untilMillis: untilMillis, recurringSeries: recurringSeries)) {
                store.applyOverrideCarry(carry)
                movedKeys = movedKeys.mapValues { carry.moved[$0] ?? $0 }.merging(carry.moved) { _, new in new }
            } else {
                store.audit("OVERRIDE_CARRY_FAIL", "shared carry returned nil")
            }
            // WHY: 指定より先に書くと、間でアプリが終わった時に、前は繰り返しだった事が分からなくなる
            store.setLastEvents(events, importedAtMillis: now)
            calendarsOk = true
        } else {
            store.audit("CAL_SKIP", "permission not granted (reason=\(reason))")
        }
        var s = store.state

        // 通知で鳴らす iOS (<26) は OS から鳴動の知らせが来ない。見逃し判定より先に、
        // 届いた証拠のある行を鳴動済みにする (しないと鳴った分まで MISSED になる)
        if !usesRealAlarms {
            let pendingIds = Set(await notifications.pendingRequestIds())
            // 通知センターに残っている通知は届いた証拠になり、届いた時刻も取れる
            var deliveredAt: [String: Int64] = [:]
            for n in await notifications.delivered() {
                deliveredAt[n.id] = n.atMillis
            }
            // 旧版は通知の予約に成功しても予約 id を残していなかった。OS に予約か届いた通知がある行は
            // 予約できていた行なので id を埋める (埋めないと予約失敗に見え、届いても見逃しになる)
            for id in Self.legacyRequestIds(Array(s.scheduled.values),
                                            knownRequestIds: pendingIds.union(deliveredAt.keys)) {
                if let rec = s.scheduled[id] {
                    store.putScheduled(ScheduledRecord(instance: rec.instance, state: rec.state, alarmKitId: id,
                                                       soundFile: rec.soundFile))
                }
            }
            s = store.state
            let outcome = Self.notificationOutcome(
                Array(s.scheduled.values), pendingRequestIds: pendingIds,
                deliveredAtById: deliveredAt, nowMillis: now)
            for (id, at) in outcome.delivered {
                markNotificationDelivered(id, deliveredAtMillis: at)
            }
            // 予約から消えただけで証拠が無い行。通知センターから消されたのか、時刻に通知がオフで
            // 出なかったのか区別できない。今も許可が無ければ出なかった側なので、下の見逃し判定に任せる
            if await notifications.isAuthorized() {
                for id in outcome.unconfirmed {
                    markNotificationUnconfirmed(id)
                }
            }
            s = store.state
        }

        // 期限切れ PENDING → MISSED + 通知。Android 同様 resync の先頭で処理する:
        // 終端判定・preserved ・プランは全てこれ以降の状態を見る (逆順だと
        // MISSED 化した行が preserved 経由で desired に復活して鳴り直す)。
        // アプリが見ていない間に停止ボタンで止められたアラームを先に終端化する (#61)。
        // 見逃し判定より前にやる: 先に見逃しにすると、止めたのに「見逃し」通知が出る。
        // 止めたかどうかは停止ボタンの intent の書き残しで決める。書き残しが付かない停止 (実機のロック画面スライド, #118) は、
        // 予約があった時と同じ起動のまま、鳴る時刻を過ぎて予約だけ消えた行を止めた扱いにして拾う。予約のあとに再起動した行は決めない。
        // OS が予約を消した証拠 (見張りか先の予約が無い) がある回は、書き残しの無い行を全部下の拾い直しに回す (#136)
        let stopLog = OffAppStopLog()
        settleLateCancellations(stopped: Set(stopLog.entries.keys))
        s = store.state
        let watch = scheduler.reservationWatchState
        if let liveIds = scheduler.liveReservationIdsIfReadable {
            let rows = Self.offAppRows(s)
            let isLive: (String) -> Bool = { liveIds.contains(ReservationUUID.from($0)) }
            let watchMissing = watch == .missing
                && ReservationWatch.isExpected(ringsAtMillis: s.reservationWatchRingsAtMillis, nowMillis: now)
            let evidence = OffAppStopPlan.lossEvidence(pending: rows, nowMillis: now, watchMissing: watchMissing, isLive: isLive)
            if evidence.detected {
                store.audit("RESERVATION_LOST", "見張り=\(watchMissing ? "無し" : "有り") 先の予約=\(evidence.lostFutureIds.count)件")
            }
            let boot = bootMillis
            let decision = OffAppStopPlan.decide(pending: rows, nowMillis: now, stopped: Set(stopLog.entries.keys),
                                                 bootMillis: boot, lossDetected: evidence.detected, isLive: isLive)
            if let boot { store.confirmReservations(rows.map { $0.id }.filter(isLive), bootMillis: boot) }
            for id in decision.consumed {
                guard let rec = store.state.scheduled[id] else { continue }
                store.markState(id, .dismissed)
                let via = stopLog.entries[id] != nil ? "intent" : "boot"
                // via=boot は「書き残しなしで OS の予約だけ消えた」行。OS が黙って予約を
                // 捨てた可能性を切り分けるため累計を別に残す (#136)
                if via == "boot" { store.incrementOffAppBootDismissed() }
                store.audit("DISMISS_OFFAPP", "\(rec.instance.title) @\(Self.hm(rec.instance.triggerAtMillis)) via=\(via)", ring: rec.instance)
            }
            disableConsumedOneShots(decision.oneShotAlarmIds)
            // 停止済みの保存は直列キューで遅れて書かれるが、書き残しの削除は UserDefaults へ即座に効く。
            // 保存が済む前にアプリが落ちると、行は PENDING のまま戻って止めた証拠だけが無くなり、拾い直されて鳴り直す。
            // なのでディスクに「停止済み」が載ったのを読み戻して確かめ、載っていない行の書き残しは残す
            // 今回止めた行だけでなく、前の回で止めたのにまだ載っていない行も数える。数えないと、保存が失敗し続ける間の
            // 2 回目の resync で、残したはずの書き残しを消してしまう (その行はもう PENDING ではなく rows に入らない)
            let onDisk = store.savedState()?.scheduled
            let unsaved = Set(stopLog.entries.keys.filter {
                store.state.scheduled[$0]?.state == .dismissed && onDisk?[$0]?.state != .dismissed
            })
            let newlyUnsaved = unsaved.intersection(decision.consumed)
            if !newlyUnsaved.isEmpty {
                store.audit("DISMISS_OFFAPP_UNSAVED", "停止済みがディスクに載らず書き残しを残した: \(newlyUnsaved.sorted().joined(separator: ","))")
            }
            // 使った書き残しと、待っている行がもう無い書き残しは消す (同じ id の別の回に効かせないため)
            let stillPending = Set(rows.map { $0.id }).subtracting(decision.consumed)
            stopLog.remove(Set(stopLog.entries.keys).subtracting(stillPending).subtracting(unsaved), nowMillis: now)
            s = store.state
        }

        let graceMillis = Int64(60 * 60 * 1000)
        var missedAlarmIds: Set<Int64> = []
        for rec in s.scheduled.values where rec.state == .pending && rec.instance.triggerAtMillis < now - graceMillis {
            store.markState(rec.instance.id, .missed)
            store.audit("MISSED", "\(rec.instance.title) @\(Self.hm(rec.instance.triggerAtMillis))", ring: rec.instance)
            notifyMissed(rec.instance)
            if let aid = rec.instance.standaloneAlarmId { missedAlarmIds.insert(aid) }
        }
        disableConsumedOneShots(missedAlarmIds)
        // WHY: 取り込みの知らせは予定の通知に場所を譲る。数に入れると、予定の通知を入れ直す空きが無いように見える
        let requestIds = await notifications.pendingRequestIds().filter { $0 != Self.importReminderId }
        let missingNotifyIds = await notifyIdsMissingFromSystem(requestIds: requestIds, listedAtMillis: clockMillis())
        s = store.state

        // 終端行は先に読む。同 id の蘇生防止と単発アラームの消費判定の両方で使う
        // (Android AlarmRepository.resync と同じ意味論)。
        var terminalIds = Set(s.scheduled.values
            .filter { Self.settledStates.contains($0.state) }
            .map { $0.instance.id })
        // 単発 (daysOfWeek 空) は一度終端に達したら二度と発行しない。
        // 展開は毎回「次の in-window 日付」へ同 id/新 id を発行するので、終端行が
        // 残る限り「1回のみ」の約束が破られて鳴り続ける。
        let consumedAlarmIds = Set(s.scheduled.values
            .filter { terminalIds.contains($0.instance.id) }
            .compactMap { $0.instance.standaloneAlarmId })

        // アカウント単位の設定 (#74) を当てはめたルール。展開とスヌーズ親の判定で同じものを使う
        let effectiveRules = store.effectiveCalendarRules()
        let expandReq = ExpandRequest(
            events: events,
            standalone: s.standaloneAlarms.filter {
                $0.effectiveRepeatMode != "ONCE" || !consumedAlarmIds.contains($0.id)
            },
            calendarRules: effectiveRules,
            overrides: s.overrides,
            disabledCalendarIds: [],
            nowMillis: now,
            horizonMillis: horizon,
            zoneId: zone,
            defaultMinutesBefore: s.defaultMinutesBefore,
            defaultSnoozeMinutes: s.defaultSnoozeMinutes,
            standaloneDays: horizonDays,
            defaultStartAction: s.defaultStartAction,
            defaultReminderAction: s.defaultReminderAction,
            inviteFilter: s.inviteFilter,
            eventTypeFilter: s.eventTypeFilter,
            importEventReminders: s.importEventReminders,
            muteAll: s.muteAll,
            commonExtraOffsets: s.extraReminderOffsets,
            followCalendarReminders: s.followCalendarReminders,
            appOffsetCalendarIds: Store.appOffsetCalendarIds(s)
        )
        guard var desired = SharedDomain.expand(expandReq)?.instances else {
            store.audit("RESYNC_FAIL", "shared expand returned nil")
            return .failed(.expand)
        }
        // WHY: 時刻が入る前の形の id の行がある回は、その行の id のまま扱う (#279)。止めた行なら下の判定で落ちて鳴り直さず、
        // 待機中の行なら OS の予約をそのまま使う。新しい id にすると、更新の直後に鳴っている・スヌーズ中のアラームが
        // もう1本鳴り、これから鳴る分は取り消しと予約の間でアプリが終わると鳴らない
        for i in desired.indices {
            if let legacyId = Self.legacyRowId(sameOccurrenceAs: desired[i], in: s.scheduled) { desired[i].id = legacyId }
        }
        // WHY: 通知のみの行は、OS が受け付けた時点で .fired になる。動作や時刻を変えた後まで決着として扱うと、
        // 通知は下の照合で消え、代わりのアラームも通知も入らない。鳴る前の行だけを外し、届いた通知は鳴り直さない (#222)
        // WHY: カレンダーを読めない回は予定が1つも出ない。消えた予定と取り違えて外すと、読めるまで作り直せない
        let outdated = calendarsOk
            ? Self.outdatedNotifyIds(s.scheduled, desired: desired, nowMillis: clockMillis()).union(missingNotifyIds)
            : []
        if !outdated.isEmpty {
            outdated.forEach { store.removeScheduled($0) }
            terminalIds.subtract(outdated)
            s = store.state
        }
        // 終了済み状態 (鳴動/停止/スヌーズ/見逃し) の同 id は蘇生させない。
        // 展開が同 id を再発行しても、ユーザーが「止めた」「スヌーズした」意味を守る。
        // ただし NOTIFY 配信の記録は予約時点で .fired 化されるため、展開が再発行
        // した未配信分 (dropped 側) は後段の notify 照合で「残す予約」に含める必要がある。
        let dropped = desired.filter { terminalIds.contains($0.id) }
        desired.removeAll { terminalIds.contains($0.id) }
        alarmIdsWithOccurrence = Set(desired.compactMap { $0.standaloneAlarmId })

        // スヌーズ中インスタンスの親がまだ「鳴らすべき」かの判定に使う。
        // 読み取り失敗時は空のまま (EVENT 温存経路で保護される)。
        let liveEventKeys: Set<String> = calendarsOk ? Set(events.filter {
            s.overrides[$0.instanceKey]?.action != EventAction.mute.rawValue &&
            (effectiveRules[$0.calendarId]?.enabled ?? true)
        }.flatMap { [$0.instanceKey, $0.legacyInstanceKey()].compactMap { $0 } }) : [] // NOTE: 前の版でスヌーズした終日の子は、古いキーのまま残る (#276)

        // 展開で再生成されない PENDING 系を理想状態へ持ち越す:
        // - タイマー (常に)
        // - スヌーズ子 (親が今も鳴動意思を持つ場合だけ — 親アラームの無効化・削除・
        //   予定ミュート後にスヌーズだけ鳴るのを防ぐ。親の照合はグレース窓を跨ぐ
        //   スヌーズが誤殺されないよう、sa: はアラーム有効性、ev: は予定の存続を見る)
        // - カレンダー読めない時のイベント由来 pending (読み取り失敗で消さない)
        let desiredIds = Set(desired.map { $0.id })
        let preserved = s.scheduled.values.filter { $0.state == .pending }.map { $0.instance }.filter { inst in
            guard !desiredIds.contains(inst.id) else { return false }
            if inst.kind == "TIMER" { return true }
            if inst.snoozeSeq > 0 {
                let root = inst.id.components(separatedBy: ":snz").first ?? inst.id
                if root.hasPrefix("sa:") {
                    let aid = Int64(root.dropFirst(3).split(separator: ":").first.map(String.init) ?? "")
                    return s.standaloneAlarms.contains { $0.id == aid && $0.enabled }
                }
                if root.hasPrefix("ev:") {
                    // id の末尾は ":b<分>" (開始基点) か ":d<分>" (終日の現地0時基点, #382)。
                    // 最後の区切りを外せば予定のキーに戻る
                    let key = root.dropFirst(3).components(separatedBy: ":").dropLast().joined(separator: ":")
                    return !calendarsOk || desiredIds.contains(root) || liveEventKeys.contains(key)
                }
                return !calendarsOk && inst.kind == "EVENT"
            }
            return !calendarsOk && inst.kind == "EVENT"
        }
        desired += preserved
        let fromYesterday = Self.standaloneRowsFromEarlierDay(expandReq, scheduled: s.scheduled, desiredIds: desiredIds)
        // 「1回のみ」はまだ使い切っていないので、展開は今日の回も出す。両方入れると2日続けて鳴る
        let onceIds = Set(s.standaloneAlarms.filter { $0.effectiveRepeatMode == "ONCE" }.map { $0.id })
            .intersection(fromYesterday.compactMap { $0.standaloneAlarmId })
        desired.removeAll { inst in inst.snoozeSeq == 0 && inst.standaloneAlarmId.map(onceIds.contains) == true }
        desired += fromYesterday

        // NOTIFY 用 UN 通知の照合: desired に残らない予約 (ミュート/削除/時刻変更)
        // は取り消す。これをしないと鳴るべきでない通知が残って実際に鳴る
        // dropped 側 (.fired 記録化で desired から落ちた未来の未配信 notify) も
        // 残す対象に含める — 含めないと予約済み通知が次回 resync で必ず消され
        // 「鳴るはずの通知が鳴らない」になる
        // カレンダーを読めない回は、アラームと同じく、受け付けてもらった予定の通知を残す
        let unreadable = calendarsOk ? [] : s.scheduled.values.filter {
            $0.state == .fired && $0.instance.kind == "EVENT"
        }.map { $0.instance }
        let notifyKeep = Set((desired + dropped + unreadable).filter {
            $0.delivery == EventAction.notify.rawValue
        }.map { "notify-\($0.id)" })
        let staleReqIds = requestIds.filter {
            $0.hasPrefix("notify-") && !notifyKeep.contains($0)
        }
        if !staleReqIds.isEmpty {
            notifications.removePending(staleReqIds)
            bookingChanges += 1
            store.audit("NOTIFY_CANCEL", "\(staleReqIds.count)件")
        }

        // OS 側で予約だけが消えた PENDING 行を拾い直す (再起動や OS 内部の破棄でストア上は PENDING だが
        // 実体は無い → 二度と鳴らない穴を塞ぐ。Android は毎回全件 AlarmManager へ再主張する方式で同じ問題を潰している)。
        // 記録は外さず、プランの入力から外して取り直させる: 取り直しに失敗しても、展開で作り直せないタイマーと
        // スヌーズ子の記録が残り、次の resync でまた試せる (外すと、権限が戻っても拾う相手が居ない)
        var unreserved: Set<String> = []
        if let lost = await scheduler.unreservedPendingIds(store.state.scheduled) {
            unreserved = lost
        } else if !scheduler.usesRealAlarms {
            // 通知の予約 (iOS 26 未満) も同じ。鳴る前なのに予約が無い行だけを見る
            for (id, rec) in store.state.scheduled
            where rec.state == .pending && rec.instance.delivery != EventAction.notify.rawValue
                && rec.instance.triggerAtMillis > now {
                if await !scheduler.hasReservation(instanceId: id) { unreserved.insert(id) }
            }
        }
        // WHY: 裏で走る途中にアプリが凍ると、解けるまでにアラームが鳴って止められていることがある。
        // 凍る前の時刻のまま進むと「まだ鳴っていないのに予約が消えた行」に見え、止めたアラームを鳴らし直す
        let drift = clockMillis() - now
        if abs(drift) > Self.resyncStaleMillis {
            store.audit("RESYNC_STALE", "\(reason): 途中で時計が\(drift / 1000)秒ずれた")
            return .failed(.stale)
        }
        // WHY: 上の待ちの間にも、タイマーの開始・スヌーズ・停止は記録を変える。計画は待つ前の写しから作ったので、そのまま
        // 今の記録と比べると、始めたばかりのタイマーは余りに見えて消え、いま止めた行は予約の無い行に見えて鳴り直す。
        // 取り消す・外すのは写しで待機中だった行だけにし、待ちの間に鳴った・止めた行は入れ直さない
        let plannedIds = Set(s.scheduled.filter { $0.value.state == .pending }.keys)
        desired.removeAll { settledMeanwhile($0.id) }
        // WHY: 取り消しを頼んだアラームが今消えたのは、予約を失ったのではない。下の「通知のみ」か入れ直しで片付く
        unreserved = unreserved.filter {
            plannedIds.contains($0) && !settledMeanwhile($0) && store.state.scheduled[$0]?.cancelRequested != true
        }
        // 予約が無く、もう鳴らす理由も無い行 (予定を消した等) は、取り消す相手が居ないのでここで外す
        let desiredNow = Set(desired.map { $0.id })
        for id in unreserved where !desiredNow.contains(id) {
            store.removeScheduled(id)
            unreserved.remove(id)
        }
        // どの行を取り直したかを残す。止めた行を取り直していないことを、監査の記録から確かめられるように (#61)
        if !unreserved.isEmpty {
            store.audit("RECOVER", "予約喪失 \(unreserved.count)件→再予約: \(unreserved.sorted().joined(separator: ","))")
        }
        // 予約 id を空にしておく。取り直しに失敗した行が「予約済み」に見えると、通知の照合 (notificationOutcome) が
        // OS から消えた行と取り違えて、見逃しではなく鳴った扱いにしてしまう。取り直しに成功すれば上書きされる
        for id in unreserved {
            guard let rec = store.state.scheduled[id], rec.alarmKitId != nil else { continue }
            store.putScheduled(ScheduledRecord(instance: rec.instance, state: .pending,
                                               alarmKitId: nil, soundFile: rec.soundFile))
        }

        // WHY: プランは id と時刻しか比べない。外さないと、通知のみに変えた予定がアラームのまま鳴る (#222)
        let silenced = Set(desired.filter {
            $0.delivery == EventAction.notify.rawValue && $0.triggerAtMillis > now
                && store.state.scheduled[$0.id].map { $0.instance.delivery != EventAction.notify.rawValue } == true
        }.map { $0.id })
        // WHY: 取り消しを頼んだアラームは、後から消えるかもしれない。アラームに戻した回は入れ直す
        let doubtful = Set(desired.filter {
            $0.delivery != EventAction.notify.rawValue && $0.triggerAtMillis > now
                && store.state.scheduled[$0.id]?.cancelRequested == true
        }.map { $0.id })
        let replanned = unreserved.union(silenced).union(doubtful)
        let plan = SharedDomain.plan(PlanRequest(
            desired: desired,
            scheduled: store.pendingScheduled().filter { !replanned.contains($0.key) },
            nowMillis: now
        )) ?? PlanResult(toSchedule: desired, toCancel: [], toFireNow: [])

        // 鳴動中のアラームは plan に関係なく絶対にキャンセルしない。
        // (resync 実行中に鳴り始めたアラームを差分が潰して「押してないのに
        //   止まった」事象を防ぐための防衛線)
        var alertingUuids = Set<UUID>()
        if #available(iOS 26.0, *), let ak = scheduler as? AlarmKitScheduler {
            alertingUuids = Set(ak.alertingAlarms.map { $0.id })
        }
        var cancelledCount = 0
        for id in plan.toCancel where plannedIds.contains(id) {
            var alertingOnOS = alertingIds.contains(id)
            if #available(iOS 26.0, *) {
                alertingOnOS = alertingOnOS || alertingUuids.contains(AlarmKitScheduler.uuid(from: id))
            }
            if alertingOnOS {
                store.audit("CANCEL_SKIP", "\(id): 鳴動中のため差分キャンセルを抑止")
                continue
            }
            if settledMeanwhile(id) { continue }
            await scheduler.cancel(instanceId: id, reservationId: store.state.scheduled[id]?.alarmKitId)
            store.removeScheduled(id)
            cancelledCount += 1
            bookingChanges += 1
        }

        // toFireNow (過去だがグレース内): AlarmKit は過去日時を予約できないので、
        // 記録は元時刻のまま・OS予約だけ最速の未来時刻にずらして実際に鳴らす。
        // fired 済み扱いで UI だけ出すと、アプリ非前面では音も通知も出ず無言消費になる。
        let fireNowIds = Set(plan.toFireNow.map { $0.id })
        var refusedForPermission = false
        var refusedNotifyIds: Set<String> = []
        var waitingNotifyIds: Set<String> = []
        var uncancelledCount = 0
        var notifyError: Error?
        func bookNotification(_ inst: AlarmInstanceDTO, atMillis: Int64?) async {
            do {
                switch try await submitEventNotification(inst, atMillis: atMillis) {
                case .booked:
                    if let atMillis {
                        store.audit("NOTIFY_SCHED", "\(inst.title) @\(Self.hm(atMillis))")
                    } else {
                        store.audit("NOTIFY", "\(inst.title)")
                    }
                case .alarmAlreadyRang: break
                case .noRoom: waitingNotifyIds.insert(inst.id)
                case .alarmRemains:
                    refusedNotifyIds.insert(inst.id)
                    uncancelledCount += 1
                }
            } catch {
                refusedNotifyIds.insert(inst.id)
                notifyError = error
                refusedForPermission = refusedForPermission || Self.isMissingPermission(error)
            }
        }
        /// NOTE: 過ぎた時刻の依頼は、OS が受け付けても届かない。待つ間に過ぎた回はその場で出す
        func bookFutureNotification(_ inst: AlarmInstanceDTO) async {
            await bookNotification(inst, atMillis: inst.triggerAtMillis > clockMillis() ? inst.triggerAtMillis : nil)
        }
        // WHY: 知らせが入ったまま予定の通知を足すと、64件を超えた分として予定の通知が捨てられることがある
        if calendarsOk, plan.toSchedule.contains(where: { $0.delivery == EventAction.notify.rawValue }) {
            notifications.removePending([Self.importReminderId])
        }
        // 未来分は時刻順 (スヌーズ子を最優先)
        let future = plan.toSchedule
            .filter { !fireNowIds.contains($0.id) && !silenced.contains($0.id) && $0.triggerAtMillis > now }
            .sorted { ($0.snoozeSeq > 0 ? Int64.min : $0.triggerAtMillis) < ($1.snoozeSeq > 0 ? Int64.min : $1.triggerAtMillis) }
        // WHY: アラームから通知のみに変えた回は、枠を1つ空ける。時刻の順のままだと、それより早い枠待ちがこの回では入らない
        // WHY: OS の通知の枠があふれると、遠い物から捨てられる。アラームを消した後で早い通知を入れると、替わりの通知が捨てられて
        // 何も鳴らない。ほかの通知を先に全部入れ、変えた回は早い順に直す。変えた回が無ければ、過ぎた時刻のアラームを待たせない
        let notifiedFirst = silenced.isEmpty ? [] : future.filter { $0.delivery == EventAction.notify.rawValue }
        for inst in notifiedFirst where !settledMeanwhile(inst.id) { await bookFutureNotification(inst) }
        let switched = plan.toSchedule.filter { silenced.contains($0.id) }.sorted { $0.triggerAtMillis < $1.triggerAtMillis }
        for inst in switched where !settledMeanwhile(inst.id) {
            await bookNotification(inst, atMillis: inst.triggerAtMillis)
        }

        // 予約カウントは既存の AlarmKit 予約 (toCancel 消化後) から始める。
        // 新規分だけ数えると温存分と合算で上限を超えて SCHEDULE_ERR になる。
        var scheduledCount = reservedAlarmCount ?? 0
        var refusedNow: [AlarmInstanceDTO] = []
        var bookedIds: Set<String> = []
        for inst in plan.toFireNow where !settledMeanwhile(inst.id) {
            // NOTIFY 配信はアラーム予約ではなく即時通知に倒す
            if inst.delivery == EventAction.notify.rawValue {
                await bookNotification(inst, atMillis: nil)
                continue
            }
            let shifted = AlarmInstanceDTO(
                id: inst.id,
                // WHY: 前の取り消しと通知を待つ間に時間が過ぎる。回の頭の時刻から数えると、もう過去になっていることがある
                triggerAtMillis: clockMillis() + Self.lateBookingLeadMillis,
                title: inst.title,
                kind: inst.kind,
                eventId: inst.eventId,
                standaloneAlarmId: inst.standaloneAlarmId,
                snoozeMinutes: inst.snoozeMinutes,
                soundUri: inst.soundUri,
                minutesBefore: inst.minutesBefore,
                eventStartMillis: inst.eventStartMillis,
                snoozeSeq: inst.snoozeSeq,
                delivery: inst.delivery
            )
            do {
                let r = try await reserve(shifted)
                store.putScheduled(ScheduledRecord(instance: inst, state: .pending, alarmKitId: r.id, soundFile: r.sound), reserved: true)
                scheduledCount += 1
                bookedIds.insert(inst.id)
                bookingChanges += 1
            } catch {
                refusedNow.append(inst)
                refusedForPermission = refusedForPermission || Self.isMissingPermission(error)
                store.audit("SCHEDULE_ERR", "\(inst.id): \(error.localizedDescription)")
                await clearLostReservation(inst.id)
                // NOTE: 入れ直しを断られると前の予約も消え、枠が1つ空く
                scheduledCount = reservedAlarmCount ?? scheduledCount
            }
        }

        // 未来分を時刻順に capacity まで予約
        var waiting: [AlarmInstanceDTO] = []
        var refused: [AlarmInstanceDTO] = []
        for inst in future where !settledMeanwhile(inst.id) {
            if inst.delivery == EventAction.notify.rawValue {
                // NOTIFY は AlarmKit 枠を消費せず UN 通知として時刻指定で予約する。
                // 発火時にアプリ側のコールバックは要らない — 記録は発火済み扱いで残し、
                // 展開が同 id を再生しても terminalIds が蘇生を防ぐ
                if silenced.isEmpty { await bookFutureNotification(inst) }
                continue
            }
            // NOTE: 時刻だけ変わった予約は OS の中で置き換わり、枠は増えない。待たせると前の時刻で鳴る
            let replaces = scheduler.reservedCountIfKnown != nil && store.state.scheduled[inst.id]?.alarmKitId != nil
            if !replaces && scheduledCount >= capacity {
                waiting.append(inst)
                continue
            }
            do {
                // WHY: 待つ間に時刻が過ぎた回は、過去の時刻では予約できない。過ぎた回と同じく少し先で鳴らす
                var booking = inst
                let current = clockMillis()
                if booking.triggerAtMillis <= current { booking.triggerAtMillis = current + Self.lateBookingLeadMillis }
                let r = try await reserve(booking)
                store.putScheduled(ScheduledRecord(instance: inst, state: .pending, alarmKitId: r.id, soundFile: r.sound), reserved: true)
                if !replaces { scheduledCount += 1 }
                bookedIds.insert(inst.id)
                bookingChanges += 1
            } catch {
                refused.append(inst)
                refusedForPermission = refusedForPermission || Self.isMissingPermission(error)
                store.audit("SCHEDULE_ERR", "\(inst.id): \(error.localizedDescription)")
                await clearLostReservation(inst.id)
                scheduledCount = reservedAlarmCount ?? scheduledCount
            }
        }

        // WHY: 通知の許可が無いと全部断られる。1件ずつ書くと、50件までの記録からほかの物が押し出される
        if let notifyError {
            store.audit("SCHEDULE_ERR", "通知のみ \(refusedNotifyIds.count - uncancelledCount)件: \(notifyError.localizedDescription)")
        }
        if uncancelledCount > 0 {
            store.audit("SCHEDULE_ERR", "通知のみ \(uncancelledCount)件: 前のアラームを取り消せない")
        }
        if !waitingNotifyIds.isEmpty {
            store.audit("CAPACITY_SKIP", "通知のみ \(waitingNotifyIds.count)件: 通知が予約の一覧に無いので、アラームを残した")
        }

        if let detail = CapacityWait.auditDetail(previous: store.state.capacityWait, waiting: waiting.count) {
            store.audit("CAPACITY_SKIP", detail)
        }
        if waiting.isEmpty {
            store.setCapacityWait(nil)
        } else {
            let reserved = store.state.scheduled.values
                .filter {
                    $0.state == .pending && $0.alarmKitId != nil
                        && $0.instance.delivery != EventAction.notify.rawValue && $0.instance.triggerAtMillis > now
                }
                .map { $0.instance.triggerAtMillis }
            let waitingMillis = waiting.map { $0.triggerAtMillis }
            store.setCapacityWait(CapacityWait(
                count: waiting.count,
                reservedThroughMillis: CapacityWait.reservedThrough(reserved: reserved, waiting: waitingMillis + (refusedNow + refused).map { $0.triggerAtMillis }),
                nearerIsWaiting: CapacityWait.isNearerWaiting(reserved: reserved, waiting: waitingMillis)))
        }

        if calendarsOk { await bookImportReminder(importedAtMillis: now) }
        await renewReservationWatch(watch, nowMillis: now)
        store.pruneOldInstances(nowMillis: now)
        // 止めた・見逃したで鳴る予約が無くなった音はここで片付く
        removeUnusedSounds()
        store.writeWidgetSnapshot()
        WidgetCenter.shared.reloadAllTimelines()
        store.audit("RESYNC", "\(reason): desired=\(desired.count) sched=\(plan.toSchedule.count) cancel=\(cancelledCount)")
        let unbooked = (refusedNow + waiting + refused).compactMap { inst in
            inst.standaloneAlarmId.map { ($0, inst.triggerAtMillis) }
        }
        return .done(ResyncResult(bookedIds: bookedIds, firstUnbookedMillis: Dictionary(unbooked, uniquingKeysWith: min),
                                  calendarRead: calendarsOk,
                                  refusedIds: refusedNotifyIds.union((refusedNow + refused).map { $0.id }),
                                  refusedForPermission: refusedForPermission, waitingIds: waitingNotifyIds.union(waiting.map { $0.id })))
    }

    /// 前の回で取り消しきれなかったアラームが OS から消えていれば、一緒に入れた通知だけの行にする。
    /// WHY: 待機中のまま残すと、OS が予約を失った・画面で止めたと取り違え、ほかのアラームの判定まで変わる (#222)。
    /// 停止ボタンの書き残しがある行は鳴って止められているので、ふつうの判定に任せる
    private func settleLateCancellations(stopped: Set<String>) {
        guard let live = scheduler.liveReservationIdsIfReadable else { return }
        for (id, rec) in store.state.scheduled
        where rec.state == .pending && rec.cancelRequested == true && !stopped.contains(id)
            && !live.contains(ReservationUUID.from(id)) {
            var inst = rec.instance
            inst.delivery = EventAction.notify.rawValue
            store.putScheduled(ScheduledRecord(instance: inst, state: .fired))
            bookingChanges += 1
        }
    }

    /// 決着した行の状態。展開が同じ回をまた出しても鳴らさない
    private static let settledStates: Set<InstanceState> = [.fired, .dismissed, .snoozed, .missed]

    /// 受け付けた通知の行のうち、まだ鳴る前で、今の理想状態と動作か時刻が違う (または理想状態に無い) 行の id
    private static func outdatedNotifyIds(_ scheduled: [String: ScheduledRecord], desired: [AlarmInstanceDTO],
                                          nowMillis: Int64) -> Set<String> {
        let wanted = Dictionary(desired.map { ($0.id, $0) }, uniquingKeysWith: { first, _ in first })
        return Set(scheduled.values.filter { rec in
            guard rec.state == .fired, rec.instance.delivery == EventAction.notify.rawValue,
                  // WHY: 通知は秒の頭に届く。待つ間に届いた回を外すと、変えた後の動作でもう1度鳴る
                  rec.instance.triggerAtMillis / 1000 * 1000 > nowMillis else { return false }
            let want = wanted[rec.instance.id]
            return want?.delivery != rec.instance.delivery || want?.triggerAtMillis != rec.instance.triggerAtMillis
        }.map { $0.instance.id })
    }

    /// OS が持てる通知の予約の数。超えた分は、時刻の遠い物から OS が捨てる
    private static let systemRequestLimit = 64

    /// 受け付けたと記録したのに OS の予約の一覧に無い、鳴る前の通知の行の id。前の版は、断られた通知もこの形で残した。
    /// NOTE: 一覧を取れない時は空で返り、全部が無い物に見える。入れ直しても同じ識別子の予約を置き換えるだけで、二重にはならない
    private func notifyIdsMissingFromSystem(requestIds: [String], listedAtMillis: Int64) async -> Set<String> {
        // WHY: 一覧が埋まっている時に無い行は、あふれた分。入れ直してもまた捨てられ、毎回「更新しました」になる
        guard requestIds.count < Self.systemRequestLimit else { return [] }
        let listed = Set(requestIds)
        // WHY: 通知は秒の頭に届く。一覧を取った後の時計で見ないと、取る直前に届いた通知を無くなった物と取り違える
        let missing = store.state.scheduled.values.filter {
            $0.state == .fired && $0.instance.delivery == EventAction.notify.rawValue
                && $0.instance.triggerAtMillis / 1000 * 1000 > listedAtMillis && !listed.contains("notify-\($0.instance.id)")
        }.map { $0.instance.id }
        guard !missing.isEmpty else { return [] }
        // WHY: 届いた後に端末の時計を戻すと、行の時刻はまた先になる
        let delivered = Set(await notifications.delivered().map { $0.id })
        return Set(missing.filter { !delivered.contains("notify-\($0)") })
    }

    /// 予約を断られた理由が、許可が無いせいか
    private static func isMissingPermission(_ error: Error) -> Bool {
        error is SchedulerError || (error as? UNError)?.code == .notificationsNotAllowed
    }

    /// resync の計画に入れた行が、その後の待ちの間に鳴った・止めた・スヌーズしたか (計画には終わった行を入れていない)
    private func settledMeanwhile(_ id: String) -> Bool {
        store.state.scheduled[id].map { Self.settledStates.contains($0.state) } ?? false
    }

    /// 前の日の遅い時刻に鳴るはずで、まだ決着していないアラームの回 (猶予の内)。
    /// WHY: shared の展開はアラームを今日の日付から出すので、0時を過ぎると前の日の回は出てこない。持ち越さないと、
    /// OS が消した回が、鳴り直しも見逃しの知らせもないまま行ごと消える (#136)。
    /// 今の設定でもその回を鳴らすかは、その回の時刻を「今」として同じ展開に聞く。時刻を変えた・切った・消した回は出てこない
    private static func standaloneRowsFromEarlierDay(_ request: ExpandRequest, scheduled: [String: ScheduledRecord],
                                                     desiredIds: Set<String>) -> [AlarmInstanceDTO] {
        scheduled.values.filter { $0.state == .pending }.map { $0.instance }.compactMap { inst in
            guard inst.kind == "STANDALONE", inst.snoozeSeq == 0, inst.triggerAtMillis <= request.nowMillis,
                  !desiredIds.contains(inst.id) else { return nil }
            var then = request
            then.events = []
            then.nowMillis = inst.triggerAtMillis
            // 0時を過ぎてから名前やスヌーズの間隔を変えていることがあるので、手元の行ではなく展開した方を使う
            var current = SharedDomain.expand(then)?.instances.first {
                $0.triggerAtMillis == inst.triggerAtMillis
                    && ($0.id == inst.id || legacyRowId(sameOccurrenceAs: $0, in: scheduled) == inst.id)
            }
            current?.id = inst.id
            return current
        }
    }

    /// 見張りの予約 (#136) を、無い時と残りが少ない時に置き直す。守る予約が1件も無い時は外す。
    /// WHY: 拾い直しより前に置くと、途中でアプリが終わった時に、次の resync で「予約が消えた」証拠だけが無くなり、
    /// 鳴っていない行が止めた扱いになる。なので resync の終わりに呼ぶ。
    /// resync の途中で消えた見張りも、同じ理由でここでは置き直さない ([watch] は証拠を見た時の値)。次の resync が拾い直してから置く。
    /// NOTE: 残りが少なくて置き直す回と重なった時だけは、消えた証拠が残らない
    private func renewReservationWatch(_ watch: ReservationWatchState, nowMillis now: Int64) async {
        if watch == .unsupported || watch == .unreadable { return }
        // WHY: アラームを全部やめた人の端末に残すと、使っていないアプリの見張りが180日後に1回鳴る
        guard store.state.scheduled.values.contains(where: { $0.state == .pending && $0.alarmKitId != nil }) else {
            await removeReservationWatch(watch)
            return
        }
        if watch == .present,
           !ReservationWatch.needsRenewal(ringsAtMillis: store.state.reservationWatchRingsAtMillis, nowMillis: now) { return }
        // 置き直しは前の見張りを先に消すので、外す時と同じく記録を先に空にする
        guard forgetReservationWatch(watch) else { return }
        let at = ReservationWatch.ringsAtMillis(nowMillis: now, zone: currentZone())
        do {
            try await scheduler.bookReservationWatch(atMillis: at)
        } catch {
            auditWatchRefused(error.localizedDescription)
            return
        }
        // WHY: 予約が成功と返っても一覧に無いまま記録すると、次からの resync が毎回「OS が予約を消した」と取り違える
        guard scheduler.reservationWatchState == .present else {
            auditWatchRefused("予約した見張りが一覧に無い")
            return
        }
        store.setReservationWatch(ringsAtMillis: at)
        store.audit("WATCH_BOOK", "見張り @\(Self.hm(at))")
    }

    private func removeReservationWatch(_ watch: ReservationWatchState) async {
        guard forgetReservationWatch(watch), watch == .present else { return }
        await scheduler.cancel(instanceId: ReservationWatch.instanceId, reservationId: nil)
        // NOTE: OS が取り消しを断っても投げてこない。残った見張りは記録の無い物として、次の resync がまた外す
        if scheduler.reservationWatchState == .present {
            auditWatchFailure("WATCH_CANCEL_ERR", "見張りを外せなかった")
        } else {
            store.audit("WATCH_CANCEL", "予約が無いので見張りを外した")
        }
    }

    /// resync の外で予約が無くなった時に、見張りも外す。次の resync が来ないまま使われなくなると、見張りだけが鳴るため。
    /// これから OS に入れるスヌーズの子があるかもしれないので、待っている行が1つでもあれば触らない
    private func removeReservationWatchIfIdle() async {
        guard store.state.reservationWatchRingsAtMillis != nil,
              !store.state.scheduled.values.contains(where: { $0.state == .pending }) else { return }
        let watch = scheduler.reservationWatchState
        if watch == .unsupported || watch == .unreadable { return }
        await removeReservationWatch(watch)
    }

    /// 停止の処理は待たずに終わるので、resync と重ならないよう列に入れる
    private func queueReservationWatchRemoval() {
        guard store.state.reservationWatchRingsAtMillis != nil else { return }
        Task { await self.runExclusively { await self.removeReservationWatchIfIdle() } }
    }

    /// 鳴るまでがこれより短い予約だけの時は見張りを置かない。10秒後の鳴動テストのたびに、置いてすぐ外す事になるため
    private static let watchWorthyMillis: Int64 = 30_000

    /// 見張りの記録が無いまま、OS に入れた予約がある。
    /// WHY: 記録があるのに見張りが OS に無い時は、置き直さず resync に任せる。ここで置くと「OS が予約を消した」証拠が消え、
    /// 鳴っていない行が止めた扱いになる
    private var lacksReservationWatch: Bool {
        let after = clockMillis() + Self.watchWorthyMillis
        return store.state.reservationWatchRingsAtMillis == nil && store.state.scheduled.values.contains {
            $0.state == .pending && $0.alarmKitId != nil && $0.instance.triggerAtMillis > after
        }
    }

    /// resync を通らずに OS へ予約した後に呼ぶ。見張りは最後の予約が無くなると外れるので、次の resync を待つと、
    /// それまでに OS が予約を消しても気づけない。予約の列 (runExclusively) の中から呼ぶ
    private func bookReservationWatchIfLacking() async {
        guard lacksReservationWatch else { return }
        await renewReservationWatch(scheduler.reservationWatchState, nowMillis: clockMillis())
    }

    /// 見張りの記録を空にし、ディスクからも消えたら true。見張りを OS から消す前に必ず通す。
    /// WHY: 「記録はあるのに見張りが無い」ままアプリが終わると、次の resync が「OS が予約を消した」と取り違え、
    /// 止めたアラームを鳴らし直す。逆の「見張りはあるのに記録が無い」は、次の resync で置き直すか外すだけで済む
    private func forgetReservationWatch(_ watch: ReservationWatchState) -> Bool {
        let before = store.state.reservationWatchRingsAtMillis
        store.setReservationWatch(ringsAtMillis: nil)
        // NOTE: 読めない時は、空にできたか分からない。見張りを消さない側に倒す
        if let saved = store.savedState(), saved.reservationWatchRingsAtMillis == nil { return true }
        // WHY: 見張りは OS に残すので、記録も残す。空のままだと、この後に OS が予約を全部消しても気づけない。
        // 見張りがもう無い時は戻さない。戻すと、保存できない間の resync が毎回「OS が消した」と数え、止めたアラームを鳴らし直す
        if watch == .present { store.setReservationWatch(ringsAtMillis: before) }
        return false
    }

    private func auditWatchRefused(_ detail: String) { auditWatchFailure("WATCH_BOOK_ERR", detail) }

    private func auditWatchFailure(_ type: String, _ detail: String) {
        // NOTE: 断られ続けると resync のたびに同じ行が増え、50件の記録が埋まる。続けて断られた分は書かない
        if store.state.audit.last(where: { $0.type.hasPrefix("WATCH_") })?.type != type { store.audit(type, detail) }
    }

    /// 展開の [inst] (sa:<id>:<日付>:<HHmm>) と同じ回を指す、時刻が入る前の形の id (sa:<id>:<日付>) の行の id。
    /// 同じ回とみなす条件は shared の ScheduleReconciler と同じで、鳴動時刻も同じ時だけ。
    /// 時刻を変えたアラームは当たらず、新しい id で今日の後の時刻に鳴る
    nonisolated static func legacyRowId(sameOccurrenceAs inst: AlarmInstanceDTO,
                                        in scheduled: [String: ScheduledRecord]) -> String? {
        guard inst.id.range(of: "^sa:[0-9]+:[0-9]{4}-[0-9]{2}-[0-9]{2}:[0-9]{4}$", options: .regularExpression) != nil
        else { return legacyAllDayRowId(sameOccurrenceAs: inst, in: scheduled) }
        let legacyId = String(inst.id.dropLast(5))
        return scheduled[legacyId]?.instance.triggerAtMillis == inst.triggerAtMillis ? legacyId : nil
    }

    /// 終日の開始が現地0時だった頃 (#276 より前) の id のまま残した、鳴動中・スヌーズ中の行の id。鳴動時刻と日付が同じ時だけ当てる。
    /// 時間帯は更新の前後で変わりうるので、今の時間帯から昔の開始を作らずに、行の側の開始を読む
    nonisolated private static func legacyAllDayRowId(sameOccurrenceAs inst: AlarmInstanceDTO,
                                                      in scheduled: [String: ScheduledRecord]) -> String? {
        let day: Int64 = 86_400_000
        guard let key = inst.eventId, let colon = key.lastIndex(of: ":"),
              let start = Int64(key[key.index(after: colon)...]), start % day == 0,
              inst.id.hasPrefix("ev:\(key):") else { return nil }
        let head = "ev:\(key[...colon])"
        let tail = String(inst.id.dropFirst("ev:\(key)".count))
        return scheduled.first { id, row in
            guard row.state != .pending, row.instance.triggerAtMillis == inst.triggerAtMillis,
                  id.hasPrefix(head), id.hasSuffix(tail), id.count > head.count + tail.count,
                  let old = Int64(id.dropFirst(head.count).dropLast(tail.count)) else { return false }
            return old != start && old / day == start / day
        }?.key
    }

    /// AlarmKit は予約の前に同じ id の予約を取り消すので、断られると前の予約も消えている。
    /// 予約 id を空にして「次に鳴る」と数えず、次の resync で拾い直させる
    private func clearLostReservation(_ id: String) async {
        guard store.state.scheduled[id]?.alarmKitId != nil, await !scheduler.hasReservation(instanceId: id),
              let rec = store.state.scheduled[id], rec.state == .pending else { return }
        store.putScheduled(ScheduledRecord(instance: rec.instance, state: .pending, alarmKitId: nil, soundFile: rec.soundFile))
    }

    /// 枠に数える予約の件数。数えられない時は nil。
    /// WHY: 見張り (#136) まで数えると、枠いっぱいの端末で一番遠い本物のアラームが1件予約されない。
    /// capacity は OS の上限より小さく取ってあるので、見張りの1件は外に置ける
    private var reservedAlarmCount: Int? {
        scheduler.reservedCountIfKnown.map { scheduler.reservationWatchState == .present ? $0 - 1 : $0 }
    }

    private var capacity: Int {
        if #available(iOS 26.0, *), scheduler is AlarmKitScheduler { return AlarmKitScheduler.maxCapacity }
        return NotificationScheduler.maxCapacity
    }

    // MARK: - 鳴動/停止/スヌーズ

    private static func offAppRows(_ state: Store.Persisted) -> [OffAppStopPlan.Row] {
        state.scheduled.values.filter { $0.state == .pending }.map {
            OffAppStopPlan.Row(id: $0.instance.id, triggerAtMillis: $0.instance.triggerAtMillis,
                               wasReserved: $0.alarmKitId != nil,
                               reservedAtMillis: $0.reservedAtMillis,
                               reservedBootMillis: $0.reservedBootMillis,
                               standaloneAlarmId: $0.instance.standaloneAlarmId)
        }
    }

    /// 単発アラームの終端到達をアラーム本体の OFF に反映する (Android 側と同じ)。
    /// 「1回のみ」は鳴らし切った/見逃した時点で消費済み。再有効化は消費リセットで復活できる。
    private func disableConsumedOneShots(_ alarmIds: Set<Int64>) {
        for aid in alarmIds {
            guard let a = store.state.standaloneAlarms.first(where: { $0.id == aid }),
                  a.effectiveRepeatMode == "ONCE", a.enabled else { continue }
            store.setAlarmEnabled(id: aid, false)
            store.audit("ALARM_OFF", "単発アラーム消費で停止: \(a.label.isEmpty ? "アラーム" : a.label) (id=\(aid))")
        }
    }

    /// 停止: AlarmKit の実状態を見て止め切る。
    /// 以前は `try? stop()` の結果を見ず UI だけ閉じていたため、停止が失敗すると
    /// 「画面は全部閉じたのに音だけ鳴り続け、止める術が無い」事故になった。
    /// ここでは OS 側が静かになるまでエスカレートし、失敗時は鳴動画面を残す。
    func dismiss(_ inst: AlarmInstanceDTO) {
        if #available(iOS 26.0, *), let ak = scheduler as? AlarmKitScheduler,
           !ak.silence(uuid: AlarmKitScheduler.uuid(from: inst.id)) {
            // stop→cancel どちらを投げても鳴動継続: UI を消すと止める術が無くなるので
            // 鳴動画面を残し、ユーザーに再度止めさせられる状態を維持する。
            store.audit("ERROR", "停止失敗(鳴動継続): \(inst.id)")
            return
        }
        let wasRinging = store.state.scheduled[inst.id]?.state == .fired || alertingIds.contains(inst.id)
        alertingIds.remove(inst.id)
        store.markState(inst.id, .dismissed)
        if let aid = inst.standaloneAlarmId { disableConsumedOneShots([aid]) }
        store.audit("DISMISS", inst.title, ring: inst)
        // 鳴っていた予定のアラームを止めた: 確認と鳴り直しを付ける (#483)
        if wasRinging { armStopConfirmIfNeeded(inst) }
        queueReservationWatchRemoval()
    }

    // MARK: - 止めた後の確認と鳴り直し (#483)

    /// 確認の通知の id (鎖ごとに1つ)
    nonisolated static func stopConfirmNotificationId(_ root: String) -> String { "stop-confirm:\(root)" }
    /// 確認の通知の種類と「確認した」ボタン
    nonisolated static let stopConfirmCategory = "STOP_CONFIRM"
    nonisolated static let stopConfirmAction = "STOP_CONFIRM_OK"

    /// 止めた鳴動に、確認と鳴り直しを付ける。Android の AlarmRepository.armStopConfirm と同じ規則
    /// (数と窓は shared の StopConfirmRule)。予定のアラーム (EVENT・ALARM) で、開始の15分前〜10分後に止めた時だけ。
    /// 鳴り直しはスヌーズの子 (`id:snz*`) として予約するので、resync は親の予定が残る間だけ持ち越す
    func armStopConfirmIfNeeded(_ inst: AlarmInstanceDTO) {
        let root = StopConfirmRuleBridge.rootOf(inst.id)
        let entry = store.state.stopConfirms[root]
        let rerings = entry?.rerings ?? 0
        let now = Self.nowMillis
        guard inst.kind == "EVENT", let start = inst.eventStartMillis,
              StopConfirmRuleBridge.shouldArm(
                enabled: store.state.confirmAfterStop,
                muteAll: store.state.muteAll,
                isEventAlarm: inst.delivery == EventAction.alarm.rawValue,
                minutesBefore: inst.minutesBefore,
                eventStartMillis: start,
                nowMillis: now,
                reringsSoFar: rerings
              ) else {
            // 上限に達した・窓を出た鎖は覚えた分を消し、確認の通知も消す
            if entry != nil {
                store.removeStopConfirm(root)
                notifications.removeDelivered([Self.stopConfirmNotificationId(root)])
                store.audit("STOP_CONFIRM_END", "\(root) rerings=\(rerings)", ring: inst)
            }
            return
        }
        let at = StopConfirmRuleBridge.reringAt(now)
        let next = AlarmInstanceDTO(
            id: "\(inst.id):snz\(inst.snoozeSeq + 1)",
            triggerAtMillis: at,
            title: inst.title,
            kind: inst.kind,
            eventId: inst.eventId,
            standaloneAlarmId: inst.standaloneAlarmId,
            snoozeMinutes: inst.snoozeMinutes,
            soundUri: inst.soundUri,
            minutesBefore: inst.minutesBefore,
            eventStartMillis: inst.eventStartMillis,
            snoozeSeq: inst.snoozeSeq + 1,
            delivery: inst.delivery
        )
        // 子の記録は await を挟まず先に置く (スヌーズの子と同じ。間に走った resync に消されないよう印も付ける)
        store.putScheduled(ScheduledRecord(instance: next, state: .pending, alarmKitId: nil))
        snoozeChildrenAwaitingBooking.insert(next.id)
        cancelledAwaitingChildren.remove(next.id)
        store.putStopConfirm(root, StopConfirmDTO(
            rerings: rerings + 1, childId: next.id, eventStartMillis: start, reringAtMillis: at, title: inst.title))
        store.audit("STOP_CONFIRM_ARM", "\(root) → \(next.id) rerings=\(rerings + 1)", ring: inst)
        postStopConfirmNotification(root: root, title: inst.title, eventStartMillis: start, nowMillis: now)
        Task {
            await self.runExclusively {
                defer {
                    self.snoozeChildrenAwaitingBooking.remove(next.id)
                    self.cancelledAwaitingChildren.remove(next.id)
                }
                if self.cancelledAwaitingChildren.contains(next.id) { return }
                var rid: String? = nil
                var sound: String? = nil
                do {
                    let r = try await self.reserve(next)
                    rid = r.id
                    sound = r.sound
                } catch {
                    self.store.audit("SCHEDULE_ERR", "stop confirm \(next.id): \(error.localizedDescription)")
                }
                self.store.putScheduled(ScheduledRecord(instance: next, state: .pending, alarmKitId: rid, soundFile: sound), reserved: rid != nil)
                await self.bookReservationWatchIfLacking()
            }
        }
    }

    /// 「確認した」: 待っている鳴り直しを取り消し、鎖の確認を終える
    func confirmStop(root: String) async {
        guard let entry = store.state.stopConfirms[root] else { return }
        store.removeStopConfirm(root)
        notifications.removeDelivered([Self.stopConfirmNotificationId(root)])
        if store.state.scheduled[entry.childId]?.state == .pending {
            await cancelInstance(entry.childId)
        }
        store.audit("STOP_CONFIRM", "\(root) rerings=\(entry.rerings)")
    }

    /// 設定で切った時: 待っている鳴り直しを全部取り消す
    func cancelStopConfirms() async {
        for root in Array(store.state.stopConfirms.keys) {
            guard let entry = store.state.stopConfirms[root] else { continue }
            store.removeStopConfirm(root)
            notifications.removeDelivered([Self.stopConfirmNotificationId(root)])
            if store.state.scheduled[entry.childId]?.state == .pending {
                await cancelInstance(entry.childId)
            }
            store.audit("STOP_CONFIRM_END", "\(root) setting off")
        }
    }

    /// 確認の通知を出す。予定名と開始までの残りを出し、「確認した」ボタンで鳴り直しを取り消す
    private func postStopConfirmNotification(root: String, title: String, eventStartMillis: Int64, nowMillis: Int64) {
        let left = StopConfirmRuleBridge.minutesUntilStart(eventStartMillis, nowMillis: nowMillis)
        let content = UNMutableNotificationContent()
        content.title = title
        let start = left > 0 ? String(localized: "開始まであと\(left)分。") : String(localized: "もう始まっています。")
        let rering = String(localized: "「確認した」を押すまで、\(StopConfirmRuleBridge.reringMinutes)分後にもう一度鳴ります")
        content.body = String(localized: "\(start)\(rering)")
        content.categoryIdentifier = Self.stopConfirmCategory
        content.interruptionLevel = .timeSensitive
        content.userInfo = ["stopConfirmRoot": root]
        notifications.add(UNNotificationRequest(identifier: Self.stopConfirmNotificationId(root), content: content, trigger: nil))
    }

    /// スヌーズ: AlarmKit なら countdown() でネイティブスヌーズ (postAlert 後に再アラート)。
    /// countdown が失敗した時は子インスタンス予約に落ちる (黙って消さない)。
    /// 通知経路は snoozeSeq+1 の子インスタンスを新規予約 (Android の snoozed() と同じ id 規則)。
    /// 戻り値は子の予約を待つための Task (テストが予約の完了を待つ)。ネイティブスヌーズと失敗時は nil
    @discardableResult
    func snooze(_ inst: AlarmInstanceDTO) -> Task<Void, Never>? {
        if #available(iOS 26.0, *), let ak = scheduler as? AlarmKitScheduler,
           (try? ak.countdown(uuid: AlarmKitScheduler.uuid(from: inst.id))) != nil {
            alertingIds.remove(inst.id)
            store.markState(inst.id, .snoozed)
            store.audit("SNOOZE", "\(inst.id) +\(inst.snoozeMinutes)m (native)", ring: inst)
            return nil
        }
        return scheduleSnoozeChild(inst, minutes: inst.snoozeMinutes)
    }

    /// プリセット分数のスヌーズ (鳴動画面の「スヌーズ時間を選ぶ」チップ)。
    /// AlarmKit の countdown は予約時の分数固定で上書きできないため、
    /// 既定と異なる分数は常に子インスタンス予約で実現する (Android の
    /// ACTION_SNOOZE + EXTRA_SNOOZE_MINUTES と同じく子の snoozeMinutes も上書きする)。
    @discardableResult
    func snooze(_ inst: AlarmInstanceDTO, minutes: Int) -> Task<Void, Never>? {
        if minutes == inst.snoozeMinutes {
            return snooze(inst)
        }
        return scheduleSnoozeChild(inst, minutes: minutes)
    }

    /// [id] のスヌーズ子 (id:snz1, id:snz2 …) がまだ鳴る前 (pending) で残っているか
    static func hasPendingSnoozeChild(of id: String, in scheduled: [String: ScheduledRecord]) -> Bool {
        scheduled.contains { $0.key.hasPrefix("\(id):snz") && $0.value.state == .pending }
    }

    /// 子インスタンス予約によるスヌーズ本体。まだ鳴り続けているのに UI だけ閉じると
    /// 二重鳴動の元を残すので、子予約の前に元を静かにしておく (止められないなら子も足さない)。
    private func scheduleSnoozeChild(_ inst: AlarmInstanceDTO, minutes: Int) -> Task<Void, Never>? {
        if #available(iOS 26.0, *), let ak = scheduler as? AlarmKitScheduler,
           !ak.silence(uuid: AlarmKitScheduler.uuid(from: inst.id)) {
            store.audit("ERROR", "スヌーズ失敗(元アラーム鳴動継続): \(inst.id)")
            return nil
        }
        alertingIds.remove(inst.id)
        let next = AlarmInstanceDTO(
            id: "\(inst.id):snz\(inst.snoozeSeq + 1)",
            triggerAtMillis: Self.nowMillis + Int64(minutes) * 60_000,
            title: inst.title,
            kind: inst.kind,
            eventId: inst.eventId,
            standaloneAlarmId: inst.standaloneAlarmId,
            snoozeMinutes: minutes,
            soundUri: inst.soundUri,
            minutesBefore: inst.minutesBefore,
            eventStartMillis: inst.eventStartMillis,
            snoozeSeq: inst.snoozeSeq + 1
        )
        store.markState(inst.id, .snoozed)
        // 子レコードは await を挟まずここで先行登録する。親の AlarmKit 予約を
        // 止めた直後に reconcile が走ると「snoozed + AlarmKit 消滅 + 子なし」と
        // 誤判定されて単発親が消費OFFになり、登録済みなら温存条件を保てる。
        store.putScheduled(ScheduledRecord(instance: next, state: .pending, alarmKitId: nil))
        snoozeChildrenAwaitingBooking.insert(next.id)
        cancelledAwaitingChildren.remove(next.id)
        return Task {
            // 取り消し (cancelInstance) と同じ列で予約する。列の外だと、予約の await の間に取り消された子を
            // このあとの putScheduled が書き戻し、取り消したタイマーが鳴る
            await self.runExclusively {
                defer {
                    self.snoozeChildrenAwaitingBooking.remove(next.id)
                    self.cancelledAwaitingChildren.remove(next.id)
                }
                // 列で先に取り消されていたら、予約も書き戻しもしない。
                // 記録の有無では決めない: 待つ間に走った resync が記録を外していても、取り消されていない子は取り直す
                if self.cancelledAwaitingChildren.contains(next.id) {
                    self.store.audit("SNOOZE_SKIP", "\(next.id): 予約の前に取り消された")
                    return
                }
                // 予約失敗 (権限剥奪等) でも記録は .pending で残す — 次回 resync の
                // 温存経路で再予約され権限が戻れば自律回復する。ただし失敗は監査に残す
                // (try? で握り潰すとゾンビ予約がサイレントのまま二度と鳴らない)。
                var rid: String? = nil
                var sound: String? = nil
                do {
                    let r = try await self.reserve(next)
                    rid = r.id
                    sound = r.sound
                    self.store.audit("SNOOZE", "\(inst.id) +\(minutes)m → \(next.id)", ring: inst)
                } catch {
                    self.store.audit("SCHEDULE_ERR", "snooze \(next.id): \(error.localizedDescription)")
                }
                self.store.putScheduled(ScheduledRecord(instance: next, state: .pending, alarmKitId: rid, soundFile: sound), reserved: rid != nil)
                await self.bookReservationWatchIfLacking()
            }
        }
    }

    struct NotificationOutcome: Equatable {
        /// 通知センターに残っていて届いたと分かる行と、その届いた時刻 (予約時刻順)
        var delivered: [(id: String, at: Int64)]
        /// 予約から消えたが、届いた証拠が無い行 (予約時刻順)
        var unconfirmed: [String]

        static func == (a: NotificationOutcome, b: NotificationOutcome) -> Bool {
            a.delivered.map { "\($0.id)@\($0.at)" } == b.delivered.map { "\($0.id)@\($0.at)" }
                && a.unconfirmed == b.unconfirmed
        }
    }

    /// 予約 id が空のまま残っている待機中の行のうち、OS に同じ id の予約か届いた通知がある行
    nonisolated static func legacyRequestIds(_ rows: [ScheduledRecord], knownRequestIds: Set<String>) -> [String] {
        rows.filter { $0.state == .pending && $0.alarmKitId == nil && knownRequestIds.contains($0.instance.id) }
            .map { $0.instance.id }.sorted()
    }

    /// AlarmKit でスヌーズの数え中 (countdown) の行の id。iOS 26 未満は空
    func nativeCountdownIds() -> Set<String> {
        guard #available(iOS 26.0, *), let ak = scheduler as? AlarmKitScheduler else { return [] }
        let counting = Set(ak.allAlarms.filter { $0.state == .countdown }.map { $0.id })
        return Set(store.state.scheduled.keys.filter { counting.contains(AlarmKitScheduler.uuid(from: $0)) })
    }

    /// 時刻を過ぎて OS の通知予約から消えた PENDING 行を、届いた証拠の有無で分ける。
    /// 予約から消えただけでは届いたと言えない (時刻に通知がオフでも予約は消える)。
    /// 予約できた行 (リクエスト id あり) に限る。スヌーズは予約に失敗しても行を残すので、
    /// それを届いたと数えると見逃しが鳴動済みに化ける
    nonisolated static func notificationOutcome(
        _ rows: [ScheduledRecord], pendingRequestIds: Set<String>,
        deliveredAtById: [String: Int64], nowMillis: Int64
    ) -> NotificationOutcome {
        let gone = rows.filter {
            $0.state == .pending && $0.alarmKitId != nil && $0.instance.triggerAtMillis <= nowMillis
                && !pendingRequestIds.contains($0.instance.id)
        }.sorted { $0.instance.triggerAtMillis < $1.instance.triggerAtMillis }
        var out = NotificationOutcome(delivered: [], unconfirmed: [])
        for r in gone {
            if let at = deliveredAtById[r.instance.id], isDelivery(at: at, of: r.instance) {
                out.delivered.append((r.instance.id, at))
            } else {
                out.unconfirmed.append(r.instance.id)
            }
        }
        return out
    }

    /// 通知で鳴らす iOS (<26) で、アラームの通知が届いた行を鳴動済みにする。
    /// 届いた時の受け口 (NotificationPresenter) と resync の両方から呼ぶ
    func markNotificationDelivered(_ instanceId: String, deliveredAtMillis: Int64? = nil) {
        guard !usesRealAlarms, let rec = store.state.scheduled[instanceId], rec.state == .pending else { return }
        if let at = deliveredAtMillis, !Self.isDelivery(at: at, of: rec.instance) { return }
        store.markState(instanceId, .fired)
        // .fired は見逃し判定を通らないので、ここで消費を反映しないと「1回のみ」が ON のまま残り、
        // 終端行が 7 日で掃除された後の resync で次の日付に展開されて再び鳴る
        if let aid = rec.instance.standaloneAlarmId { disableConsumedOneShots([aid]) }
        store.audit("FIRED", "\(rec.instance.title) (通知)", atMillis: deliveredAtMillis)
    }

    /// 届いた時刻が今の予約の時刻より前なら、同じ id で前に予約した通知が届いたもの。
    /// 時刻を変えると id が変わる (#241) ので、同じ id で予約し直すのはタイムゾーンの変更の時。
    /// 古い通知を今の予約の鳴動と数えると、「1回のみ」が早すぎる OFF になる。
    /// 通知は秒単位で予約するので、予約時刻の秒の頭から届いた扱いにする
    nonisolated static func isDelivery(at deliveredAtMillis: Int64, of inst: AlarmInstanceDTO) -> Bool {
        deliveredAtMillis >= inst.triggerAtMillis / 1000 * 1000
    }

    /// 届いたか確かめられない行。鳴ったとも見逃したとも言えないので、どちらの記録にもしない。
    /// 時刻は過ぎているので待機からは外し、「1回のみ」は消費する (見逃しの時と同じ)
    func markNotificationUnconfirmed(_ instanceId: String) {
        guard !usesRealAlarms, let rec = store.state.scheduled[instanceId], rec.state == .pending else { return }
        store.markState(instanceId, .fired)
        if let aid = rec.instance.standaloneAlarmId { disableConsumedOneShots([aid]) }
        store.audit(DiagnosisPlan.unconfirmedType, "\(rec.instance.title) (通知)", atMillis: rec.instance.triggerAtMillis)
    }

    // MARK: - タイマー

    /// タイマーを予約した結果。許可のせいで断られた時だけ、許可を確かめてもらう
    enum TimerBooking { case booked, refusedForPermission, failed }

    /// 予約できたかを返す。診断画面のテストが、失敗したのに「10秒後に鳴ります」と出さないため
    @discardableResult
    func scheduleTimer(durationMillis: Int64, label: String) async -> Bool {
        await bookTimer(durationMillis: durationMillis, label: label) == .booked
    }

    func bookTimer(durationMillis: Int64, label: String) async -> TimerBooking {
        // WHY: 読めない間に予約すると、アプリに行が残らず、鳴る前に画面から取り消せないタイマーになる
        guard store.loadIfUnread() else { return .failed }
        let inst = AlarmInstanceDTO(
            id: "tm:\(Self.nowMillis)",
            triggerAtMillis: Self.nowMillis + durationMillis,
            title: SharedDomain.displayTitle(label, kind: "TIMER"),
            kind: "TIMER"
        )
        do {
            let r = try await reserve(inst)
            store.putScheduled(ScheduledRecord(instance: inst, state: .pending, alarmKitId: r.id, soundFile: r.sound), reserved: true)
            store.audit("TIMER_SET", "\(durationMillis / 1000)s")
            // 列の空きを待つと、resync の間は画面が「予約した」と出せない。見張りだけを後から列に入れる
            if lacksReservationWatch {
                Task { await self.runExclusively { await self.bookReservationWatchIfLacking() } }
            }
            return .booked
        } catch {
            store.audit("SCHEDULE_ERR", "timer: \(error.localizedDescription)")
            return Self.isMissingPermission(error) ? .refusedForPermission : .failed
        }
    }

    /// 音の入れ直しと同じ列で取り消す。列の外だと、入れ直しの途中で取り消したタイマーを入れ直しが書き戻して鳴らす
    func cancelInstance(_ id: String) async {
        await runExclusively {
            if self.snoozeChildrenAwaitingBooking.contains(id) { self.cancelledAwaitingChildren.insert(id) }
            await self.scheduler.cancel(instanceId: id, reservationId: self.store.state.scheduled[id]?.alarmKitId)
            self.notifications.removePending(["notify-\(id)"])
            self.store.removeScheduled(id)
            await self.removeReservationWatchIfIdle()
        }
    }

    /// 既定のアラーム音を変えた時に、入っている予約を新しい音で入れ直す (#101)。
    /// AlarmKit は音を予約の時に決めるため、入れ直さないと変更前の音で鳴る
    func rescheduleForSoundChange() async {
        await runExclusively { await self.rescheduleForSoundChangeNow() }
    }

    /// 既定の音を変え、入っている予約を新しい音で入れ直す (#147)。file が nil なら iPhone の標準。
    /// アラーム音の画面と試験が同じ手順を通るよう、保存と入れ直しをここにまとめる
    func changeDefaultSound(file: String?, label: String?) async {
        store.setAlarmSound(file: file, label: label)
        await rescheduleForSoundChange()
    }

    private func rescheduleForSoundChangeNow() async {
        let ids = store.state.scheduled.values
            .filter { needsSoundChange($0) }
            .map { $0.instance.id }
        var count = 0
        var lostIds: [String] = []
        for id in ids {
            // resync とは列で順番に走るが、鳴動の観測は await の間にも記録を変える。
            // ループ前の写しで上書きしないよう、毎回いまの記録を読み直してそれを予約する
            guard let current = store.state.scheduled[id], needsSoundChange(current) else { continue }
            if #available(iOS 26.0, *), let ak = scheduler as? AlarmKitScheduler,
               ak.state(of: AlarmKitScheduler.uuid(from: id)) == .alerting {
                continue
            }
            do {
                let r = try await reserve(current.instance)
                store.putScheduled(ScheduledRecord(instance: current.instance, state: .pending,
                                                   alarmKitId: r.id ?? current.alarmKitId, soundFile: r.sound), reserved: r.id != nil)
                count += 1
            } catch {
                store.audit("SCHEDULE_ERR", "sound \(id): \(error.localizedDescription)")
                if await !restoreAfterFailedSoundChange(current) { lostIds.append(id) }
            }
        }
        if !lostIds.isEmpty {
            // 記録を外した予約は、ここで予約し直さないとアプリを閉じたまま鳴らない
            await resyncNow(reason: "sound change lost \(lostIds.count)")
        }
        await bookReservationWatchIfLacking()
        removeUnusedSounds()
        store.audit("SOUND", "\(AlarmSoundLibrary.currentDefault ?? "default"): \(count)件を入れ直し")
    }

    /// 鳴る直前 (5秒以内)・鳴動中・スヌーズ中は入れ直さない。前の音のまま鳴るが、
    /// その音のファイルは記録 (soundFile) が指している間は消さないので既定音には落ちない
    private func needsSoundChange(_ rec: ScheduledRecord) -> Bool {
        rec.state == .pending && rec.instance.triggerAtMillis > Self.nowMillis + 5_000
            && rec.instance.delivery != EventAction.notify.rawValue
            // WHY: 入れ直すと、通知のみに変えて取り消しを頼んだアラームがまた鳴る
            && rec.cancelRequested != true
            && rec.soundFile != AlarmSoundLibrary.soundName(for: rec.instance)
    }

    /// AlarmKit は予約の前に同じ id の予約を取り消すので、予約が失敗すると前の予約も消えている。
    /// 前の音で予約し直し、それも駄目なら記録を外して一覧に予約ありと出さない
    /// (展開で作り直せないタイマー・スヌーズ子・カレンダーを読めない時の予定は残して拾い直させる)
    /// @returns false = OS に予約が無いまま (resync で取り直す)
    private func restoreAfterFailedSoundChange(_ rec: ScheduledRecord) async -> Bool {
        let id = rec.instance.id
        if await scheduler.hasReservation(instanceId: id) { return true }
        do {
            let r = try await reserve(rec.instance, sound: rec.soundFile)
            store.putScheduled(ScheduledRecord(instance: rec.instance, state: .pending,
                                               alarmKitId: r.id ?? rec.alarmKitId, soundFile: r.sound), reserved: r.id != nil)
            store.audit("SOUND_RESTORE", "\(id): 前の音で予約し直し")
            return true
        } catch {
            if !Self.isRegeneratedByExpand(rec.instance, calendarReadable: calendar.authorizationGranted) {
                // 展開で作り直せない行 (カレンダーを読めない間の予定を含む) は、記録を消すと二度と鳴らない。
                // 予約 id を空にして、次の resync で拾い直させる
                store.putScheduled(ScheduledRecord(instance: rec.instance, state: .pending,
                                                   alarmKitId: nil, soundFile: rec.soundFile))
            } else {
                store.removeScheduled(id)
            }
            store.audit("SCHEDULE_ERR", "sound restore \(id): \(error.localizedDescription)")
            return false
        }
    }

    /// 展開 (SharedDomain.expand) が毎回作り直す行か。タイマーとスヌーズ子は今ある記録からしか持ち越されない。
    /// カレンダーを読めない間は予定が展開に渡らず、予定の行も今ある記録からしか持ち越されない (resyncNow の preserved)
    static func isRegeneratedByExpand(_ inst: AlarmInstanceDTO, calendarReadable: Bool) -> Bool {
        inst.kind != "TIMER" && inst.snoozeSeq == 0 && (inst.kind != "EVENT" || calendarReadable)
    }

    /// OS へ予約し、その予約に渡した音を一緒に返す。音はここで1回だけ決め、記録に残す
    private func reserve(_ inst: AlarmInstanceDTO) async throws -> (id: String?, sound: String?) {
        try await reserve(inst, sound: AlarmSoundLibrary.soundName(for: inst))
    }

    private func reserve(_ inst: AlarmInstanceDTO, sound: String?) async throws -> (id: String?, sound: String?) {
        if let sound { Self.inFlightSounds[sound, default: 0] += 1 }
        defer {
            if let sound {
                let left = (Self.inFlightSounds[sound] ?? 1) - 1
                Self.inFlightSounds[sound] = left > 0 ? left : nil
            }
        }
        let id = try await scheduler.schedule(inst, sound: sound)
        return (id, sound)
    }

    /// 取り込んだ音のうち、もう鳴らす予定の無いものを消す (#101)。
    /// 待機中・鳴動中・スヌーズ中の記録が指す音、予約を渡している最中の音、既定と個別指定の音は残す。
    /// 入れ直しに失敗して前の音で予約し直した記録も前の音を指すので残る。
    /// 取り込んだばかりの音は、選ぶまでどの記録も指していない。手元の状態だけで決めるとそれを消すので、
    /// 保存済みの状態が指す音と、写しを読んだ後に置かれたファイルも残す
    func removeUnusedSounds() {
        var keep = Self.soundsInUse(store.state)
        if let saved = store.savedState() {
            keep.formUnion(Self.soundsInUse(saved))
        } else if store.hasSavedFile {
            // 保存済みの状態があるのに読めない時は、手元の状態が初期化されたものか確かめられない。消さずに次の機会へ回す
            return
        }
        keep.formUnion(Self.inFlightSounds.keys)
        AlarmSoundLibrary.removeAll(except: keep, createdBefore: store.loadedAt)
    }

    /// 予定の取得を horizon より先へ伸ばす幅 (分, #143)。shared `AlarmExpander.fetchLeadMinutes` と同じく、
    /// 設定で分かっている最大の前倒し (共通リマインダー・カレンダーの既定・アカウントの既定・予定ごとの指定) を取る
    static func fetchLeadMinutes(_ s: Store.Persisted) -> Int {
        var all = s.extraReminderOffsets + [s.defaultMinutesBefore]
        for r in s.calendarRules.values { all += r.extraOffsets + [r.minutesBefore] }
        for a in s.accountSettings.values { if let m = a.minutesBefore { all.append(m) } }
        for o in s.overrides.values { all += (o.extraOffsets ?? []) + (o.minutesBefore.map { [$0] } ?? []) }
        // 予定側のリマインダーは読むまで分からないので、取り込む時は上限 (4週) まで読む (shared と同じ)
        // 「カレンダーの通知どおり」は取り込みの設定に関わらずカレンダーの通知を使うので、同じく上限まで読む (#482)
        if s.importEventReminders || s.followCalendarReminders { all.append(4 * 7 * 24 * 60) }
        return max(0, all.max() ?? 0)
    }

    private static func soundsInUse(_ s: Store.Persisted) -> Set<String> {
        var keep = Set(s.scheduled.values
            .filter { [.pending, .fired, .snoozed].contains($0.state) }
            .compactMap { $0.soundFile })
        if let current = s.alarmSoundFile { keep.insert(current) }
        keep.formUnion(s.standaloneAlarms.compactMap { $0.soundUri })
        return keep
    }

    // MARK: - ユーティリティ

    static var nowMillis: Int64 { Int64(Date().timeIntervalSince1970 * 1000) }

    static func hm(_ millis: Int64) -> String {
        let f = DateFormatter()
        f.dateFormat = "M/d HH:mm"
        return f.string(from: Date(timeIntervalSince1970: TimeInterval(millis) / 1000))
    }

    static func hmOnly(_ millis: Int64) -> String {
        let f = DateFormatter()
        f.dateFormat = "HH:mm"
        return f.string(from: Date(timeIntervalSince1970: TimeInterval(millis) / 1000))
    }

    /// もう過ぎた時刻のアラームを、今からどれだけ先で鳴らすか。OS は過去の時刻を予約できない
    private static let lateBookingLeadMillis: Int64 = 5_000

    private enum EventNotificationResult {
        case booked
        /// 待つ間にアラームの方が鳴った (止めた後も含む)
        case alarmAlreadyRang
        /// 通知が OS の予約の一覧に載らなかった。アラームは残してある
        case noRoom
        /// 通知は入れたが、取り消したアラームがまだ OS にある
        case alarmRemains
    }

    /// OS で今鳴っているか。
    /// WHY: 鳴り始めの知らせが届くまでの間は、alertingIds にまだ載っていない
    private func isRinging(_ id: String) -> Bool {
        alertingIds.contains(id) || scheduler.observedStatesIfReadable?[ReservationUUID.from(id)] == .alerting
    }

    /// 予定の「通知のみ」アクションの通知を出す (atMillis=nil なら即時)。OS が受け付けなければ投げる。
    /// 同じ回のアラームが入っていれば、通知が入ったのを確かめてから消す
    private func submitEventNotification(_ inst: AlarmInstanceDTO, atMillis: Int64?) async throws -> EventNotificationResult {
        let content = UNMutableNotificationContent()
        content.title = inst.title
        content.body = eventNotificationBody(minutesBefore: inst.minutesBefore)
        content.sound = .default
        var trigger: UNNotificationTrigger? = nil
        if let at = atMillis {
            trigger = Self.trigger(atMillis: at)
        }
        let requestId = "notify-\(inst.id)"
        let req = UNNotificationRequest(identifier: requestId, content: content, trigger: trigger)
        // WHY: 断られた回を .fired で残すと使い切りに数えられ、許可を戻しても二度と予約されない。ここで投げて、行を書かずに終わる
        try await notifications.submit(req)
        // WHY: アラームは、通知を受け付けてもらった後に消す。先に消すと、断られた時に両方無くなる。
        // 受け付けた後でも、予約が64件を超えると OS は遠い物を黙って捨てるので、一覧に載ったかも見る。
        // NOTE: 一覧を取れない時も空で返る。捨てられたのと見分けられないので、鳴る方 (アラーム) を残して次の再同期でやり直す
        if hasAlarm(inst.id), atMillis != nil, await !notifications.pendingRequestIds().contains(requestId) {
            // WHY: 前の回で取り消しを頼んだアラームは、後から消えうる。先に入れた通知まで下げると両方無くなる
            if store.state.scheduled[inst.id]?.cancelRequested != true { notifications.removePending([requestId]) }
            return .noRoom
        }
        if settledMeanwhile(inst.id) || isRinging(inst.id) {
            notifications.removePending([requestId])
            return .alarmAlreadyRang
        }
        if hasAlarm(inst.id) {
            await scheduler.cancel(instanceId: inst.id, reservationId: store.state.scheduled[inst.id]?.alarmKitId)
            // NOTE: 即時の通知は、行を残すと再同期のたびにまた届く。
            // 通知で鳴らす経路 (iOS 26 未満) の取り消しは失敗を返さないので確かめない
            var cancelled = true
            if atMillis != nil, scheduler.usesRealAlarms { cancelled = await waitForCancellation(inst.id) }
            // WHY: 一覧から消えたのは、取り消しが効いたのではなく、待つ間に鳴って止められたからかもしれない
            if settledMeanwhile(inst.id) || isRinging(inst.id) {
                notifications.removePending([requestId])
                return .alarmAlreadyRang
            }
            if !cancelled {
                // WHY: 通知は下げない。取り消しが遅れて効くと、通知もアラームも無くなる。二重に届く方が害が小さい
                if var rec = store.state.scheduled[inst.id] {
                    rec.cancelRequested = true
                    store.putScheduled(rec)
                }
                return .alarmRemains
            }
        }
        store.putScheduled(ScheduledRecord(instance: inst, state: .fired))
        bookingChanges += 1
        return .booked
    }

    private static func trigger(atMillis millis: Int64) -> UNCalendarNotificationTrigger {
        var comps = Calendar.current.dateComponents(
            [.year, .month, .day, .hour, .minute, .second],
            from: Date(timeIntervalSince1970: TimeInterval(millis) / 1000))
        // 生成時のTZに固定しないと、TZ変更後に dateComponents の解釈がずれて
        // 通知時刻が狂う (timeZone フィールドがトリガ解釈に使われる)
        comps.timeZone = Calendar.current.timeZone
        return UNCalendarNotificationTrigger(dateMatching: comps, repeats: false)
    }

    static let importReminderId = "import-reminder"

    /// 最後の取り込みから24時間たった時に届く知らせ (#234)
    static func importReminder(importedAtMillis: Int64) -> UNNotificationRequest {
        let content = UNMutableNotificationContent()
        content.title = String(localized: "予定を取り込めていません")
        content.body = String(localized: "アプリを開いて、カレンダーの予定を取り込めているか確かめてください")
        // NOTE: 音は付けない。前の日にアプリを開いた時刻しだいで、夜中に届く
        return UNNotificationRequest(identifier: importReminderId, content: content,
                                     trigger: trigger(atMillis: importedAtMillis + 86_400_000))
    }

    /// 取り込むたびに24時間先へ予約し直すので、取り込めている間は届かない。
    /// WHY: 予約が上限まで埋まると OS は遠い物を黙って捨てる。予定の通知を全部入れた後の空きにだけ入れる
    private func bookImportReminder(importedAtMillis: Int64) async {
        notifications.removeDelivered([Self.importReminderId])
        // WHY: 今入れた通知が一覧に載るのは遅れうる。記録にある鳴る前の通知も足して、空きを多く見積もらない。
        // 通知のみの行は、OS が受け付けた時に .fired になる。時刻が先の物だけが、まだ届いていない予約
        let booked = store.state.scheduled.values.filter {
            $0.state == .fired && $0.instance.delivery == EventAction.notify.rawValue && $0.instance.triggerAtMillis > importedAtMillis
        }.map { "notify-\($0.instance.id)" }
        let others = Set(await notifications.pendingRequestIds()).union(booked).subtracting([Self.importReminderId])
        guard others.count < Self.systemRequestLimit else {
            notifications.removePending([Self.importReminderId])
            return
        }
        notifications.add(Self.importReminder(importedAtMillis: importedAtMillis))
    }

    /// 取り消したアラームが OS の一覧から消えるのを待つ。消えたら true。
    /// NOTE: 一覧に出るのが遅れるかは実機で確かめていない (未確認)。続けて数回だけ見直す
    private func waitForCancellation(_ id: String) async -> Bool {
        for attempt in 0...Self.cancellationRechecks {
            if attempt > 0 {
                guard cancellationRechecksLeft > 0 else { return false }
                cancellationRechecksLeft -= 1
                await waitBeforeRecheck()
            }
            // NOTE: 許可が無ければアラームは鳴らない。許可があるのに一覧を読めない時は、消えたと言い切れない
            guard scheduler.authorizationGranted else { return true }
            if scheduler.liveReservationIdsIfReadable?.contains(ReservationUUID.from(id)) == false { return true }
        }
        return false
    }

    private static let cancellationRechecks = 3
    /// 1回の再同期で待つ回数の合計 (100ミリ秒ずつで1秒)。
    /// WHY: まとめて通知のみに変えた時に全部が残ると、1件ずつの待ちが積もり、裏で走れる時間を使い切る
    private static let cancellationRechecksPerResync = 10
    private var cancellationRechecksLeft = 0

    /// 鳴る前のアラームの予約が、記録の上であるか
    private func hasAlarm(_ id: String) -> Bool {
        store.state.scheduled[id].map { $0.state == .pending && $0.alarmKitId != nil } ?? false
    }

    /// MISSED になったアラームの通知 (通知権限がある時のみ実際に出る)。
    private func notifyMissed(_ inst: AlarmInstanceDTO) {
        let content = UNMutableNotificationContent()
        content.title = String(localized: "鳴らせなかったアラーム")
        content.body = "\(inst.title) (\(DateText.dateTime(.shortDate, millis: inst.triggerAtMillis)))"
        content.sound = .default
        let req = UNNotificationRequest(identifier: "missed-\(inst.id)", content: content, trigger: nil)
        notifications.add(req)
    }
}

/// resync が触る OS の通知センター。テストのホストはアプリ本体なので、本物のままだと
/// テストの照合でアプリの通知予約を消してしまう
protocol NotificationCenterPort: AnyObject {
    func pendingRequestIds() async -> [String]
    func delivered() async -> [(id: String, atMillis: Int64)]
    func isAuthorized() async -> Bool
    func removePending(_ ids: [String])
    func add(_ request: UNNotificationRequest)
    /// 通知を予約し、OS が受け付けなかった時は投げる。add と違い失敗を呼び出し元に返す
    func submit(_ request: UNNotificationRequest) async throws
    /// 届いている通知を消す (止めた後の確認の通知, #483)
    func removeDelivered(_ ids: [String])
}

extension NotificationCenterPort {
    /// 試験の偽物は何もしない (届いた通知を持たない)
    func removeDelivered(_ ids: [String]) {}
}

/// SystemNotificationCenter が OS から読む 2 つの口。UNUserNotificationCenter と同じ形にして、
/// テストで届いた通知を返す偽物に替えられるようにする (届いた通知の読み取りを実機なしで確かめるため)
protocol UserNotificationSource: AnyObject {
    func pendingNotificationRequests() async -> [UNNotificationRequest]
    func deliveredNotifications() async -> [UNNotification]
}

extension UNUserNotificationCenter: UserNotificationSource {}

final class SystemNotificationCenter: NotificationCenterPort {
    private let center = UNUserNotificationCenter.current()
    private let source: UserNotificationSource

    init(source: UserNotificationSource = UNUserNotificationCenter.current()) {
        self.source = source
    }

    func pendingRequestIds() async -> [String] {
        await source.pendingNotificationRequests().map { $0.identifier }
    }

    func delivered() async -> [(id: String, atMillis: Int64)] {
        await source.deliveredNotifications().map {
            ($0.request.identifier, Int64($0.date.timeIntervalSince1970 * 1000))
        }
    }

    func isAuthorized() async -> Bool {
        await center.notificationSettings().authorizationStatus == .authorized
    }

    func removePending(_ ids: [String]) {
        center.removePendingNotificationRequests(withIdentifiers: ids)
    }

    func removeDelivered(_ ids: [String]) {
        center.removeDeliveredNotifications(withIdentifiers: ids)
    }

    func add(_ request: UNNotificationRequest) {
        center.add(request) { _ in }
    }

    func submit(_ request: UNNotificationRequest) async throws {
        try await center.add(request)
    }
}

/// 「通知のみ」の通知の本文
func eventNotificationBody(minutesBefore: Int, bundle: Bundle = .main) -> String {
    if minutesBefore <= 0 { return String(localized: "開始時刻です", bundle: bundle) }
    if minutesBefore < 60 { return String(localized: "\(minutesBefore)分前です", bundle: bundle) }
    // WHY: 詳細の選択肢は「1時間前」なので、60分以上を分のまま言うと別の設定に見える (#224)
    return String(localized: "\(reminderOffsetAmount(minutesBefore, bundle: bundle))前です", bundle: bundle)
}
