import Foundation
import BackgroundTasks

/// 裏の再同期 (#260)。短い間隔を頼める BGAppRefreshTask と、充電中などに長く走れる BGProcessingTask を同じ流れで扱う
enum BackgroundResync {
    enum Kind: String, CaseIterable { case refresh, processing }

    /// Info.plist (project.yml) の BGTaskSchedulerPermittedIdentifiers と同じ値。無い識別子を登録すると起動で落ちる
    static func identifier(_ kind: Kind) -> String {
        switch kind {
        case .refresh: return "jp.calendaralarm.app.refresh"
        case .processing: return "jp.calendaralarm.app.resync"
        }
    }

    static func earliestSeconds(_ kind: Kind) -> TimeInterval {
        switch kind {
        case .refresh: return 15 * 60
        case .processing: return 6 * 3600
        }
    }

    static func resyncReason(_ kind: Kind) -> String {
        switch kind {
        case .refresh: return "bg refresh"
        case .processing: return "bg"
        }
    }

    static func request(_ kind: Kind, now: Date = Date()) -> BGTaskRequest {
        let req: BGTaskRequest
        switch kind {
        case .refresh: req = BGAppRefreshTaskRequest(identifier: identifier(kind))
        case .processing: req = BGProcessingTaskRequest(identifier: identifier(kind))
        }
        req.earliestBeginDate = now.addingTimeInterval(earliestSeconds(kind))
        return req
    }

    /// NOTE: OS は起動処理が終わる前の登録しか受け付けず、後から呼ぶとアプリを落とす。CalendarAlarmApp.init から1回だけ呼ぶ
    static func register() {
        for kind in Kind.allCases {
            BGTaskScheduler.shared.register(forTaskWithIdentifier: identifier(kind), using: nil) { task in
                Task { @MainActor in await run(task, kind: kind) }
            }
        }
    }

    /// 次の回を投入する。同じ識別子の前の依頼は置き換わる。できなかった時だけ理由を返す
    @discardableResult
    static func submit(_ kind: Kind) -> String? {
        do {
            try BGTaskScheduler.shared.submit(request(kind))
            return nil
        } catch {
            return "\(kind.rawValue): \(error.localizedDescription)"
        }
    }

    @discardableResult
    static func submitAll() -> [String] { Kind.allCases.compactMap { submit($0) } }

    @MainActor
    static func run(_ task: BGTask, kind: Kind) async {
        await handle(
            kind: kind,
            makeEngine: engineForRun,
            onExpire: { task.expirationHandler = $0 },
            complete: { task.setTaskCompleted(success: $0) })
    }

    /// 画面と同じ Engine を、読み直してから使う (読み直す理由は Store.reload)
    @MainActor
    static func engineForRun() -> Engine {
        let engine = Engine.shared
        engine.store.reload()
        return engine
    }

    /// 受け口の中身。BGTask は試験で作れないので、触る口だけを外から渡す
    @MainActor
    static func handle(kind: Kind, makeEngine: @MainActor () -> Engine, log: BackgroundRunLog = BackgroundRunLog(),
                       submitNext: (Kind) -> Void = { submit($0) },
                       onExpire: (@escaping @Sendable () -> Void) -> Void,
                       complete: @escaping @Sendable (Bool) -> Void) async {
        // WHY: 最後に投入すると、途中で打ち切られた時に次の回が無くなり、アプリを開くまで裏の再同期が止まる
        submitNext(kind)
        let state = BackgroundRunState()
        // WHY: 打ち切りの受け口は主の列でない所で呼ばれ、戻るとすぐアプリが止められることがあるので、Task を挟まずに完了を返す。
        // 再同期は取り消さない。予約は「前の予約を消して入れ直す」ので、取り消しが間に当たると鳴る予約が無くなる
        onExpire { @Sendable in
            if state.finishOnce() { complete(false) }
        }
        let succeeded = await resyncAndRecord(kind: kind, engine: makeEngine(), log: log, isExpired: { state.isFinished })
        if state.finishOnce() { complete(succeeded) }
    }

