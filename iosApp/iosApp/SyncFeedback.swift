import SwiftUI

/// 手動の取り込み直しの状態。自動の再同期は入れない
struct ManualSyncStatus: Equatable {
    enum Phase { case idle, running, done, noCalendarPermission, refused, failed }
    var phase: Phase = .idle
    /// 最後にできた時刻。できなかった回では変えない
    var finishedAt: Date?
    /// 最後にできた回で、予約が変わったか
    var changed = false
    /// 断られた理由に、許可が無い事が入っているか。phase が refused の時だけ意味を持つ
    var refusedForPermission = false

    /// 終わった時に画面の下へ出す言葉。idle と running は nil
    var message: LocalizedStringResource? {
        switch phase {
        case .idle, .running: return nil
        case .done: return changed ? "取り込み直しました。アラームを更新しました。" : "取り込み直しました。変更はありません。"
        case .noCalendarPermission: return "カレンダーの許可が無いので、予定を取り込めません。"
        // WHY: 許可のせいでない時に許可を確かめさせると、直らない所を探し続ける
        case .refused:
            return refusedForPermission ? "予約できなかったアラームがあります。許可を確かめてください。" : "予約できなかったアラームがあります。"
        case .failed: return "取り込み直せませんでした。もう一度押してください。"
        }
    }

    /// [outcome] で終わった後の状態。BackgroundResync.failureReason と同じ順に見る
    func finished(_ outcome: Engine.ResyncOutcome, at now: Date) -> ManualSyncStatus {
        var next = self
        switch outcome {
        case .failed: next.phase = .failed
        // WHY: 許可が無い時の再同期は、予定を読まずに単発アラームだけを予約し直して終わる
        case .done(let result) where !result.calendarRead: next.phase = .noCalendarPermission
        case .done(let result) where !result.refusedIds.isEmpty:
            next.phase = .refused
            next.refusedForPermission = result.refusedForPermission
        case .done(let result): next = ManualSyncStatus(phase: .done, finishedAt: now, changed: result.changed)
        }
        return next
    }
}

/// 予定ごとの指定は保存したが、OS の予約まで直せなかった時の言葉。行のスイッチと詳細で使う
let eventChangeNotBookedMessage: LocalizedStringResource = "変更は保存しましたが、アラームに反映できていません。"

/// 手動の取り込み直しを1つずつ走らせ、結果を持つ。予定と設定の画面が同じ物を見る。
/// NOTE: 再同期そのものは渡してもらう。Engine を作らずに、2度押しと失敗を試験で見るため
@MainActor
final class ManualSync: ObservableObject {
    @Published private(set) var status = ManualSyncStatus()
    private let minimumRunning: Duration

    /// 引数は試験の差し替え口。アプリは渡さない
    init(minimumRunning: Duration = .milliseconds(400)) { self.minimumRunning = minimumRunning }

    /// 走っている最中なら何もせず false を返す
    @discardableResult
    func request(_ resync: @escaping @MainActor () async -> Engine.ResyncOutcome) -> Bool {
        // WHY: Task の中で印を立てると、始まる前の2度目の押しが通る
        guard status.phase != .running else { return false }
        status.phase = .running
        Task {
            // WHY: すぐ終わった時に、走っている印がちらついて見えないようにする
            let shownUntil = ContinuousClock.now + minimumRunning
            let outcome = await resync()
            try? await Task.sleep(until: shownUntil)
            status = status.finished(outcome, at: Date())
        }
        return true
    }
}

/// ↻ のボタン。走っている間は輪を出して押せない
struct SyncButton: View {
    let status: ManualSyncStatus
    let action: () -> Void
    @State private var presses = 0

    var body: some View {
        let running = status.phase == .running
        Button {
            presses += 1
            action()
        } label: {
            Group {
                if running {
                    ProgressView()
                } else {
                    Image(systemName: "arrow.clockwise").foregroundStyle(.secondary)
                }
            }
            // NOTE: 幅を 44 にすると、隣の切り替えの札が狭い画面で縮む
            .frame(width: 32, height: 44)
            .contentShape(Rectangle())
        }
        .disabled(running)
        .accessibilityLabel(Text(running ? "取り込み直しています" : "予定を取り込み直す"))
        .sensoryFeedback(.impact(weight: .light), trigger: presses)
    }
}

/// 下タブの上に3秒出す短い帯。出す時に読み上げにも流す
@MainActor
final class ToastCenter: ObservableObject {
    @Published private(set) var text: String?
    private(set) var hiding: Task<Void, Never>?
    /// 鳴動画面が上を覆っているか。
    /// WHY: 覆われた帯は見えないまま3秒で消える。覆われた時に出ていた物と、その間に来た物は、
    /// 最後の1つだけ持ち、閉じた時に出して読み上げる
    var covered = false {
        didSet {
            guard covered != oldValue else { return }
            if covered {
                held = text
                dismiss()
            } else if let last = held {
                held = nil
                show(text: last)
            }
        }
    }
    private var held: String?
    private let visible: Duration
    private let wait: (Duration) async throws -> Void

