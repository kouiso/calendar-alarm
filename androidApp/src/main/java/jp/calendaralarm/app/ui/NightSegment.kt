package jp.calendaralarm.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.ui.theme.NightTokens

/** .seg: 外の角 16・外の余白 2・ボタンの間 2。ボタンは高さ 40 以上・角 12・文字 14 (選択中 SemiBold、ほか Medium)。selected が -1 ならどれも選ばない。[stackWhenTight] は、大きい文字で語が途中で折れる時に縦へ積む */
@Composable
fun NightSegment(
    labels: List<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    stackWhenTight: Boolean = false,
) {
    Layout(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(NightTokens.segTrack)
            .padding(2.dp)
            .selectableGroup(),
        content = {
            labels.forEachIndexed { i, label ->
                val sel = i == selected
                Box(
                    modifier = Modifier
                        .heightIn(min = 40.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(if (sel) NightTokens.segOn else Color.Transparent)
                        .selectable(selected = sel, role = Role.RadioButton) { onSelect(i) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label,
                        fontSize = 14.sp,
                        fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (sel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        },
    ) { buttons, constraints ->
        val gap = 2.dp.roundToPx()
        val gaps = gap * (buttons.size - 1).coerceAtLeast(0)
        val oneLine = buttons.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val total = if (constraints.hasBoundedWidth) (constraints.maxWidth - gaps).coerceAtLeast(0) else oneLine.sum()
        val spare = total - oneLine.sum()
        // 1行に収まらない時は、語の途中で折れないよう、いちばん長い語の幅を確保する
        val needed = if (spare >= 0) {
            // WHY: 文字と同じ幅にすると、選んだ時の地の端に文字がくっつく。余っている分だけ左右に 6 まで空ける
            val pad = minOf(12.dp.roundToPx(), spare / buttons.size.coerceAtLeast(1))
            oneLine.map { it + pad }
        } else {
            buttons.map { it.minIntrinsicWidth(Constraints.Infinity) }
        }
        if (stackWhenTight && constraints.hasBoundedWidth && needed.sum() > total) {
            val rows = buttons.map { it.measure(Constraints(minWidth = constraints.maxWidth, maxWidth = constraints.maxWidth)) }
            return@Layout layout(constraints.maxWidth, rows.sumOf { it.height } + gaps) {
                var y = 0
                rows.forEach {
                    it.placeRelative(0, y)
                    y += it.height + gap
                }
            }
        }
        val widths = segmentWidths(needed, total)
        val height = buttons.zip(widths).maxOfOrNull { (b, w) -> b.minIntrinsicHeight(w) } ?: 0
        val placed = buttons.zip(widths).map { (b, w) -> b.measure(Constraints.fixed(w, height)) }
        layout(total + gaps, height) {
            var x = 0
            placed.forEach {
                it.placeRelative(x, 0)
                x += it.width + gap
            }
        }
    }
}

/** 等分で文字が入るなら等分にする。入らない物だけ [needed] まで広げ、残りを他の物で等分する。足りない時は [needed] の比で縮める */
internal fun segmentWidths(needed: List<Int>, total: Int): List<Int> {
    val sum = needed.sum()
    if (sum > total) return needed.map { (it.toLong() * total / sum).toInt() }
    val widths = IntArray(needed.size)
    var rest = total
    var left = needed.size
    needed.withIndex().sortedByDescending { it.value }.forEach { (i, want) ->
        widths[i] = maxOf(want, rest / left)
        rest -= widths[i]
        left--
    }
    return widths.toList()
}
