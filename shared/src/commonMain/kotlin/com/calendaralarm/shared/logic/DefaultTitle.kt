package com.calendaralarm.shared.logic

import com.calendaralarm.shared.model.AlarmKind

/** 題の無い鳴動に出す既定の題の種類 (#292)。言葉は端末の言語で変わるので、各プラットフォームの画面側で引く */
enum class DefaultTitle {
    UNTITLED_EVENT, ALARM, TIMER;

    companion object {
        /** 題が空白でなければ null */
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
