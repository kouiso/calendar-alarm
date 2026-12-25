import SwiftUI

/// 手動の取り込み直しの状態
struct ManualSyncStatus: Equatable {
    enum Phase { case idle, running, done, failed }
    var phase: Phase = .idle
    /// 最後にできた時刻。できなかった回では変えない
    var finishedAt: Date?
}

/// 手動の取り込み直しを1つずつ走らせ、結果を持つ。
/// NOTE: 再同期そのものは渡してもらう。Engine を作らずに、2度押しと失敗を試験で見るため
@MainActor
final class ManualSync: ObservableObject {
    @Published private(set) var status = ManualSyncStatus()

    /// 走っている最中なら何もせず false を返す。resync の nil は「できなかった」
    @discardableResult
    func request(_ resync: @escaping @MainActor () async -> Engine.ResyncResult?) -> Bool {
        // WHY: Task の中で印を立てると、始まる前の2度目の押しが通る
        guard status.phase != .running else { return false }
        status.phase = .running
        Task {
            // WHY: 予約を直せなかった時は nil が返る。そのまま「取り込み直しました」と出すと嘘になる
            let done = await resync() != nil
            let now = Date()
            status = ManualSyncStatus(phase: done ? .done : .failed, finishedAt: done ? now : status.finishedAt)
            // WHY: 結果は押した後に遅れて出る。読み上げを使う人には、行の言葉が変わった事を知らせないと伝わらない
            UIAccessibility.post(notification: .announcement, argument: done
                ? String(localized: "取り込み直しました（\(now.formatted(date: .omitted, time: .shortened))）")
                : String(localized: "取り込み直せませんでした。もう一度押してください。"))
        }
        return true
    }
}
