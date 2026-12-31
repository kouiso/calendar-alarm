package jp.calendaralarm.app.data

/** 再同期1回の結果 (#222) */
data class ResyncResult(
    val calendar: CalendarRead,
    /** 新しく予約した数と、時刻を変えて予約し直した数。OS に断られた分は入れない */
    val added: Int,
    val cancelled: Int,
    /** OS に予約を断られた回の id */
    val refusedIds: Set<String> = emptySet(),
    /**
     * この回が終わった時の、動く前のキー → 今のキー。
     * WHY: 後の回がまた付け替えると、[refusedIds] のキーと合わなくなる
     */
    val movedKeys: Map<String, String> = emptyMap(),
) {
    enum class CalendarRead { OK, NO_PERMISSION, FAILED }

    val changed: Boolean get() = added > 0 || cancelled > 0
}

/** 手動の取り込み直しの状態。自動の再同期は入れない (#222) */
data class ManualSyncStatus(
    val phase: Phase = Phase.IDLE,
    /** 最後に終わった時刻。走っている間は前の値のまま */
    val finishedAtMillis: Long? = null,
    val changed: Boolean = false,
    /** 断られた時に、正確なアラームの許可が無かったか。[Phase.REFUSED] の時だけ意味を持つ */
    val refusedForPermission: Boolean = false,
) {
    enum class Phase {
        IDLE, RUNNING, DONE, NO_CALENDAR_PERMISSION,
        /** カレンダーを読めなかった。前の予約は残っている */
        CALENDAR_UNREADABLE,
        /** 予定は読めたが、OS に予約を断られたアラームがある */
        REFUSED,
        /** 途中で落ちた。どこまで予約し直したかは分からない */
        FAILED,
    }
}
