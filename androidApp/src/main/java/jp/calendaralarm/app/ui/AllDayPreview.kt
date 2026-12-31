package jp.calendaralarm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.R
import jp.calendaralarm.app.shared.logic.SettingsPreview
import jp.calendaralarm.app.ui.theme.NightTokens
import jp.calendaralarm.app.ui.theme.OutfitFontFamily

internal const val ALL_DAY_PREVIEW_TAG = "all-day-preview"

/**
 * 終日の予定がいつ鳴るかの見本 (板 p144.dc.html 列1 の .prev、#410)。鳴らさない時は何も出さない。
 * WHY: 終日の時刻からも「何分前」を引いて鳴る。引かずに出すと、実際と違う時刻を「鳴る」と見せる
 */
@Composable
internal fun AllDayPreview(allDayMinutes: Int, minutesBefore: Int, modifier: Modifier = Modifier) {
    if (allDayMinutes < 0) return
    val time = DateTimeText.clock(LocalContext.current, SettingsPreview.ringMinute(allDayMinutes, minutesBefore))
    Column(
        modifier.fillMaxWidth().testTag(ALL_DAY_PREVIEW_TAG)
            .clip(RoundedCornerShape(16.dp)).background(NightTokens.raised)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.settings_allday_preview_event),
            fontSize = 13.sp, lineHeight = 1.55.em, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            highlightTime(stringResource(R.string.settings_allday_preview_result, time), time, MaterialTheme.colorScheme.primary),
            fontSize = 14.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** [text] の中の [time] だけを、数字の書体とテーマ色にする */
internal fun highlightTime(text: String, time: String, color: Color): AnnotatedString {
    val start = text.indexOf(time)
    if (start < 0) return AnnotatedString(text)
    val style = SpanStyle(color = color, fontFamily = OutfitFontFamily, fontSize = 17.sp)
    return AnnotatedString(text, listOf(AnnotatedString.Range(style, start, start + time.length)))
}