    /// 引数は試験の差し替え口。アプリは渡さない
    init(visible: Duration = .seconds(3), wait: @escaping (Duration) async throws -> Void = { try await Task.sleep(for: $0) }) {
        self.visible = visible
        self.wait = wait
    }

    func show(_ message: LocalizedStringResource) { show(text: String(localized: message)) }

    /// 訳し終えた言葉を出す。前の知らせが出ていれば替える
    func show(text shown: String) {
        guard !covered else { return held = shown }
        text = shown
        UIAccessibility.post(notification: .announcement, argument: shown)
        hiding?.cancel()
        hiding = Task {
            // WHY: 次の知らせに替わった後、前の知らせの時間切れで消さない。待ち終わった直後に替わると、待ちは投げずに終わる
            guard (try? await wait(visible)) != nil, !Task.isCancelled else { return }
            text = nil
        }
    }

    func dismiss() {
        hiding?.cancel()
        text = nil
    }
}

struct ToastView: View {
    @ObservedObject var center: ToastCenter

    var body: some View {
        if let text = center.text {
            SavedNoticeCapsule(text: text) { center.dismiss() }
        }
    }
}

extension View {
    /// シートの中にも知らせを出す。WHY: 下タブの上の帯は、シートの後ろに隠れたまま消える
    /// 下端に押す物があるシートは [edge] を上にする。帯が重なると、押しても帯が消えるだけになる
    func showsToast(_ center: ToastCenter, at edge: VerticalEdge = .bottom) -> some View {
        overlay(alignment: edge == .top ? .top : .bottom) {
            ToastView(center: center).padding(edge == .top ? .top : .bottom, 16)
        }
    }
}

/// 「テストで鳴らす」。押してから鳴るまでの10秒は押せず、待っている事を言葉で出す
struct TestRingButton: View {
    static let delayMillis: Int64 = 10_000
    static let refusedMessage: LocalizedStringResource = "テストを予約できませんでした。許可を確かめてから、もう一度押してください。"
    static let failedMessage: LocalizedStringResource = "テストを予約できませんでした。もう一度押してください。"
    let onRing: @MainActor () async -> Engine.TimerBooking
    /// 予約できなかった時に、出す言葉を渡す
    let onRefused: (LocalizedStringResource) -> Void
    // WHY: 別のタブへ移ると設定の画面は作り直される。@State だと、待っている間でも戻れば押せてしまう
    @SceneStorage("testRingAtMillis") private var ringAtMillis = 0.0
    // WHY: 待ち終わった印は 0 に戻るので、それだけでは遅れて断られた回が最後の回か分からない
    @SceneStorage("testRingLatestAtMillis") private var latestRingAtMillis = 0.0

    var body: some View {
        let waiting = ringAtMillis != 0
        Button {
            Self.press($ringAtMillis, latest: $latestRingAtMillis, now: Engine.nowMillis, onRing: onRing, onRefused: onRefused)
        } label: {
            HStack {
                Image(systemName: "bell.and.waves.left.and.right").frame(width: 22).foregroundStyle(.secondary)
                Text(waiting ? "10秒後に鳴ります" : "テストで鳴らす（10秒後）").font(NightTheme.font(13))
                    .multilineTextAlignment(.leading)
                Spacer()
            }
        }
        .disabled(waiting)
        .task(id: ringAtMillis) {
            guard waiting else { return }
            // WHY: 端末の時計を戻された時に、10秒より長く押せないままにしない
            let left = min(Int64(ringAtMillis) - Engine.nowMillis, Self.delayMillis)
            // NOTE: 画面を離れて打ち切られた時は、残りの時間を戻った画面が待つ
            guard (try? await Task.sleep(for: .milliseconds(max(left, 0)))) != nil else { return }
            ringAtMillis = 0
        }
    }

    /// 予約できなかった時に出す言葉。予約できた時は nil
    static func message(for booking: Engine.TimerBooking) -> LocalizedStringResource? {
        switch booking {
        case .booked: return nil
        case .refusedForPermission: return refusedMessage
        case .failed: return failedMessage
        }
    }

    /// 押した時の動き。[ringAt] は待っている回の鳴る時刻で、0 なら待っていない。[latest] は最後に押した回の鳴る時刻
    @MainActor @discardableResult
    static func press(
        _ ringAt: Binding<Double>, latest: Binding<Double>, now: Int64,
        onRing: @escaping @MainActor () async -> Engine.TimerBooking, onRefused: @escaping (LocalizedStringResource) -> Void
    ) -> Task<Void, Never> {
        let mine = Double(now + delayMillis)
        ringAt.wrappedValue = mine
        latest.wrappedValue = mine
        return Task {
            guard let message = message(for: await onRing()) else { return }
            // WHY: 遅れて断られた前の回が、押し直した後の回の待ちを消したり、失敗したように見せたりしない
            guard latest.wrappedValue == mine else { return }
            // WHY: 予約できないまま「10秒後に鳴ります」と出し続けると、鳴らない理由を探せない
            ringAt.wrappedValue = 0
            onRefused(message)
        }
    }
}
