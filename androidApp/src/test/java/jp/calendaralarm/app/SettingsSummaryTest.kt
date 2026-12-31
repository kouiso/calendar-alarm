package jp.calendaralarm.app

import jp.calendaralarm.app.shared.model.InviteFilter
import jp.calendaralarm.app.ui.InviteSummary
import jp.calendaralarm.app.ui.SettingsSection
import jp.calendaralarm.app.ui.inviteSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 設定の入口の経路と、招待の返事のまとめ方 (#211) */
class SettingsSummaryTest {
    @Test
    fun `招待の返事の選び方を4つに分ける`() {
        assertEquals(InviteSummary.ACCEPTED_ONLY, inviteSummary(InviteFilter()))
        assertEquals(InviteSummary.ALL, inviteSummary(InviteFilter(accepted = true, tentative = true, needsAction = true, declined = true)))
        assertEquals(InviteSummary.NONE, inviteSummary(InviteFilter(accepted = false, tentative = false, needsAction = false, declined = false)))
        assertEquals(InviteSummary.SOME, inviteSummary(InviteFilter(accepted = true, tentative = true, needsAction = false, declined = false)))
        // 1つだけでも、出席でなければ「出席だけ」と言わない
        assertEquals(InviteSummary.SOME, inviteSummary(InviteFilter(accepted = false, tentative = true, needsAction = false, declined = false)))
    }

    @Test
    fun `経路の名前から入口を引き、知らない名前は null`() {
        assertEquals(SettingsSection.entries.toList(), SettingsSection.entries.map { SettingsSection.fromKey(it.route.removePrefix("settings/")) })
        assertNull(SettingsSection.fromKey("xxx"))
        assertNull(SettingsSection.fromKey(null))
    }
}
