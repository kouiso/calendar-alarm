package jp.calendaralarm.app.ui

import android.content.Context
import android.content.res.Resources
import android.text.format.DateFormat
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import jp.calendaralarm.app.R
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal enum class DatePattern {
    TIME, TIME_PADDED, MONTH_DAY_WEEKDAY, SHORT_DATE_WEEKDAY, DAY_WEEKDAY, SHORT_DATE, HOUR, TIME_SECONDS,
}

/** 画面に出す日付と時刻の書式。端末の地域と12/24時間の設定に従う (#293) */
internal object DateTimeText {
    // WHY: 12/24時間の設定は Compose が見張らない。読んだ所を設定の変化で描き直させるため、最後に見た値を状態に置く
    private var last24Hour by mutableStateOf<Boolean?>(null)

    fun is24Hour(context: Context): Boolean = last24Hour.let { DateFormat.is24HourFormat(context) }

    /** 端末の設定から画面に戻った時に呼ぶ。12/24時間が変わっていれば時刻を出している所が描き直される */
    fun refresh(context: Context) {
        last24Hour = DateFormat.is24HourFormat(context)
    }

    /** 書式の文字を返す。日本語の24時間表記は、地域に従わせる前の書式を変えない */
    fun pattern(res: Resources, locale: Locale, is24Hour: Boolean, kind: DatePattern): String {
        fun best(skeleton: String) = DateFormat.getBestDateTimePattern(locale, skeleton)
        fun byHour(hour24: String, hour12: String) = best(if (is24Hour) hour24 else hour12)
        if (locale.language == Locale.JAPANESE.language) {
            return when (kind) {
                DatePattern.TIME -> if (is24Hour) "H:mm" else best("hm")
                DatePattern.TIME_PADDED -> if (is24Hour) "HH:mm" else best("hm")
                DatePattern.MONTH_DAY_WEEKDAY -> res.getString(R.string.date_pattern_month_day_weekday)
                DatePattern.SHORT_DATE_WEEKDAY -> "M/d(E)"
                DatePattern.DAY_WEEKDAY -> "d(E)"
                DatePattern.SHORT_DATE -> "M/d"
                DatePattern.HOUR -> if (is24Hour) res.getString(R.string.time_pattern_hour) else best("h")
                DatePattern.TIME_SECONDS -> if (is24Hour) "HH:mm:ss" else best("hms")
            }
        }
        return when (kind) {
            DatePattern.TIME, DatePattern.TIME_PADDED -> byHour("Hm", "hm")
            DatePattern.MONTH_DAY_WEEKDAY -> best("MMMEd")
            DatePattern.SHORT_DATE_WEEKDAY -> best("MdE")
            DatePattern.DAY_WEEKDAY -> best("dE")
            DatePattern.SHORT_DATE -> best("Md")
            DatePattern.HOUR -> byHour("H", "ha")
            DatePattern.TIME_SECONDS -> byHour("Hms", "hms")
        }
    }

    fun format(context: Context, kind: DatePattern, millis: Long): String =
        formatter(context, kind).format(Date(millis))

    // WHY: 0時が夏時間の切り替えで無い日でも、同じ日付になるよう昼を渡す
    fun format(context: Context, kind: DatePattern, date: LocalDate): String =
        format(context, kind, date.atTime(12, 0).toInstant(TimeZone.currentSystemDefault()).toEpochMilliseconds())

    // WHY: 端末の時間帯の今日で書くと、夏時間に切り替わる日に無い時刻 (2:30 など) が1時間ずれる
    fun clock(context: Context, hour: Int, minute: Int, kind: DatePattern = DatePattern.TIME): String =
        formatter(context, kind)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
            .format(Date((hour * 60 + minute) * 60_000L))

    fun clock(context: Context, minuteOfDay: Int): String = clock(context, minuteOfDay / 60, minuteOfDay % 60)

    fun dateTime(
        context: Context,
        dateKind: DatePattern,
        millis: Long,
        timeKind: DatePattern = DatePattern.TIME,
    ): String = "${format(context, dateKind, millis)} ${format(context, timeKind, millis)}"

    private fun formatter(context: Context, kind: DatePattern): SimpleDateFormat {
        val locale = context.resources.configuration.locales[0]
        return SimpleDateFormat(pattern(context.resources, locale, is24Hour(context), kind), locale)
    }
}
