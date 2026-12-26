package com.calendaralarm

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.GradientDrawable
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsPropertyKey
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.test.core.app.ApplicationProvider
import com.calendaralarm.engine.RINGING_WEATHER_TAG
import com.calendaralarm.engine.RING_DATE_TAG
import com.calendaralarm.engine.RING_DIAL_TAG
import com.calendaralarm.engine.RingingOverlay
import com.calendaralarm.engine.RingingScreen
import com.calendaralarm.engine.RingingSlideSpec
import com.calendaralarm.engine.SLIDE_THUMB_TAG
import com.calendaralarm.engine.SLIDE_TRACK_TAG
import com.calendaralarm.engine.SNOOZE_BUTTON_TAG
import com.calendaralarm.engine.SNOOZE_CHOOSE_CLOSED_ICON_TAG
import com.calendaralarm.engine.SNOOZE_CHOOSE_OPEN_ICON_TAG
import com.calendaralarm.engine.SNOOZE_CHOOSE_TAG
import com.calendaralarm.shared.model.CurrentWeather
import com.calendaralarm.ui.baseGradientStops
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import com.calendaralarm.ui.theme.OutfitFontFamily
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * 鳴動画面と重ねて出す停止画面の部品が、板 (d68/ring.dc.html・p152.dc.html の列1) の大きさで描かれること (#346)。
 * 定数だけでなく、画面に出た部品を測る。mdpi なので 1px = 1dp。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-mdpi")
class RingingBoardShapeTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app: CalendarAlarmApp = ApplicationProvider.getApplicationContext()

    private companion object {
        const val CHOOSE = "スヌーズ時間を選ぶ"
        const val SLIDE = "スライドして停止"
        val PRESETS = listOf(5, 10, 15, 30, 45, 60)
    }

    private val activity: ComponentActivity by lazy { Robolectric.buildActivity(ComponentActivity::class.java).setup().get() }

    @After
    fun tearDown() {
        RuntimeEnvironment.setFontScale(1f)
    }

    private fun showScreen(weather: CurrentWeather? = null) {
        activity.setContent {
            CalendarAlarmTheme(themeId = "default", darkTheme = true) {
                RingingScreen(
                    title = "定例ミーティング",
                    triggerAtMillis = System.currentTimeMillis(),
                    eventStartMillis = null,
                    snoozeMinutes = 5,
                    snoozePresets = PRESETS,
                    weather = weather,
                    onDismiss = {},
                    onSnooze = {},
                    onSnoozeAt = {},
                )
            }
        }
        settle()
    }

    /** 押す操作を通さない書き換えは、変わった知らせを流して時計を進めないと描き直されない */
    private fun settle() {
        Snapshot.sendApplyNotifications()
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
    }

    private fun bounds(matcher: SemanticsMatcher): Rect =
        compose.onNode(matcher, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun textLayout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    private fun screenPixels(): Bitmap = pixels(activity.window.decorView)

    private fun pixels(view: View): Bitmap =
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }

    /** 16x16 の印の線を読む。下向きは中央の線が両端より下、上向きは上にある */
    private fun pointsDown(bitmap: Bitmap, left: Int = 0, top: Int = 0): Boolean {
        fun lineY(columns: IntRange): Double {
            val lit = columns.flatMap { x ->
                (0 until 16).map { y -> y to Color(bitmap.getPixel(left + x, top + y)).compositeOver(Color.Black).luminance().toDouble() }
            }
            return lit.sumOf { it.first * it.second } / lit.sumOf { it.second }
        }
        val gap = lineY(7..8) - lineY(4..5)
        assertTrue("印の線が読めない: $gap", abs(gap) > 1)
        return gap > 0
    }

    /** 角 32 の丸みは、左上から斜めに 8 の点が面の外、12 の点が面の中になる */
    private fun assertCorner32(bitmap: Bitmap, left: Int, top: Int) {
        val background = RingingSlideSpec.BACKGROUND_ARGB
        assertEquals("角の外", background, bitmap.getPixel(left + 8, top + 8))
        assertNotEquals("角の中", background, bitmap.getPixel(left + 12, top + 12))
    }

    private fun contrast(a: Color, b: Color): Float {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun chip(label: String) = hasClickAction() and hasAnyDescendant(hasText(label))

    private fun overlay(): View = RingingOverlay.buildView(app, "tm:board", "定例ミーティング", 5, PRESETS).also(::layout)

    private fun layout(root: View) {
        // 窓に載せない View は端末の左右の向きを受け取れず、「選ぶ」の印の置き場が決まらないので、ここで渡す
        root.layoutDirection = app.resources.configuration.layoutDirection
        root.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(740, View.MeasureSpec.EXACTLY),
        )
        root.layout(0, 0, 360, 740)
    }

    private fun texts(v: View): List<String> =
        listOfNotNull((v as? TextView)?.text?.toString()) +
            if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else emptyList()

    @Test
    fun `鳴動画面の輪とスヌーズと停止とつまみが板の大きさ`() {
        showScreen()
        compose.onNodeWithTag(RING_DATE_TAG, useUnmergedTree = true).assertHeightIsEqualTo(36.dp)
        compose.onNodeWithTag(RING_DIAL_TAG, useUnmergedTree = true).assertWidthIsEqualTo(240.dp)
        compose.onNodeWithTag(SNOOZE_BUTTON_TAG).assertHeightIsEqualTo(64.dp)
        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).assertHeightIsEqualTo(40.dp)
        compose.onNodeWithTag(SLIDE_TRACK_TAG).assertHeightIsEqualTo(72.dp)
        compose.onNodeWithTag(SLIDE_THUMB_TAG, useUnmergedTree = true).assertWidthIsEqualTo(60.dp).assertHeightIsEqualTo(60.dp)

        val snooze = bounds(hasTestTag(SNOOZE_BUTTON_TAG))
        val choose = bounds(hasTestTag(SNOOZE_CHOOSE_TAG))
        val track = bounds(hasTestTag(SLIDE_TRACK_TAG))
        assertEquals("スヌーズと「選ぶ」の間", 10f, choose.top - snooze.bottom, 0f)
        assertEquals("「選ぶ」と停止の間", 10f, track.top - choose.bottom, 0f)
    }

    @Test
    fun `スヌーズ時間を開くと分数のボタンは高さ40で間は6`() {
        showScreen()
        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
        settle()
        val first = bounds(chip("+5分"))
        val second = bounds(chip("+10分"))
        assertEquals(40f, first.height, 0f)
        assertEquals("左右の間", 6f, second.left - first.right, 1f)
        assertEquals("「選ぶ」との間", 10f, first.top - bounds(hasTestTag(SNOOZE_CHOOSE_TAG)).bottom, 0f)
        assertEquals("停止との間", 10f, bounds(hasTestTag(SLIDE_TRACK_TAG)).top - first.bottom, 0f)
    }

    @Test
    fun `選ぶの右に板の印が出て記号の文字が無い`() {
        showScreen()
        fun icon(tag: String) = compose.onNodeWithTag(tag, useUnmergedTree = true)
        icon(SNOOZE_CHOOSE_CLOSED_ICON_TAG).assertWidthIsEqualTo(16.dp).assertHeightIsEqualTo(16.dp)
        icon(SNOOZE_CHOOSE_OPEN_ICON_TAG).assertDoesNotExist()
        assertEquals(
            "文字と印の間", 6f,
            bounds(hasTestTag(SNOOZE_CHOOSE_CLOSED_ICON_TAG)).left - bounds(hasText(CHOOSE)).right, 0f,
        )
        assertEquals(FontWeight.Medium, textLayout(CHOOSE).layoutInput.style.fontWeight)

        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
        settle()
        icon(SNOOZE_CHOOSE_OPEN_ICON_TAG).assertWidthIsEqualTo(16.dp)
        icon(SNOOZE_CHOOSE_CLOSED_ICON_TAG).assertDoesNotExist()

        assertEquals(1, compose.onAllNodesWithText(SLIDE, useUnmergedTree = true).fetchSemanticsNodes().size)
        for (mark in listOf("▾", "▴", "›")) {
            assertEquals(mark, 0, compose.onAllNodesWithText(mark, substring = true, useUnmergedTree = true).fetchSemanticsNodes().size)
        }
    }

    @Test
    fun `選ぶの印は閉じると下向き、開くと上向きに描かれる`() {
        showScreen()
        fun down(tag: String): Boolean {
            val icon = bounds(hasTestTag(tag))
            return pointsDown(screenPixels(), icon.left.toInt(), icon.top.toInt())
        }
        assertTrue("閉じた時", down(SNOOZE_CHOOSE_CLOSED_ICON_TAG))
        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
        settle()
        assertFalse("開いた時", down(SNOOZE_CHOOSE_OPEN_ICON_TAG))

        val root = overlay()
        val choose = root.findViewWithTag<TextView>(SNOOZE_CHOOSE_TAG)
        fun overlayDown() = pointsDown(choose.compoundDrawablesRelative[2].toBitmap())
        assertTrue("重ねて出す停止画面の閉じた時", overlayDown())
        choose.performClick()
        assertFalse("重ねて出す停止画面の開いた時", overlayDown())
    }

    @Test
    fun `スヌーズの角は両方の画面で32に描かれる`() {
        showScreen()
        val snooze = bounds(hasTestTag(SNOOZE_BUTTON_TAG))
        assertCorner32(screenPixels(), snooze.left.toInt(), snooze.top.toInt())

        val root = overlay()
        val view = root.findViewWithTag<View>(SNOOZE_BUTTON_TAG)
        assertCorner32(pixels(root), view.left, view.top)
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp")
    fun `幅320で文字を2倍にしても選ぶの印が残る`() {
        RuntimeEnvironment.setFontScale(2f)
        showScreen()
        val choose = bounds(hasTestTag(SNOOZE_CHOOSE_TAG))
        for (tag in listOf(SNOOZE_CHOOSE_CLOSED_ICON_TAG, SNOOZE_CHOOSE_OPEN_ICON_TAG)) {
            val icon = bounds(hasTestTag(tag))
            assertEquals("印の幅", 16f, icon.width, 0f)
            assertEquals("印の高さ", 16f, icon.height, 0f)
            assertTrue("印がはみ出す: $icon $choose", icon.right <= choose.right)
            compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
            settle()
        }
    }

    @Test
    fun `文字を2倍にしても札の文字の高さが切られない`() {
        RuntimeEnvironment.setFontScale(2f)
        showScreen(CurrentWeather(weatherCode = 1, temperature = 18.0, isDay = true))
        for (tag in listOf(RING_DATE_TAG, RINGING_WEATHER_TAG)) {
            val layout = pillLayout(tag)
            assertFalse("$tag の文字が札の高さで切れる", layout.didOverflowHeight)
        }
    }

    private fun pillLayout(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNode(hasAnyAncestor(hasTestTag(tag)) and hasText("", substring = true), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }

    /** 下地は上端がいちばん明るいので、札がどこにあっても上端の色との差より小さくならない */
    @Test
    fun `日付と天気の札の文字は、どの天気の下地でも読める明るさの差がある`() {
        showScreen()
        assertEquals("天気なしは板の色", Color(RingingSlideSpec.SUB_TEXT_ARGB), pillLayout(RING_DATE_TAG).layoutInput.style.color)

        val low = mutableListOf<String>()
        // 晴れ・曇り・霧・雨・にわか雨・雪・雷雨・知らない番号
        for (code in listOf(0, 1, 2, 3, 45, 61, 80, 71, 95, 999)) for (isDay in listOf(true, false)) {
            showScreen(CurrentWeather(weatherCode = code, temperature = 18.0, isDay = isDay))
            val face = baseGradientStops(code, isDay).map { it.second }.maxBy { it.luminance() }
                .let { Color(RingingSlideSpec.DATE_FILL_ARGB).compositeOver(it) }
            for (tag in listOf(RING_DATE_TAG, RINGING_WEATHER_TAG)) {
                val ratio = contrast(pillLayout(tag).layoutInput.style.color, face)
                if (ratio < 4.5f) low += "$tag code=$code day=$isDay: $ratio"
            }
        }
        assertEquals(emptyList<String>(), low)
    }

    @Test
    fun `選ぶの開閉が読み上げに伝わり、読み上げの操作でも開閉する`() {
        showScreen()
        fun has(key: SemanticsPropertyKey<*>) = compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).fetchSemanticsNode().config.contains(key)
        assertTrue("閉じた時は開ける", has(SemanticsActions.Expand))
        assertFalse(has(SemanticsActions.Collapse))

        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performSemanticsAction(SemanticsActions.Expand)
        settle()
        compose.onNode(chip("+5分"), useUnmergedTree = true).assertExists()
        assertTrue("開いた時は閉じられる", has(SemanticsActions.Collapse))
        assertFalse(has(SemanticsActions.Expand))

        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performSemanticsAction(SemanticsActions.Collapse)
        settle()
        compose.onNode(chip("+5分"), useUnmergedTree = true).assertDoesNotExist()
        assertTrue(has(SemanticsActions.Expand))
    }

    @Test
    fun `重ねて出す停止画面でも選ぶの開閉が読み上げに伝わり、読み上げの操作でも開閉する`() {
        val root = overlay()
        // 窓に載っていない View は読み上げの操作を受け付けない
        activity.setContentView(root)
        shadowOf(Looper.getMainLooper()).idle()
        val choose = root.findViewWithTag<TextView>(SNOOZE_CHOOSE_TAG)
        fun actions() = choose.createAccessibilityNodeInfo().actionList.map { it.id }
            .filter { it == AccessibilityNodeInfo.ACTION_EXPAND || it == AccessibilityNodeInfo.ACTION_COLLAPSE }
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_EXPAND), actions())

        assertTrue(choose.performAccessibilityAction(AccessibilityNodeInfo.ACTION_EXPAND, null))
        assertTrue(choose.isActivated)
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_COLLAPSE), actions())

        assertTrue(choose.performAccessibilityAction(AccessibilityNodeInfo.ACTION_COLLAPSE, null))
        assertFalse(choose.isActivated)
        assertEquals(listOf(AccessibilityNodeInfo.ACTION_EXPAND), actions())

        choose.performClick()
        assertEquals("押して開いた時も同じ", listOf(AccessibilityNodeInfo.ACTION_COLLAPSE), actions())
    }

    @Test
    fun `鳴動画面のスライドの文字はつまみに重ならず右の残りの中央`() {
        showScreen()
        val track = bounds(hasTestTag(SLIDE_TRACK_TAG))
        val label = bounds(hasText(SLIDE))
        val thumb = bounds(hasTestTag(SLIDE_THUMB_TAG))
        assertTrue("つまみに重なる: $label $thumb", label.left >= thumb.right)
        assertEquals("中央", (track.left + 66f + track.right) / 2f, label.center.x, 1f)
    }

    @Test
    @Config(qualifiers = "+ar-ldrtl")
    fun `RTL でもスライドの文字はつまみに重ならない`() {
        showScreen()
        val thumb = bounds(hasTestTag(SLIDE_THUMB_TAG))
        val label = bounds(hasText(SLIDE))
        assertTrue("鳴動画面: $label $thumb", label.left >= thumb.right)

        val track = overlay().findViewWithTag<ViewGroup>(SLIDE_TRACK_TAG)
        assertTrue("重ねて出す停止画面", track.getChildAt(0).left >= track.findViewWithTag<View>(SLIDE_THUMB_TAG).right)
    }

    @Test
    fun `天気の札は日付の札と同じ形で数字だけ大きい`() {
        showScreen(CurrentWeather(weatherCode = 1, temperature = 18.0, isDay = true))
        val pill = bounds(hasTestTag(RINGING_WEATHER_TAG))
        assertEquals("高さ", 36f, pill.height, 0f)
        assertEquals("左右の余白", 16f, bounds(hasText("晴れ 18°")).left - pill.left, 0f)

        val text = textLayout("晴れ 18°").layoutInput
        assertEquals("言葉", 13.sp, text.style.fontSize)
        val number = text.text.spanStyles.single()
        assertEquals("18°", text.text.text.substring(number.start, number.end))
        assertEquals("数字", 15.sp, number.item.fontSize)
        assertEquals(OutfitFontFamily, number.item.fontFamily)
    }

    @Test
    fun `重ねて出す停止画面も同じ大きさ`() {
        val root = overlay()
        fun part(tag: String) = root.findViewWithTag<View>(tag)
        assertEquals(36, part(RING_DATE_TAG).height)
        assertEquals(240, part(RING_DIAL_TAG).width)
        assertEquals(64, part(SNOOZE_BUTTON_TAG).height)
        assertEquals(32f, (part(SNOOZE_BUTTON_TAG).background as GradientDrawable).cornerRadius, 0f)
        assertEquals(72, part(SLIDE_TRACK_TAG).height)
        assertEquals(36f, (part(SLIDE_TRACK_TAG).background as GradientDrawable).cornerRadius, 0f)
        assertEquals(60, part(SLIDE_THUMB_TAG).width)
        assertEquals("スヌーズと「選ぶ」の間", 10, part(SNOOZE_CHOOSE_TAG).top - part(SNOOZE_BUTTON_TAG).bottom)
        assertEquals("「選ぶ」と停止の間", 10, part(SLIDE_TRACK_TAG).top - part(SNOOZE_CHOOSE_TAG).bottom)

        val label = (part(SLIDE_TRACK_TAG) as ViewGroup).getChildAt(0)
        assertEquals("スライドの文字の左端", RingingSlideSpec.TRACK_LABEL_START_DP, label.left)
        assertEquals("スライドの文字の右端", part(SLIDE_TRACK_TAG).width, label.right)
    }

    @Test
    fun `重ねて出す停止画面の選ぶにも印が出て記号の文字が無い`() {
        val root = overlay()
        val choose = root.findViewWithTag<TextView>(SNOOZE_CHOOSE_TAG)
        assertEquals(CHOOSE, choose.text.toString())
        val closed = choose.compoundDrawablesRelative[2]
        assertNotNull("印が無い", closed)
        assertEquals(16, closed.intrinsicWidth)
        assertEquals(6, choose.compoundDrawablePadding)
        assertFalse(choose.isActivated)

        choose.performClick()
        layout(root)
        assertTrue(choose.isActivated)
        assertNotNull(choose.compoundDrawablesRelative[2])
        assertTrue("印が変わらない", choose.compoundDrawablesRelative[2] !== closed)

        val all = texts(root)
        assertEquals(1, all.count { it == SLIDE })
        assertTrue("記号が残る: $all", all.none { t -> listOf("▾", "▴", "›").any { it in t } })
    }

    /** 画面の幅いっぱいの View だと、印が文字の隣ではなく右端に出る */
    @Test
    fun `重ねて出す停止画面の選ぶは文字と印の幅で中央に出る`() {
        val view = overlay().findViewWithTag<TextView>(SNOOZE_CHOOSE_TAG)
        assertEquals("左右の余白12と間6と印16", view.layout.getLineWidth(0) + 12 * 2 + 6 + 16, view.width.toFloat(), 1f)
        assertEquals("中央", 180f, (view.left + view.right) / 2f, 1f)
    }

    /** 英語は6つが並びきらない。文字の幅が両画面で違うと、片方だけ札の端まで詰まる */
    @Test
    @Config(qualifiers = "+en")
    fun `英語の分数のボタンの幅が両方の画面で合う`() {
        showScreen()
        compose.onNodeWithTag(SNOOZE_CHOOSE_TAG).performClick()
        settle()
        val root = overlay()
        root.findViewWithTag<View>(SNOOZE_CHOOSE_TAG).performClick()
        layout(root)
        for (label in listOf("+5 min", "+10 min", "+15 min")) {
            val found = ArrayList<View>()
            root.findViewsWithText(found, label, View.FIND_VIEWS_WITH_TEXT)
            assertEquals(label, bounds(chip(label)).width, found.single().width.toFloat(), 2f)
        }
    }
}
