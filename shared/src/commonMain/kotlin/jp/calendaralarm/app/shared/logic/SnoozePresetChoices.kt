package jp.calendaralarm.app.shared.logic

/** 鳴動画面の「スヌーズ時間を選ぶ」に並べる分数の決まり (#217)。両 OS の設定と鳴動画面が使う */
object SnoozePresetChoices {
    /** 設定で選べる分数 */
    val all: List<Int> = listOf(1, 5, 10, 15, 20, 30, 45, 60, 90)

    /** 一度も選んでいない人の分数 */
    val defaults: List<Int> = listOf(5, 10, 15, 30, 45, 60)

    /** 鳴動画面に並べる上限。1行に並べるので、これより多いと分数が読めない */
    const val MAX_ON_RINGING_SCREEN: Int = 6

    fun canAdd(current: List<Int>): Boolean = current.size < MAX_ON_RINGING_SCREEN

    /** 上限を入れる前の版で、上限より多く保存した一覧か */
    fun isOverLimit(current: List<Int>): Boolean = current.size > MAX_ON_RINGING_SCREEN

    /** 札を押した後の一覧。選んでいれば外し、いなければ足して小さい順に並べる。上限に届いていれば足さない */
    fun toggled(current: List<Int>, minutes: Int): List<Int> = when {
        minutes in current -> current - minutes
        canAdd(current) -> (current + minutes).sorted()
        else -> current
    }

    /** 鳴動画面に並べる分数。保存した一覧は書き換えない */
    fun onRingingScreen(saved: List<Int>): List<Int> = saved.take(MAX_ON_RINGING_SCREEN)
}
