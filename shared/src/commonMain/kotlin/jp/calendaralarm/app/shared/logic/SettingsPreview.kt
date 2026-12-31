package jp.calendaralarm.app.shared.logic

/**
 * 設定の選択肢を「文字だけ」にせず、選んだ結果の時刻で見せるための計算
 * (局長決定 2026-10-17 の5)。例の予定・例のアラームに当てはめた時刻を返す。
 */
object SettingsPreview {
    /** 例に使う予定の開始 (9:00)。 */
    const val SAMPLE_EVENT_MINUTE = 9 * 60

    /** 例に使うアラームの時刻 (6:30)。 */
    const val SAMPLE_ALARM_MINUTE = 6 * 60 + 30

    /** 例に使う次の予定の開始 (7:00)。 */
    const val SAMPLE_NEXT_EVENT_MINUTE = 7 * 60

    /** [eventMinuteOfDay] の予定を [minutesBefore] 分前に鳴らす時の時刻 ("8:50")。日をまたげば前日の時刻。 */
    fun ringClock(eventMinuteOfDay: Int, minutesBefore: Int): String =
        clock(ringMinute(eventMinuteOfDay, minutesBefore))

    /** [ringClock] の時刻を 0〜1439 の分で返す。書式は画面の側で決める */
    fun ringMinute(eventMinuteOfDay: Int, minutesBefore: Int): Int = wrapToDay(eventMinuteOfDay - minutesBefore)

    /** [alarmMinuteOfDay] に鳴ったアラームを [snoozeMinutes] 分スヌーズした時の再鳴動時刻。 */
    fun snoozeClock(alarmMinuteOfDay: Int, snoozeMinutes: Int): String =
        clock(snoozeMinute(alarmMinuteOfDay, snoozeMinutes))

    /** [snoozeClock] の時刻を 0〜1439 の分で返す */
    fun snoozeMinute(alarmMinuteOfDay: Int, snoozeMinutes: Int): Int = wrapToDay(alarmMinuteOfDay + snoozeMinutes)

    /** 例に使う Google カレンダーの通知 (5分前)。デザイン正本の例「8:55（Google）」に合わせる。 */
    const val SAMPLE_GOOGLE_REMINDER_MINUTES = 5

    fun clock(minuteOfDay: Int): String {
        val m = wrapToDay(minuteOfDay)
        return "${m / 60}:${(m % 60).toString().padStart(2, '0')}"
    }

    private fun wrapToDay(minute: Int): Int = minute.mod(MINUTES_PER_DAY)

    private const val MINUTES_PER_DAY = 24 * 60
}
