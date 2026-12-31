package jp.calendaralarm.app

import jp.calendaralarm.app.ui.SettingsSection
import jp.calendaralarm.app.ui.TAB_ROUTES
import jp.calendaralarm.app.ui.showsTabBar
import org.junit.Assert.assertEquals
import org.junit.Test

/** 下タブはタブの直下の画面だけに出す (#409) */
class TabBarRoutesTest {
    @Test
    fun `4つのタブと最初の画面を積む前だけ帯を出す`() {
        assertEquals(listOf("agenda", "alarms", "timer", "settings"), TAB_ROUTES)
        assertEquals(emptyList<String?>(), (TAB_ROUTES + null).filterNot(::showsTabBar))
    }

    @Test
    fun `押して出た画面では帯を出さない`() {
        val pushed = listOf("permissions", "troubleshoot", SettingsSection.ROUTE_PATTERN, "alarm_edit?id={id}", "alarm_edit?id=3", "alarm_edit", "")
        assertEquals(emptyList<String>(), pushed.filter(::showsTabBar))
    }
}
