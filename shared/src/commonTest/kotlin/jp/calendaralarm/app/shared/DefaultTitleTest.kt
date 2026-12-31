package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.logic.DefaultTitle
import jp.calendaralarm.app.shared.model.AlarmKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DefaultTitleTest {

    @Test
    fun `題が空白なら種類で既定を返す`() {
        assertEquals(DefaultTitle.UNTITLED_EVENT, DefaultTitle.of("", AlarmKind.EVENT))
        assertEquals(DefaultTitle.ALARM, DefaultTitle.of(" ", AlarmKind.STANDALONE))
        assertEquals(DefaultTitle.TIMER, DefaultTitle.of("", AlarmKind.TIMER))
        assertEquals(DefaultTitle.ALARM, DefaultTitle.of("", AlarmKind.NOTIFICATION))
        assertEquals(DefaultTitle.ALARM, DefaultTitle.of(null, AlarmKind.STANDALONE))
        assertNull(DefaultTitle.of("会議", AlarmKind.EVENT))
    }

    @Test
    fun `予約のidの頭から種類を引く`() {
        assertEquals(AlarmKind.EVENT, DefaultTitle.kindOfInstanceId("ev:k:b0"))
        assertEquals(AlarmKind.TIMER, DefaultTitle.kindOfInstanceId("tm:1"))
        assertEquals(AlarmKind.STANDALONE, DefaultTitle.kindOfInstanceId("sa:3:2026-11-16"))
        assertEquals(AlarmKind.STANDALONE, DefaultTitle.kindOfInstanceId(null))
        assertEquals(AlarmKind.STANDALONE, DefaultTitle.kindOfInstanceId("x"))
    }
}
