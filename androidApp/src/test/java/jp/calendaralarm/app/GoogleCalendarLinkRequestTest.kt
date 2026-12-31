package jp.calendaralarm.app

import jp.calendaralarm.app.data.calendar.GoogleCalendarTypes
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Google カレンダー連携の入口が、選んだアカウントとイベント読取のスコープだけを求めることを固定する。
 * play-services-auth 22 で GoogleSignIn が無くなり、OS のアカウント選択と AuthorizationClient に移したため。
 * 求めるアカウントやスコープがずれると、後で GoogleAuthUtil.getToken が同じアカウントのトークンを取れなくなる。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleCalendarLinkRequestTest {

    @Test
    fun accountChooserShowsOnlyGoogleAccounts() {
        val intent = GoogleCalendarTypes.accountChooserIntent()

        assertArrayEquals(
            arrayOf("com.google"),
            intent.getStringArrayExtra("allowableAccountTypes"),
        )
    }

    @Test
    fun authorizationRequestAsksCalendarReadOnlyForChosenAccount() {
        val request = GoogleCalendarTypes.authorizationRequest("someone@example.com")

        assertEquals(
            listOf(GoogleCalendarTypes.CALENDAR_EVENTS_READONLY),
            request.requestedScopes.map { it.scopeUri },
        )
        assertEquals("someone@example.com", request.account?.name)
        assertEquals("com.google", request.account?.type)
    }
}
