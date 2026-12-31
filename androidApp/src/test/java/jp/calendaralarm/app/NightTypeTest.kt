package jp.calendaralarm.app

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.ui.theme.NightType
import jp.calendaralarm.app.ui.theme.OutfitFontFamily
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 文字の型が板の値と同じ (#406) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NightTypeTest {
    private fun assertType(
        name: String, style: TextStyle, size: Int, weight: Int, line: Double?, spacing: TextUnit = TextUnit.Unspecified,
    ) {
        assertEquals("$name 大きさ", size.sp, style.fontSize)
        assertEquals("$name 太さ", FontWeight(weight), style.fontWeight)
        assertEquals("$name 行の高さ", line?.em ?: TextUnit.Unspecified, style.lineHeight)
        assertEquals("$name 字間", spacing, style.letterSpacing)
    }

    @Test
    fun 文字の型は板の値と同じ() {
        assertType("画面の題", NightType.pageTitle, 27, 600, 1.35)
        assertType("次のアラームの時刻", NightType.heroTime, 44, 300, 1.0, (-0.02).em)
        assertType("小見出し", NightType.eyebrow, 11, 600, 1.4, 0.14.em)
        assertType("予定の詳細の題", NightType.sheetTitle, 25, 600, 1.45)
        assertType("予定の行の題", NightType.rowTitle, 15, 500, 1.45)
        assertType("繰り返し", NightType.repeatLabel, 14, 500, 1.45)
        assertType("テーマの名前", NightType.caption, 11, 400, null)
        assertEquals(OutfitFontFamily, NightType.heroTime.fontFamily)
    }
}
