package jp.calendaralarm.app.engine

import android.content.Context
import android.graphics.Paint
import androidx.core.content.res.ResourcesCompat
import jp.calendaralarm.app.R

/**
 * 輪の中の時刻の文字を縮める割合。12時間表記の「10:44 PM」は24時間表記の大きさのままだと画面の幅を超えるので、
 * 内の輪に入るまで縮める。24時間表記は 1 (#293)
 */
internal fun ringTimeFit(context: Context, time: String): Float {
    if (time.length <= "00:00".length) return 1f
    val paint = Paint().apply {
        textSize = 100f
        letterSpacing = RingingSlideSpec.DIAL_TIME_LETTER_SPACING_PER_DIAL / RingingSlideSpec.DIAL_TIME_PER_DIAL
        runCatching { ResourcesCompat.getFont(context, R.font.outfit_extralight) }.getOrNull()?.let {
            typeface = it
            fontVariationSettings = "'wght' 200"
        }
    }
    val widthPerDial = paint.measureText(time) / paint.textSize * RingingSlideSpec.DIAL_TIME_PER_DIAL
    return (RingingSlideSpec.dialInnerRatio(largeButtons = false) * INNER_FILL / widthPerDial).coerceAtMost(1f)
}

// 内の輪の線に文字が触れないよう、直径より少し狭くする
private const val INNER_FILL = 0.92f
