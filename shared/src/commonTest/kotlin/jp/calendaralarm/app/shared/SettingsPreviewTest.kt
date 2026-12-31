package jp.calendaralarm.app.shared

import jp.calendaralarm.app.shared.logic.SettingsPreview
import kotlin.test.Test
import kotlin.test.assertEquals

class SettingsPreviewTest {
    @Test
    fun `何分前を選ぶと例の予定に対して鳴る時刻を返す`() {
        assertEquals("9:00", SettingsPreview.ringClock(SettingsPreview.SAMPLE_EVENT_MINUTE, 0))
        assertEquals("8:50", SettingsPreview.ringClock(SettingsPreview.SAMPLE_EVENT_MINUTE, 10))
        assertEquals("8:00", SettingsPreview.ringClock(SettingsPreview.SAMPLE_EVENT_MINUTE, 60))
    }

    @Test
    fun `日をまたぐ時刻も24時間表記に収める`() {
        assertEquals("23:45", SettingsPreview.ringClock(0, 15))
        assertEquals("0:10", SettingsPreview.snoozeClock(23 * 60 + 55, 15))
    }

    @Test
    fun `スヌーズを選ぶと例のアラームの再鳴動時刻を返す`() {
        assertEquals("6:40", SettingsPreview.snoozeClock(SettingsPreview.SAMPLE_ALARM_MINUTE, 10))
    }

    @Test
    fun 例の時刻は分の数でも返す() {
        assertEquals(530, SettingsPreview.ringMinute(540, 10))
        assertEquals(1380, SettingsPreview.ringMinute(60, 120))
        assertEquals(10, SettingsPreview.snoozeMinute(1430, 20))
    }
}
