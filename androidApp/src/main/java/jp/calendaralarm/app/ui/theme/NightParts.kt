package jp.calendaralarm.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.R

// 板 (design/asset の CSS) の共通部品。画面ごとに同じ形を使うため、値はここに集める。
// このファイルに日本語の文字列は書かない (scripts/hardcoded-ja/check.mjs の数が増えるため)。

/** 色の明暗。端末の設定ではなく、今の MaterialTheme の背景で決める (鳴動画面は端末がライトでもダークで描く) */
@Composable
fun isNightDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f

/** CSS 変数のうち、MaterialTheme の色の名前と1対1に当たらない物 */
object NightTokens {
    /** --raised */
    val raised: Color
        @Composable get() = MaterialTheme.colorScheme.surfaceContainerHigh

    /** --hair */
    val hair: Color
        @Composable get() = if (isNightDark()) Color(0x0FFFFFFF) else Color(0x1214171F)

    /** --out */
    val out: Color
        @Composable get() = if (isNightDark()) Color(0xFF7B8494) else Color(0xFF737B8A)

    /** --segtr */
    val segTrack: Color
        @Composable get() = if (isNightDark()) Color(0xFF141821) else Color(0xFFE6E8EE)

    /** --segon */
    val segOn: Color
        @Composable get() = if (isNightDark()) Color(0xFF262C38) else Color(0xFFFFFFFF)

    /** --gg: Google から来た物 */
    val google: Color
        @Composable get() = if (isNightDark()) Color(0xFF8AB4F8) else Color(0xFF1A56C4)

    /** --scrim */
    val scrim: Color
        @Composable get() = if (isNightDark()) Color(0xA3030407) else Color(0x7514171F)

    /** --acs: テーマ色の薄い塗り */
    val accentSoft: Color
        @Composable get() = MaterialTheme.colorScheme.primary.copy(alpha = if (isNightDark()) 0.15f else 0.10f)

    /** --acl */
    val accentRing: Color
        @Composable get() = MaterialTheme.colorScheme.primary.copy(alpha = if (isNightDark()) 0.30f else 0.26f)

    /** --ngl */
    val warnRing: Color
        @Composable get() = if (isNightDark()) Color(0x52FF8A80) else Color(0x47B3261E)

    /** --okl */
    val okRing: Color
        @Composable get() = if (isNightDark()) Color(0x526FD6A6) else Color(0x4718734B)
}

object NightShapes {
    /** .card */
    val card = RoundedCornerShape(20.dp)

    /** .hero */
    val hero = RoundedCornerShape(22.dp)

    /** .banner・.prev */
    val banner = RoundedCornerShape(16.dp)

    /** .c・.btn・.ob・.ghost */
    val pill = RoundedCornerShape(50)
}

/** .card: 角 20・背景 --card・内側に 1dp の --hair・余白 上下 14 左右 16・中の間 10 */
@Composable
fun NightCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
    spacing: Dp = 10.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val clickModifier = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Column(
        modifier
            .fillMaxWidth()
            .clip(NightShapes.card)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .border(1.dp, NightTokens.hair, NightShapes.card)
            .then(clickModifier)
            .padding(contentPadding),
        verticalArrangement = Arrangement.spacedBy(spacing),
        content = content,
    )
}

/** .card.ls: 一覧用。余白は上下 4 左右 16・中の間 0 (行の余白は行が持つ) */
@Composable
fun NightListCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    NightCard(
        modifier = modifier,
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
        spacing = 0.dp,
        content = content,
    )
}

const val NIGHT_DIVIDER_TAG = "night-divider"

/** 行の間の 1dp の線 (--div) */
@Composable
fun NightDivider(modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(MaterialTheme.colorScheme.outlineVariant)
            .testTag(NIGHT_DIVIDER_TAG),
    )
}

/** .btn: 高さ 52 (既定)・角は高さの半分・背景 --ac・文字 --onac・SemiBold */
@Composable
fun NightButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 52.dp,
    fontSize: TextUnit = 16.sp,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .height(height)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(RoundedCornerShape(height / 2))
            .background(MaterialTheme.colorScheme.primary)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onPrimary,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

/** .ob: 高さ 52・角 26・背景なし・内側 1dp の --out・文字 15 Medium --tx。押せない時は濃さ .45 */
@Composable
fun NightOutlineButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Box(
        modifier
            .height(52.dp)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(NightShapes.pill)
            .border(1.dp, NightTokens.out, NightShapes.pill)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * .c: 高さ 40 (既定)・角は丸ごと・左右 15・背景 --raised と内側 1dp の --hair・文字 13 Medium --tx。
 * 選択中は背景 --ac・文字 --onac・SemiBold・線なし。押せない時は濃さ .45。
 * [wrap] は、長い札が狭い画面と大きい文字で切れないよう、入らない時に折り返す
 */
@Composable
fun NightChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    height: Dp = 40.dp,
    wrap: Boolean = false,
) {
    Box(
        modifier
            .heightIn(min = height)
            .alpha(if (enabled) 1f else 0.45f)
            .clip(NightShapes.pill)
            .background(if (selected) MaterialTheme.colorScheme.primary else NightTokens.raised)
            .then(if (selected) Modifier else Modifier.border(1.dp, NightTokens.hair, NightShapes.pill))
            .selectable(selected, enabled = enabled, role = Role.Checkbox, onClick = onClick)
            .padding(horizontal = 15.dp),
        contentAlignment = Alignment.Center,
    ) {
        NightChoiceText(label, selected, wrap)
    }
}

