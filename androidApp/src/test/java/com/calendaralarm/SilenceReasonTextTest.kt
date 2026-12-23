package com.calendaralarm

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.shared.logic.SilenceReason
import com.calendaralarm.ui.silenceReasonLine
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 鳴らない理由の種類ごとの文言 (#333)。すべてミュートは帯で知らせるので行には出さない (#315) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SilenceReasonTextTest {

    private fun lines(): Map<SilenceReason, String?> {
        val res = ApplicationProvider.getApplicationContext<Context>().resources
        return SilenceReason.entries.associateWith { silenceReasonLine(res, it) }
    }

    @Test
    @Config(qualifiers = "ja")
    fun japaneseLines() {
        assertEquals(
            mapOf(
                SilenceReason.CALENDAR_OFF to "カレンダーが鳴らさない設定",
                SilenceReason.ACCOUNT_OFF to "アカウントが鳴らさない設定",
                SilenceReason.ALL_DAY_OFF to "終日の予定は鳴らさない設定",
                SilenceReason.EVENT_OFF to "この予定は鳴らさない",
                SilenceReason.INVITE to "招待の返事で対象外",
                SilenceReason.EVENT_TYPE to "予定の種類で対象外",
                SilenceReason.FREE_TIME to "「予定なし」の予定は対象外",
                SilenceReason.TITLE_CODE to "タイトルコードで鳴らさない",
                SilenceReason.CALENDAR_ACTION_OFF to "カレンダーの鳴らし方が「鳴らさない」",
                SilenceReason.MUTE_ALL to null,
            ),
            lines(),
        )
    }

    @Test
    @Config(qualifiers = "en")
    fun englishLines() {
        assertEquals(
            mapOf(
                SilenceReason.CALENDAR_OFF to "Calendar is set not to ring",
                SilenceReason.ACCOUNT_OFF to "Account is set not to ring",
                SilenceReason.ALL_DAY_OFF to "All-day events are set not to ring",
                SilenceReason.EVENT_OFF to "Turned off for this event",
                SilenceReason.INVITE to "Excluded by your invite response",
                SilenceReason.EVENT_TYPE to "Excluded by event type",
                SilenceReason.FREE_TIME to "Excluded because it's marked free",
                SilenceReason.TITLE_CODE to "Silenced by a title code",
                SilenceReason.CALENDAR_ACTION_OFF to "Calendar is set to \"Don't ring\"",
                SilenceReason.MUTE_ALL to null,
            ),
            lines(),
        )
    }
}
