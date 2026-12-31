package jp.calendaralarm.app.data.calendar

import android.accounts.Account
import android.accounts.AccountManager
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import com.google.android.gms.auth.GoogleAuthException
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.common.api.Scope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.Instant

/** 連携したアカウント1つぶんの読み取りの結果 */
internal sealed interface GoogleLinkCheck {
    /** @property types iCalUID → eventType */
    data class Fetched(val types: Map<String, String>) : GoogleLinkCheck

    /** 鍵が取れない・API が 401。連携し直すと直る */
    data object AuthExpired : GoogleLinkCheck

    /** 連携したアドレスが端末の Google アカウントに無い */
    data object AccountMissing : GoogleLinkCheck

    /** 通信の失敗ほか。連携の状態は変えない */
    data object Failed : GoogleLinkCheck
}

/**
 * Google Calendar API の eventType 取得レイヤ。
 *
 * 背景: 元アプリの種別フィルタは Google Calendar の正規 eventType
 * (birthday / outOfOffice / workingLocation / task / default) に対応するが、
 * CalendarContract / EventKit どちらのOSカレンダー経路にもこの型は載らない。
 * 取得には Google アカウント連携 (calendar.events.readonly) が必須。
 * イベント照合は OS カレンダーの iCalUID ↔ API の iCalUID で行う。
 */
object GoogleCalendarTypes {

    /** 連携に要求する OAuth スコープ (イベント読取のみ)。 */
    const val CALENDAR_EVENTS_READONLY = "https://www.googleapis.com/auth/calendar.events.readonly"
    private const val AUTH_SCOPE = "oauth2:$CALENDAR_EVENTS_READONLY"
    private const val PRIMARY = "primary"
    private const val API = "https://www.googleapis.com/calendar/v3"

    /** 端末の Google アカウントの種類。AccountManager と AuthorizationRequest で同じ値を使う。 */
    const val GOOGLE_ACCOUNT_TYPE = "com.google"

    /**
     * 設定画面の「連携」ボタンが最初に出す、端末の Google アカウントを選ぶ画面。
     * play-services-auth 22 で GoogleSignIn（選んだアカウントのメールを返していた）が無くなったため、
     * アカウントは OS の選択画面で選ぶ。ここで選んだアカウントはこのアプリから見えるようになるので、
     * [fetchEventTypes] の AccountManager 検索もそのまま見つけられる。
     */
    fun accountChooserIntent(): Intent = AccountManager.newChooseAccountIntent(
        null,
        null,
        arrayOf(GOOGLE_ACCOUNT_TYPE),
        null,
        null,
        null,
        null,
    )

    /**
     * 選んだアカウントに、イベント読取のスコープの同意を求める要求。
     * 同意が済むと [fetchEventTypes] の GoogleAuthUtil.getToken が同じアカウントでトークンを取れる。
     */
    fun authorizationRequest(accountEmail: String): AuthorizationRequest = AuthorizationRequest.builder()
        .setRequestedScopes(listOf(Scope(CALENDAR_EVENTS_READONLY)))
        .setAccount(Account(accountEmail, GOOGLE_ACCOUNT_TYPE))
        .build()

    /**
     * 連携済みアカウントの Calendar API から [beginMillis, endMillis) の
     * iCalUID → eventType マップを読む。
     * [GoogleLinkCheck.Fetched] 以外では、呼び出し側は googleEventType を埋めず
     * タイトル判定へフォールバックする。
     */
    internal suspend fun fetchEventTypes(
        context: Context,
        accountEmail: String,
        beginMillis: Long,
        endMillis: Long,
    ): GoogleLinkCheck = withContext(Dispatchers.IO) {
        val account = AccountManager.get(context)
            .getAccountsByType(GOOGLE_ACCOUNT_TYPE)
            .firstOrNull { it.name.equals(accountEmail, ignoreCase = true) }
            // AccountManager に無い = 端末にもGoogleログイン無し。トークンは取れない。
            ?: return@withContext GoogleLinkCheck.AccountMissing
        val ids = calendarIds(context, account)
        readWithToken(
            getToken = { GoogleAuthUtil.getToken(context, account, AUTH_SCOPE) },
            clearToken = { GoogleAuthUtil.clearToken(context, it) },
            read = { token -> fetchAllTypes(ids, beginMillis, endMillis) { getJson(it, token) } },
        )
    }

    /** API が 401 を返した */
    internal class GoogleAuthRejected : Exception()