/** .d: 丸 36 (既定)・背景 --raised・文字 13 Medium --tx。選択中は背景 --ac・文字 --onac・SemiBold */
@Composable
fun NightDayCircle(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 36.dp,
) {
    Box(
        modifier
            .size(size)
            .clip(CircleShape)
            .background(if (selected) MaterialTheme.colorScheme.primary else NightTokens.raised)
            .selectable(selected, role = Role.Checkbox, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        NightChoiceText(label, selected)
    }
}

@Composable
private fun NightChoiceText(label: String, selected: Boolean, wrap: Boolean = false) {
    Text(
        label,
        color = if (selected) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
        fontSize = 13.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        maxLines = if (wrap) Int.MAX_VALUE else 1,
        softWrap = wrap,
    )
}

/** .ib: 44×44 の押せる印 (印 22・色は既定で --mu)。[running] の間は輪に替えて押せない */
@Composable
fun NightIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    running: Boolean = false,
) {
    Box(
        modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(enabled = !running, role = Role.Button, onClick = onClick)
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        if (running) {
            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        } else {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        }
    }
}

/** .sw の色。OFF は枠とつまみが --out で中は透ける。ON は --ac の地に --onac のつまみ */
@Composable
private fun nightSwitchColors(): SwitchColors {
    val out = NightTokens.out
    val on = MaterialTheme.colorScheme.primary
    val onThumb = MaterialTheme.colorScheme.onPrimary
    return SwitchDefaults.colors(
        checkedThumbColor = onThumb,
        checkedTrackColor = on,
        checkedBorderColor = Color.Transparent,
        uncheckedThumbColor = out,
        uncheckedTrackColor = Color.Transparent,
        uncheckedBorderColor = out,
        // WHY: 押せない時の Material3 の既定は別の色になる。板は同じ色のまま全体を薄くする
        disabledCheckedThumbColor = onThumb,
        disabledCheckedTrackColor = on,
        disabledCheckedBorderColor = Color.Transparent,
        disabledUncheckedThumbColor = out,
        disabledUncheckedTrackColor = Color.Transparent,
        disabledUncheckedBorderColor = out,
    )
}

/**
 * .sw: 52×32。Material3 の Switch は触れる範囲のために高さ 48 で場所を取り、板の間 2 や帯の高さ 78 が崩れるので、
 * 場所は見た目の 32 にする (触れる範囲は 48 のまま)。
 * WHY: 行の高さをスイッチが決めている所では、場所が 32 だと上下の行のスイッチと触れる範囲が重なる。
 * そこは modifier に minimumInteractiveComponentSize() を渡して 48 の場所を取る
 */
@Composable
fun NightSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier.height(32.dp).alpha(if (enabled) 1f else 0.4f),
        enabled = enabled,
        colors = nightSwitchColors(),
    )
}

/** .lnk: 幅いっぱい・高さ 44 以上・14sp Medium・--mu・背景なし */
@Composable
fun NightLinkButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp)
            .clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/** .hero の輪1つ。中心は欄の右端と上端からの距離 */
internal data class HeroRing(val centerFromRight: Dp, val centerFromTop: Dp, val radius: Dp, val alpha: Float)

/** .hero::before (148・right -9・top -33) と ::after (104・right 13・top -11)。線は枠の内側なので半径は 0.5 小さい */
internal val HERO_RINGS = listOf(
    HeroRing(65.dp, 41.dp, 73.5.dp, 1f),
    HeroRing(65.dp, 41.dp, 51.5.dp, 0.6f),
)

/** 二重の輪を線 1dp で描く。欄の外にはみ出すので、clip は呼ぶ側が先に付ける */
fun Modifier.nightHeroRings(color: Color): Modifier = drawBehind {
    HERO_RINGS.forEach { ring ->
        drawCircle(
            color = color.copy(alpha = color.alpha * ring.alpha),
            radius = ring.radius.toPx(),
            center = Offset(size.width - ring.centerFromRight.toPx(), ring.centerFromTop.toPx()),
            style = Stroke(width = 1.dp.toPx()),
        )
    }
}

/**
 * .banner: 角 16・余白 上下 8 左 14 右 10・高さ 56 以上・中の間 10・文字 13 行の高さ 1.5。
 * action が null の時はボタンを置かない。ボタンは高さ 44 以上・左右 10・13 SemiBold
 */
