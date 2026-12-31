package jp.calendaralarm.app

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import jp.calendaralarm.app.engine.RingingSlideSpec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 鳴動画面の寸法と色が、板 (design/asset の CSS と d68/ring.dc.html の style) の値であること (#346) */
class RingingBoardValuesTest {

    @Test
    fun `鳴動画面の寸法は板の値`() {
        val s = RingingSlideSpec
        assertEquals("輪", 240, s.DIAL_DP)
        assertEquals("内の輪", 192, s.DIAL_INNER_DP)
        assertEquals("時刻", 92f, s.DIAL_TIME_PER_DIAL * 240, 0.01f)
        assertEquals("時刻の字間 (em)", -0.035f, s.DIAL_TIME_LETTER_SPACING_PER_DIAL / s.DIAL_TIME_PER_DIAL, 0.0001f)
        assertEquals("停止のスライドの高さ", 72, s.TRACK_HEIGHT_DP)
        assertEquals("停止のスライドの角", 36, s.TRACK_CORNER_DP)
        assertEquals("停止のスライドの余白", 6, s.PAD_DP)
        assertEquals("スライドの文字", 17, s.SLIDE_LABEL_SP)
        assertEquals("スライドの文字の左端", 66, s.TRACK_LABEL_START_DP)
        assertEquals("つまみ", 60, s.THUMB_DP)
        assertEquals("つまみの四角", 20, s.STOP_ICON_DP)
        assertEquals("つまみの四角の角", 4, s.STOP_ICON_CORNER_DP)
        assertEquals("スヌーズの高さ", 64, s.SNOOZE_HEIGHT_DP)
        assertEquals("スヌーズの角", 32, s.SNOOZE_CORNER_DP)
        assertEquals("分数のボタンの高さ", 40, s.CHIP_HEIGHT_DP)
        assertEquals("分数のボタンの角", 14, s.CHIP_CORNER_DP)
        assertEquals("分数のボタンの間", 6, s.CHIP_GAP_DP)
        assertEquals("分数のボタンの文字", 13, s.CHIP_TEXT_SP)
        assertEquals("札の高さ", 36, s.DATE_HEIGHT_DP)
        assertEquals("札の角", 18, s.DATE_CORNER_DP)
        assertEquals("札の左右", 16, s.DATE_PAD_H_DP)
        assertEquals("画面の余白", listOf(30, 24, 18), listOf(s.SCREEN_PAD_TOP_DP, s.SCREEN_PAD_H_DP, s.SCREEN_PAD_BOTTOM_DP))
        assertEquals("下の操作群の間", listOf(10, 10, 10), listOf(s.ACTS_GAP_DP, s.STOP_GAP_DP, s.FOOT_GAP_DP))
        assertEquals("「○分後に開始」と題の間", 6, s.STARTS_IN_TO_TITLE_DP)
    }

    @Test
    fun `線と面の濃さは板の値`() {
        val s = RingingSlideSpec
        assertEquals("外の輪 (--acl)", 0.30f, s.DIAL_OUTER_ALPHA, 0f)
        assertEquals("内の輪 (--acl の 60%)", 0.18f, s.DIAL_INNER_ALPHA, 0f)
        assertEquals("スライドの線 (--acl)", 0.30f, s.TRACK_STROKE_ALPHA, 0f)
        assertEquals("札の面 (--glass 白 8%)", 0x14FFFFFF, s.DATE_FILL_ARGB)
        assertEquals("札の線 (--hair 白 6%)", 0x0FFFFFFF, s.DATE_STROKE_ARGB)
    }

    @Test
    fun `大きいボタンの時の値は変えない`() {
        val s = RingingSlideSpec
        assertEquals(
            listOf(124, 32, 24, 12, 176, 140, 66, 22),
            listOf(
                s.LARGE_BUTTON_HEIGHT_DP, s.LARGE_BUTTON_CORNER_DP, s.LARGE_BUTTON_TEXT_SP, s.LARGE_BUTTON_GAP_DP,
                s.LARGE_DIAL_DP, s.LARGE_DIAL_INNER_DP, s.LARGE_DIAL_TIME_SP, s.LARGE_TITLE_SP,
            ),
        )
    }

    @Test
    fun `補助の文字と下の文字は背景と読める明るさの差がある`() {
        val s = RingingSlideSpec
        assertEquals("--mu", 0xFF9AA3B2.toInt(), s.SUB_TEXT_ARGB)
        assertEquals("--mu", 0xFF9AA3B2.toInt(), s.FOOT_TEXT_ARGB)
        assertEquals("--bg", 0xFF0A0C11.toInt(), s.BACKGROUND_ARGB)
        val bg = Color(s.BACKGROUND_ARGB).luminance()
        for (argb in listOf(s.SUB_TEXT_ARGB, s.FOOT_TEXT_ARGB, s.TEXT_ARGB)) {
            val ratio = (Color(argb).luminance() + 0.05f) / (bg + 0.05f)
            assertTrue("明るさの差 $ratio", ratio >= 4.5f)
        }
    }
}
