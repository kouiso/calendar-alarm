package jp.calendaralarm.app

import android.accounts.Account
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.calendar.GoogleCalendarTypes
import jp.calendaralarm.app.data.calendar.GoogleLinkCheck
import com.google.android.gms.auth.UserRecoverableAuthException
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowContentResolver
import java.io.IOException

/** Google 連携の読み取りの失敗を、切れた物と通信の失敗に分ける (#205) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GoogleLinkCheckTest {
    private val cleared = mutableListOf<String>()
    private var tokens = 0

    private fun read(read: (String) -> Map<String, String>?) =
        GoogleCalendarTypes.readWithToken(getToken = { "token${++tokens}" }, clearToken = { cleared += it }, read = read)

    @Test
    fun `鍵を取り直せない失敗は連携切れになる`() {
        val failure = UserRecoverableAuthException("need consent", Intent())
        assertEquals(GoogleLinkCheck.AuthExpired, GoogleCalendarTypes.classifyTokenFailure(failure))
    }

    @Test
    fun `通信の失敗は連携切れにしない`() {
        assertEquals(GoogleLinkCheck.Failed, GoogleCalendarTypes.classifyTokenFailure(IOException("offline")))
        assertEquals(GoogleLinkCheck.Failed, read { null })
    }

    @Test
    fun `端末が覚えていた鍵だけが古い時は、取り直して読む`() {
        val result = read { if (it == "token1") throw GoogleCalendarTypes.GoogleAuthRejected() else mapOf("uid" to "task") }
        assertEquals(GoogleLinkCheck.Fetched(mapOf("uid" to "task")), result)
        assertEquals(listOf("token1"), cleared)
    }

    @Test
    fun `取り直した鍵も断られたら連携切れになる`() {
        assertEquals(GoogleLinkCheck.AuthExpired, read { throw GoogleCalendarTypes.GoogleAuthRejected() })
        assertEquals(listOf("token1", "token2"), cleared)
    }

    @Test
    fun `古い鍵を消せない時は、連携切れにしない`() {
        val result = GoogleCalendarTypes.readWithToken(
            getToken = { "token${++tokens}" },
            clearToken = { throw IOException("offline") },
            read = { throw GoogleCalendarTypes.GoogleAuthRejected() },
        )
        assertEquals(GoogleLinkCheck.Failed, result)
        assertEquals(1, tokens)
    }

    @Test
    fun `カレンダーの一覧の API を使わず、読めたカレンダーの種類を集める`() {
        val urls = mutableListOf<String>()
        val types = GoogleCalendarTypes.fetchAllTypes(listOf("primary", "secret@group", "team@group"), 0L, 1_000L) { url ->
            urls += url
            when {
                "/calendars/primary/" in url && "pageToken" !in url ->
                    JSONObject("""{"items":[{"iCalUID":"a","eventType":"birthday"}],"nextPageToken":"p2"}""")
                "/calendars/primary/" in url -> JSONObject("""{"items":[{"iCalUID":"b","eventType":"outOfOffice"}]}""")
                "team" in url -> JSONObject("""{"items":[{"iCalUID":"c","eventType":"default"}]}""")
                else -> null
            }
        }
        assertEquals(mapOf("a" to "birthday", "b" to "outOfOffice", "c" to "default"), types)
        assertTrue(urls.toString(), urls.none { "calendarList" in it })
    }

    @Test
    fun `予定が0件でも読めていれば空、どれも読めなければ null`() {
        assertEquals(emptyMap<String, String>(), GoogleCalendarTypes.fetchAllTypes(listOf("primary"), 0L, 1L) { JSONObject() })
        assertNull(GoogleCalendarTypes.fetchAllTypes(listOf("primary", "x"), 0L, 1L) { null })
    }

    @Test
    fun `カレンダーの ID は、同じ種類のアカウントが端末に持つ物だけを使う`() {
        ShadowContentResolver.registerProviderInternal(CalendarContract.AUTHORITY, OwnerProvider())
        val ids = GoogleCalendarTypes.calendarIds(
            ApplicationProvider.getApplicationContext(),
            Account("Me@example.com", GoogleCalendarTypes.GOOGLE_ACCOUNT_TYPE),
        )
        assertEquals(listOf("primary", "team@group.calendar.google.com"), ids)
        assertEquals(listOf("Me@example.com", GoogleCalendarTypes.GOOGLE_ACCOUNT_TYPE), OwnerProvider.lastArgs)
    }

    private class OwnerProvider : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
            lastArgs = args.orEmpty().toList()
            return MatrixCursor(projection).apply {
                addRow(arrayOf("me@example.com"))
                addRow(arrayOf("team@group.calendar.google.com"))
                addRow(arrayOf<Any?>(null))
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

        companion object { var lastArgs: List<String> = emptyList() }
    }
}