@Composable
fun NightBanner(
    message: String,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier
            .clip(NightShapes.banner)
            .background(containerColor)
            .heightIn(min = 56.dp)
            .padding(start = 14.dp, end = 10.dp, top = 8.dp, bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            message,
            modifier = Modifier.weight(1f),
            color = contentColor,
            fontSize = 13.sp,
            lineHeight = 19.5.sp,
        )
        if (action != null && onAction != null) {
            Box(
                Modifier
                    .heightIn(min = 44.dp)
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(action, color = contentColor, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/**
 * .ico: 60 の丸に 1dp の ringColor、外に 80 の丸 (濃さ .5)。印 28。
 * 外の丸の線が外へ 0.5 出るので、親に切られないよう全体を 81 にする (外の余白は 10.5)。
 *
 * 余白は padding(10.5.dp) にしない。Compose の padding は Dp を px へ丸める (Dp.roundToPx は四捨五入) ので、
 * 10.5 を両側に付けると 11 + 11 で 82 になり、81 にならない (CI: NightPartsTest / AskSheetShapeTest で実測した差)。
 * そこで箱を 81 に固定し、2つの輪は箱の中心 (40.5, 40.5) を基準に drawBehind で描いて端数を丸めさせない
 */
@Composable
fun NightIconRings(
    icon: ImageVector,
    ringColor: Color,
    iconTint: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .size(81.dp)
            .drawBehind {
                // 外の丸: 半径 40 の線 (濃さ .5)
                drawCircle(
                    color = ringColor.copy(alpha = ringColor.alpha * 0.5f),
                    radius = 40.dp.toPx(),
                    style = Stroke(width = 1.dp.toPx()),
                )
                // 内の丸: 60 の丸の内側に 1dp の線 (border と同じ。線の中心は半径 29.5)
                drawCircle(
                    color = ringColor,
                    radius = 29.5.dp.toPx(),
                    style = Stroke(width = 1.dp.toPx()),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(28.dp))
    }
}

/** .sheet::before: 36×4・角 2・色 outline (--bd)・上 12・下 16 (margin 6 と gap 10) */
@Composable
fun NightSheetHandle() {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .padding(top = 12.dp, bottom = 16.dp)
                .size(width = 36.dp, height = 4.dp)
                .background(MaterialTheme.colorScheme.outline, RoundedCornerShape(2.dp)),
        )
    }
}

private val NIGHT_SHEET_CORNER = 28.dp
private val NightSheetShape = RoundedCornerShape(topStart = NIGHT_SHEET_CORNER, topEnd = NIGHT_SHEET_CORNER)

/**
 * .sheet の上の線 (box-shadow: 0 -1px 0 --hair)。面の上の縁に沿って、角の丸みが終わる所まで描く。
 * ModalBottomSheet の modifier は面が下へずれる前の位置に効くので、border を渡すと線だけ画面の上に残る。
 * 面と一緒に動く中身 (つまみの行) の側で描く
 */
internal fun Modifier.nightSheetTopLine(color: Color): Modifier = drawBehind {
    val line = 1.dp.toPx()
    val corner = NIGHT_SHEET_CORNER.toPx()
    clipRect(bottom = corner) {
        drawRoundRect(
            color = color,
            topLeft = Offset(line / 2, line / 2),
            size = Size(size.width - line, corner * 3),
            cornerRadius = CornerRadius(corner - line / 2),
            style = Stroke(width = line),
        )
    }
}

/**
 * .dim と .sheet: 下から出る面。上の角 28・面 --card・上に 1dp の --hair・つまみは [NightSheetHandle]。
 * 半分の高さで止まる段があると下のボタンが切れるので、初めから全部を出す
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NightModalSheet(onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = NightSheetShape,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 0.dp,
        scrimColor = NightTokens.scrim,
        dragHandle = { Box(Modifier.nightSheetTopLine(NightTokens.hair)) { NightSheetHandle() } },
        content = content,
    )
}

const val NIGHT_TOP_BAR_BACK_TAG = "night-top-bar-back"

/**
 * .top と .back と .h1: 高さ 78 以上・余白 上 26 左右 12 下 8・戻る 44×44 (印 22・--tx)・間 2・
 * 題は titleSize・SemiBold・行の高さ 1.35。右に actions (44×44・印 22) を置く。
 * IconButton は押した時の丸が 40dp で板の 44 と合わないので使わない
 */
@Composable
fun NightTopBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    titleSize: TextUnit = 21.sp,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val backLabel = stringResource(R.string.common_back)
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 78.dp)
            .padding(start = 12.dp, end = 12.dp, top = 26.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Box(
            Modifier
                .size(44.dp)
                .testTag(NIGHT_TOP_BAR_BACK_TAG)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onBack)
                .semantics { contentDescription = backLabel },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.size(22.dp),
            )
        }
        Text(
            title,
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = titleSize,
            fontWeight = FontWeight.SemiBold,
            lineHeight = titleSize * 1.35f,
        )
        actions()
    }
}

/** .top.pl: 高さ 78 以上・余白 上 26 下 8 左右 20。文字は 30sp SemiBold (大きさは #406 が直す) */
@Composable
fun NightPageTitle(
    title: String,
    modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 78.dp)
            .padding(start = 20.dp, end = 20.dp, top = 26.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            color = MaterialTheme.colorScheme.onSurface,
            style = NightType.pageTitle,
        )
        trailing()
    }
}