    /** UserRecoverableAuthException も GoogleAuthException の仲間。通信の失敗は IOException で来る */
    internal fun classifyTokenFailure(e: Throwable): GoogleLinkCheck =
        if (e is GoogleAuthException) GoogleLinkCheck.AuthExpired else GoogleLinkCheck.Failed

    /** [read] が null を返すのは、読めなかった時 */
    internal fun readWithToken(
        getToken: () -> String,
        clearToken: (String) -> Unit,
        read: (String) -> Map<String, String>?,
    ): GoogleLinkCheck {
        // WHY: 端末が覚えている鍵が古いだけでも 401 になる。1回目で切れた事にすると、生きている連携を切れたと知らせる
        repeat(2) {
            val token = runCatching(getToken).getOrElse { return classifyTokenFailure(it) }
            val result = runCatching { read(token) }
            if (result.exceptionOrNull() !is GoogleAuthRejected) {
                return result.getOrNull()?.let { GoogleLinkCheck.Fetched(it) } ?: GoogleLinkCheck.Failed
            }
            // WHY: 古い鍵を消せないと、次も同じ鍵が返って401になる。連携が切れた証拠にはならない
            if (runCatching { clearToken(token) }.isFailure) return GoogleLinkCheck.Failed
        }
        return GoogleLinkCheck.AuthExpired
    }

    /**
     * [calendarIds] の events.list を走査して iCalUID→eventType を集める。
     * 共有のカレンダーは1つずつ権限が違うので、読めない物は飛ばす。1つも読めなければ null
     */
    internal fun fetchAllTypes(
        calendarIds: List<String>,
        beginMillis: Long,
        endMillis: Long,
        get: (url: String) -> JSONObject?,
    ): Map<String, String>? {
        val out = mutableMapOf<String, String>()
        var readAny = false
        for (calId in calendarIds) {
            var pageToken: String? = null
            do {
                val url = buildString {
                    append("$API/calendars/").append(URLEncoder.encode(calId, "UTF-8"))
                    append("/events?singleEvents=false&showDeleted=false")
                    append("&timeMin=").append(Instant.ofEpochMilli(beginMillis))
                    append("&timeMax=").append(Instant.ofEpochMilli(endMillis))
                    append("&fields=items(iCalUID,eventType),nextPageToken")
                    if (pageToken != null) append("&pageToken=").append(pageToken)
                }
                val json = get(url) ?: break
                readAny = true
                val items = json.optJSONArray("items")
                if (items != null) {
                    for (i in 0 until items.length()) {
                        val it = items.optJSONObject(i) ?: continue
                        val uid = it.optString("iCalUID")
                        val type = it.optString("eventType")
                        if (uid.isNotEmpty() && type.isNotEmpty()) out[uid] = type
                    }
                }
                pageToken = json.optString("nextPageToken").ifEmpty { null }
            } while (pageToken != null)
        }
        return if (readAny) out else null
    }

    /**
     * [account] のカレンダーの API 上の ID。
     *
     * WHY: API の calendarList は calendar.events.readonly では読めない。許可を広げずに済むよう、
     * 端末が持つ同じカレンダーの持ち主 (Google のカレンダーでは API の ID と同じ値) を使う
     */
    internal fun calendarIds(context: Context, account: Account): List<String> {
        val owners = runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars.OWNER_ACCOUNT),
                "${CalendarContract.Calendars.ACCOUNT_NAME} = ? AND ${CalendarContract.Calendars.ACCOUNT_TYPE} = ?",
                arrayOf(account.name, account.type),
                null,
            )?.use { c ->
                buildList { while (c.moveToNext()) c.getString(0)?.takeIf { it.isNotEmpty() }?.let(::add) }
            }
        }.getOrNull().orEmpty()
        return listOf(PRIMARY) + owners.filterNot { it.equals(account.name, ignoreCase = true) }.distinct()
    }

    /** 読めなければ null。401 の時だけ [GoogleAuthRejected] を投げる */
    private fun getJson(url: String, token: String): JSONObject? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.connectTimeout = 15_000
            conn.readTimeout = 15_000
            if (conn.responseCode == HttpURLConnection.HTTP_UNAUTHORIZED) throw GoogleAuthRejected()
            if (conn.responseCode !in 200..299) return null
            JSONObject(conn.inputStream.bufferedReader().readText())
        } finally {
            conn.disconnect()
        }
    }.getOrElse { if (it is GoogleAuthRejected) throw it else null }
}
