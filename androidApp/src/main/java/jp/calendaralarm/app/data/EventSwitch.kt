package jp.calendaralarm.app.data

import jp.calendaralarm.app.shared.model.EventOverride

/** 予定の行のスイッチか詳細で、鳴らすかを変えた後の値。同じ予定をもう一度変えたら別の物になるので、比べる時は同じ物かで見る (#222) */
class EventSwitch(
    val on: Boolean,
    /** 保存と再同期が終わるまで true */
    val saving: Boolean,
    /** 変えた後の、この予定の指定 */
    val override: EventOverride,
)

/** 変えた行の集まり。キーは予定のキー */
data class EventSwitches(
    /** 保存が済んだ行は、画面が一覧を読み直すまで残す */
    val rows: Map<String, EventSwitch> = emptyMap(),
    /** 終わるたびに増える。再同期が落ちた回でも、画面が一覧を読み直すのに使う */
    val finished: Int = 0,
)

/** 鳴らすかの変更が最後まで済まなかった時の、済んでいない所 */
enum class EventSwitchTrouble {
    /** 保存できず、前の値のまま */
    NOT_SAVED,
    /** 保存はしたが、アラームの予約は前のまま */
    NOT_BOOKED,
    /** 保存はしたが、カレンダーの許可が無く、予定の予約を直せない */
    NO_CALENDAR_PERMISSION,
}

/** 済まなかった変更1回分の知らせ。同じ中身でも回が違えば別の物なので、比べる時は同じ物かで見る */
class EventSwitchNotice(val trouble: EventSwitchTrouble)
