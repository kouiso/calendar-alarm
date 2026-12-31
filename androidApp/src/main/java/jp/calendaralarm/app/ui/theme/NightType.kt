package jp.calendaralarm.app.ui.theme

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/**
 * 板の文字の型 (#406)。行番号は design/asset/41384cd4ff5e02c5cffc251dcfb23a2b.css。
 * 色は入れない。鳴動の題とスヌーズは、代わりの画面 (View) も同じ値を引けるよう RingingSlideSpec に置く
 */
object NightType {
    /** .h1.lg (22-23行) */
    val pageTitle = TextStyle(
        fontFamily = AppFontFamily, fontSize = 27.sp, fontWeight = FontWeight.SemiBold, lineHeight = 1.35.em,
    )

    /** .big (105行) */
    val heroTime = TextStyle(
        fontFamily = OutfitFontFamily, fontSize = 44.sp, fontWeight = FontWeight.Light,
        letterSpacing = (-0.02).em, lineHeight = 1.em, fontFeatureSettings = "tnum",
    )

    /** .eye (29行) */
    val eyebrow = TextStyle(
        fontFamily = AppFontFamily, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.14.em, lineHeight = 1.4.em,
    )

    /** .st を 25 にした物 (d68/home.dc.html 121行) */
    val sheetTitle = TextStyle(
        fontFamily = AppFontFamily, fontSize = 25.sp, fontWeight = FontWeight.SemiBold, lineHeight = 1.45.em,
    )

    /** .t (27行) */
    val rowTitle = TextStyle(
        fontFamily = AppFontFamily, fontSize = 15.sp, fontWeight = FontWeight.Medium, lineHeight = 1.45.em,
    )

    /** アラームの繰り返し (d68/tabs.dc.html 53行) */
    val repeatLabel = TextStyle(
        fontFamily = AppFontFamily, fontSize = 14.sp, fontWeight = FontWeight.Medium, lineHeight = 1.45.em,
    )

    /** テーマの名前 (p154.dc.html の .pal) */
    val caption = TextStyle(fontFamily = AppFontFamily, fontSize = 11.sp, fontWeight = FontWeight.Normal)
}
