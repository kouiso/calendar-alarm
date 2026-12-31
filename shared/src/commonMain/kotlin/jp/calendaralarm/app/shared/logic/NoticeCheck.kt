package jp.calendaralarm.app.shared.logic

/**
 * 鳴っても気づきにくい設定の点検 (#482)。鳴ったのに気づかれず遅れる、を減らすため、
 * 音量・バイブ・おやすみモード・止めた後の確認のうち気づきにくくしている物を並べる。
 * 端末の値の読み取りは各 OS が行い、ここは判定だけ (純粋な関数) を持つ。
 */
object NoticeCheck {
    /** アラーム音量がこの割合 (%) より低いと「小さい」とみなす */
    const val LOW_VOLUME_PERCENT = 50

    enum class Issue {
        /** 端末のアラーム音量が 0 */
        ALARM_VOLUME_OFF,
        /** 端末のアラーム音量が最大の [LOW_VOLUME_PERCENT]% 未満 */
        ALARM_VOLUME_LOW,
        /** アプリの音量の設定が [LOW_VOLUME_PERCENT]% 未満 (0 は端末の音量に従うので数えない) */
        APP_VOLUME_LOW,
        /** 鳴っている間のバイブを切っている */
        VIBRATE_OFF,
        /** おやすみモード中で、アプリの設定がおやすみモードに従うので鳴らない */
        DND_SILENCES,
        /** 止めた後に予定を確認する (#483) を切っている */
        CONFIRM_AFTER_STOP_OFF,
    }

    /**
     * @param alarmVolume 端末のアラーム音量の段 (読めなければ null。null の時は音量を点検しない)
     * @param alarmVolumeMax 端末のアラーム音量の最大の段
     * @param appVolumePercent アプリの音量の設定 (0=端末の音量に従う)
     * @param dndSilences おやすみモードでアラームが鳴らない状態か
     */
    fun issues(
        alarmVolume: Int?,
        alarmVolumeMax: Int?,
        appVolumePercent: Int,
        vibrate: Boolean,
        dndSilences: Boolean,
        confirmAfterStop: Boolean,
    ): List<Issue> = buildList {
        if (alarmVolume != null && alarmVolumeMax != null && alarmVolumeMax > 0) {
            when {
                alarmVolume <= 0 -> add(Issue.ALARM_VOLUME_OFF)
                alarmVolume * 100 < alarmVolumeMax * LOW_VOLUME_PERCENT -> add(Issue.ALARM_VOLUME_LOW)
            }
        }
        if (appVolumePercent in 1 until LOW_VOLUME_PERCENT) add(Issue.APP_VOLUME_LOW)
        if (!vibrate) add(Issue.VIBRATE_OFF)
        if (dndSilences) add(Issue.DND_SILENCES)
        if (!confirmAfterStop) add(Issue.CONFIRM_AFTER_STOP_OFF)
    }
}
