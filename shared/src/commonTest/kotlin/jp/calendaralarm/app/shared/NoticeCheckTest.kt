package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.logic.NoticeCheck
import jp.calendaralarm.app.shared.logic.NoticeCheck.Issue
import kotlin.test.Test
import kotlin.test.assertEquals

/** #482 気づきにくい設定の点検 */
class NoticeCheckTest {
    private fun issues(
        vol: Int? = 7,
        max: Int? = 7,
        app: Int = 0,
        vibrate: Boolean = true,
        dnd: Boolean = false,
        confirm: Boolean = true,
    ) = NoticeCheck.issues(vol, max, app, vibrate, dnd, confirm)

    @Test
    fun `全部よい時は何も出ない`() {
        assertEquals(emptyList(), issues())
    }

    @Test
    fun `端末の音量が0なら消えている、半分未満なら小さい、半分ちょうどは出さない`() {
        assertEquals(listOf(Issue.ALARM_VOLUME_OFF), issues(vol = 0))
        assertEquals(listOf(Issue.ALARM_VOLUME_LOW), issues(vol = 3, max = 7))
        assertEquals(emptyList(), issues(vol = 4, max = 8))
    }

    @Test
    fun `音量が読めない時は点検しない`() {
        assertEquals(emptyList(), issues(vol = null))
        assertEquals(emptyList(), issues(max = 0))
    }

    @Test
    fun `アプリの音量は0 (端末に従う) を除いて半分未満なら出す`() {
        assertEquals(emptyList(), issues(app = 0))
        assertEquals(listOf(Issue.APP_VOLUME_LOW), issues(app = 30))
        assertEquals(emptyList(), issues(app = 50))
    }

    @Test
    fun `バイブ・おやすみモード・止めた後の確認はそれぞれ出す`() {
        assertEquals(
            listOf(Issue.VIBRATE_OFF, Issue.DND_SILENCES, Issue.CONFIRM_AFTER_STOP_OFF),
            issues(vibrate = false, dnd = true, confirm = false),
        )
    }
}
