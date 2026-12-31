package jp.calendaralarm.app.shared.logic

import jp.calendaralarm.app.shared.model.AlarmKind

/** WHY: 題の言葉は端末の言語で変わる。shared は種類だけを返し、言葉は各プラットフォームの画面側で引く (#292) */
enum class DefaultTitle {
    UNTITLED_EVENT, ALARM, TIMER;

    companion object {
        fun of(title: String?, kind: AlarmKind): DefaultTitle? = when {
            !title.isNullOrBlank() -> null
            kind == AlarmKind.EVENT -> UNTITLED_EVENT
            kind == AlarmKind.TIMER -> TIMER
            else -> ALARM
        }

        /** WHY: 鳴動ログと止めた後の確認は種類の欄を持たない。DB を移行せずに済むよう id の頭から引く */
        fun kindOfInstanceId(id: String?): AlarmKind = when {
            id == null -> AlarmKind.STANDALONE
            id.startsWith("ev:") -> AlarmKind.EVENT
            id.startsWith("tm:") -> AlarmKind.TIMER
            else -> AlarmKind.STANDALONE
        }
    }
}
