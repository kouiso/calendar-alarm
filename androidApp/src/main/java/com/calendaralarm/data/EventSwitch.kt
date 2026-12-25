package com.calendaralarm.data

/** 予定の行のスイッチを押した後の値。同じ予定をもう一度押したら別の物になるので、比べる時は同じ物かで見る (#222) */
class EventSwitch(
    val on: Boolean,
    /** 保存と再同期が終わるまで true */
    val saving: Boolean,
)

/** 押した行のスイッチの集まり。キーは予定のキー */
data class EventSwitches(
    /** 保存が済んだ行は、画面が一覧を読み直すまで残す */
    val rows: Map<String, EventSwitch> = emptyMap(),
    /** 終わるたびに増える。再同期が落ちた回でも、画面が一覧を読み直すのに使う */
    val finished: Int = 0,
)

/** 行のスイッチが最後まで済まなかった時の、済んでいない所 */
enum class EventSwitchTrouble {
    /** 保存できず、前の値のまま */
    NOT_SAVED,
    /** 保存はしたが、アラームの予約は前のまま */
    NOT_BOOKED,
}