    /// 再同期を最後まで走らせて保存できたら true (OS に返す値)。許可が無い回と予約を断られた回は記録では失敗だが、true を返す。
    /// WHY: どちらも利用者が設定を変えるまで毎回続き、すぐ走らせ直しても直らない。失敗と返し続ける理由が無い
    @MainActor
    @discardableResult
    static func resyncAndRecord(kind: Kind, engine: Engine, log: BackgroundRunLog = BackgroundRunLog(),
                                isExpired: @MainActor () -> Bool) async -> Bool {
        let startedAt = log.start(kind: kind.rawValue, atMillis: Engine.nowMillis)
        // WHY: 予定を取り込めなかった回も完了に数えると、裏の取り込みが止まっている端末で、診断に「取り込んだ」と出る
        let outcome = await engine.resyncOutcome(reason: resyncReason(kind))
        // WHY: 保存は別の列で遅れて書かれる。完了を返した後はいつ止められてもおかしくない
        let saved = engine.store.flush()
        if let reason = failureReason(outcome, saved: saved) {
            log.fail(atMillis: startedAt, reason: reason)
        } else if !isExpired() {
            log.finish(atMillis: startedAt)
        }
        guard case .done = outcome else { return false }
        return saved
    }

    /// 取り込めなかった理由。取り込めていれば nil
    static func failureReason(_ outcome: Engine.ResyncOutcome, saved: Bool) -> String? {
        switch outcome {
        case .failed(let failure): return failure.rawValue
        case .done(let result):
            if !saved { return "save" }
            if !result.calendarRead { return "calendar" }
            return result.refusedIds.isEmpty ? nil : "refused"
        }
    }
}

/// 完了を1回だけ返すための印。打ち切りの受け口と主の列の両方から触るので鍵を掛ける
final class BackgroundRunState: @unchecked Sendable {
    private let lock = NSLock()
    private var finished = false

    /// 初めて呼んだ時だけ true
    func finishOnce() -> Bool {
        lock.lock()
        defer { lock.unlock() }
        if finished { return false }
        finished = true
        return true
    }

    var isFinished: Bool {
        lock.lock()
        defer { lock.unlock() }
        return finished
    }
}

struct BackgroundRun: Equatable {
    let atMillis: Int64
    /// BackgroundResync.Kind の rawValue
    let kind: String
    /// false で failure も無い行は、OS に途中で打ち切られた回
    let finished: Bool
    /// 取り込めなかった理由 (BackgroundResync.failureReason)
    var failure: String? = nil
}

/// 裏の再同期が走った記録。監査ログは50件で切れ、何日ぶんもの頻度を測れないので別に持つ
struct BackgroundRunLog {
    static let key = "backgroundResyncRuns"
    static let limit = 200

    let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
    }

    /// 古い順
    var entries: [BackgroundRun] {
        (defaults.array(forKey: Self.key) ?? []).compactMap { item in
            guard let row = item as? [String: Any], let at = (row["at"] as? NSNumber)?.int64Value,
                  let kind = row["kind"] as? String, let finished = row["finished"] as? Bool else { return nil }
            return BackgroundRun(atMillis: at, kind: kind, finished: finished, failure: row["failure"] as? String)
        }
    }

    /// WHY: UserDefaults は1回の読み書きしか守らない。読んで足して書く間に重なると、片方の行が消える
    private static let lock = NSLock()

    /// 記録した時刻を返す。finish・fail はこの時刻で行を探すので、2種類の回が同じミリ秒に始まったら後の方をずらす
    @discardableResult
    func start(kind: String, atMillis: Int64) -> Int64 {
        Self.lock.lock()
        defer { Self.lock.unlock() }
        let runs = entries
        let used = Set(runs.map { $0.atMillis })
        var at = atMillis
        while used.contains(at) { at += 1 }
        write(Array((runs + [BackgroundRun(atMillis: at, kind: kind, finished: false)]).suffix(Self.limit)))
        return at
    }

    func finish(atMillis: Int64) { close(atMillis: atMillis, finished: true, failure: nil) }

    func fail(atMillis: Int64, reason: String) { close(atMillis: atMillis, finished: false, failure: reason) }

    private func close(atMillis: Int64, finished: Bool, failure: String?) {
        Self.lock.lock()
        defer { Self.lock.unlock() }
        var runs = entries
        guard let i = runs.lastIndex(where: { $0.atMillis == atMillis }) else { return }
        runs[i] = BackgroundRun(atMillis: atMillis, kind: runs[i].kind, finished: finished, failure: failure)
        write(runs)
    }

    private func write(_ runs: [BackgroundRun]) {
        let rows = runs.map { run -> [String: Any] in
            var row: [String: Any] = ["at": NSNumber(value: run.atMillis), "kind": run.kind, "finished": run.finished]
            row["failure"] = run.failure
            return row
        }
        defaults.set(rows, forKey: Self.key)
    }
}
