package jp.calendaralarm.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.width
import androidx.core.graphics.ColorUtils
import jp.calendaralarm.app.ui.NightSegment
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import jp.calendaralarm.app.ui.theme.HERO_RINGS
import jp.calendaralarm.app.ui.theme.HeroRing
import jp.calendaralarm.app.ui.theme.NightBanner
import jp.calendaralarm.app.ui.theme.NightIconRings
import jp.calendaralarm.app.ui.theme.NightModalSheet
import jp.calendaralarm.app.ui.theme.NightShapes
import jp.calendaralarm.app.ui.theme.OutfitFontFamily
import jp.calendaralarm.app.ui.theme.nightHeroRings
import jp.calendaralarm.app.ui.theme.nightSheetTopLine
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

/**
 * NightParts.kt の部品のうち、今ある物の形を固定する。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-mdpi")
class NightPartsTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    @Test
    fun 切り替えの高さは44で外の余白は2() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                NightSegment(listOf("一覧", "3日"), 0, {}, Modifier.fillMaxWidth().testTag("segment"))
            }
        }
        compose.waitForIdle()
        val segment = compose.onNodeWithTag("segment").getUnclippedBoundsInRoot()
        val first = compose.onNodeWithText("一覧").getUnclippedBoundsInRoot()
        val second = compose.onNodeWithText("3日").getUnclippedBoundsInRoot()
        assertEquals("高さ", 44f, segment.height.value, 0.5f)
        assertEquals("外の余白", 2f, first.left.value - segment.left.value, 0.5f)
        assertEquals("ボタンの間", 2f, second.left.value - first.right.value, 0.5f)
    }

    @Test
    fun 次のアラームの欄の輪はCSSの値で欄の中だけに描く() {
        assertEquals(
            listOf(HeroRing(65.dp, 41.dp, 73.5.dp, 1f), HeroRing(65.dp, 41.dp, 51.5.dp, 0.6f)),
            HERO_RINGS,
        )
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            Column(Modifier.fillMaxSize().background(Color.Black)) {
                Box(Modifier.size(300.dp, 80.dp).clip(NightShapes.hero).nightHeroRings(Color.White))
            }
        }
        compose.waitForIdle()
        val decor = activity.window.decorView
        val bitmap = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        val red = { x: Int, y: Int -> (bitmap.getPixel(x, y) shr 16) and 0xFF }
        // 中心は x = 300 - 65 = 235・y = 41。左の端は外の輪が 161.5、内の輪が 183.5
        assertTrue("外の輪 ${red(161, 41)}", red(161, 41) > 200)
        assertTrue("内の輪 ${red(183, 41)}", red(183, 41) in 100..200)
        assertEquals("輪の外", 0, red(150, 41))
        assertEquals("欄の下へは出ない", 0, (80 until 120).maxOf { y -> (0 until 300).maxOf { x -> red(x, y) } })
    }

    @Test
    fun 印の輪は外の丸の線が切られない81() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                NightIconRings(
                    icon = Icons.Default.Check,
                    ringColor = Color.White,
                    iconTint = Color.White,
                    modifier = Modifier.testTag("rings"),
                )
            }
        }
        compose.waitForIdle()
        // 60 の丸 + 外の余白 10.5 ずつ。外の丸 (半径 40 + 線の外側 0.5) が箱に収まる大きさ。
        // 以前は padding(10.5.dp) が px へ四捨五入されて 82 になっていた。値を出して落とす
        val b = compose.onNodeWithTag("rings").getUnclippedBoundsInRoot()
        assertEquals("印の輪の幅 (期待 81dp・実測 ${b.width.value}dp)", 81f, b.width.value, 0.01f)
        assertEquals("印の輪の高さ (期待 81dp・実測 ${b.height.value}dp)", 81f, b.height.value, 0.01f)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun 画面の半分より高い面も下まで全部出る() {
        val bottom = lastItemBottom { content -> NightModalSheet(onDismissRequest = {}, content = content) }
        assertTrue("最後の部品の下端 ${bottom}dp が画面の下端 740dp を超えた", bottom <= 740f)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun 前提_半分で止まる段があると最後の部品は画面の下へ出る() {
        // 上の試験の測り方が、直す前の形 (Material3 の既定) を見分けられる事を確かめる
        val bottom = lastItemBottom { content -> ModalBottomSheet(onDismissRequest = {}, content = content) }
        assertTrue("最後の部品の下端 ${bottom}dp が画面の下端 740dp を超えていない", bottom > 740f)
    }

    /** 半分 (370) より高い中身を出し、開く動きが終わった後の、最後の部品の下端 (dp) を返す */
    private fun lastItemBottom(sheet: @Composable (@Composable ColumnScope.() -> Unit) -> Unit): Float {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                sheet {
                    Box(Modifier.fillMaxWidth().height(420.dp))
                    Box(Modifier.fillMaxWidth().height(40.dp).testTag("last"))
                }
            }
        }
        val last = compose.onNodeWithTag("last")
        // 動きが始まるまで、面は丸ごと画面の下 (部品の上端が 740 以上) にある
        compose.waitUntil("面が開き始める", 10_000) { last.getUnclippedBoundsInRoot().bottom.value < 1_100f }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        return last.getUnclippedBoundsInRoot().bottom.value
    }

    @Test
    fun バナーのボタンは渡した時だけ出て押せる() {
        var clicks = 0
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                Column {
                    NightBanner("知らせだけ", Color.Red, Color.White)
                    NightBanner("直せる知らせ", Color.Red, Color.White, action = "直す", onAction = { clicks++ })
                }
            }
        }
        compose.waitForIdle()
        compose.onAllNodes(hasClickAction()).assertCountEquals(1)
        compose.onNodeWithText("直す").assertHeightIsAtLeast(44.dp).performClick()
        compose.waitForIdle()
        assertEquals(1, clicks)
    }

    @Test
    fun 面の上の線は上の縁だけに出る() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = true) {
                Box(Modifier.fillMaxSize().background(Color.Black)) {
                    Box(Modifier.fillMaxWidth().height(100.dp).nightSheetTopLine(Color.White))
                }
            }
        }
        compose.waitForIdle()
        val root = activity.window.decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val black = Color.Black.toArgb()
        assertNotEquals("上の縁の中央に線が無い", black, bitmap.getPixel(180, 0))
        for (y in listOf(1, 28, 50, 83, 84, 99, 100)) {
            assertEquals("中央の y=$y に線が出た", black, bitmap.getPixel(180, y))
        }
        assertEquals("角の丸みより下の左の縁に線が出た", black, bitmap.getPixel(0, 28))
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun 開いた面の線は面の上の縁にあり中を横切らない() {
        lastItemBottom { content -> NightModalSheet(onDismissRequest = {}, content = content) }
        // 面はダイアログの窓に出るので、画面の窓ではなくそちらを描く
        val root = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bitmap))
        val card = Color(0xFF12151C).toArgb()
        // つまみ (中央の 36dp) を避けた縦の1列。面の色が続く所を下から上へたどる
        val x = 90
        val bottom = compose.onNodeWithTag("last").getUnclippedBoundsInRoot().bottom.value.toInt() - 1
        val top = (bottom downTo 0).first { it == 0 || bitmap.getPixel(x, it - 1) != card }
        // 中身 460 とつまみの行 32 から、上の縁の線 1 を引いた高さだけ面の色が続く
        assertEquals("面の色が途切れずに続く高さ (dp)", 491f, (bottom - top + 1).toFloat(), 1f)
        val line = bitmap.getPixel(x, top - 1)
        assertTrue(
            "上の縁に線が無い (${Integer.toHexString(line)})",
            ColorUtils.calculateLuminance(line) > ColorUtils.calculateLuminance(card),
        )
    }

    @Test
    fun 数字の書体は太さごとに幅が違う() {
        val weights = listOf(
            FontWeight.ExtraLight, FontWeight.Light, FontWeight.Normal, FontWeight.Medium, FontWeight.SemiBold,
        )
        var widths = emptyList<Int>()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            val measurer = rememberTextMeasurer()
            widths = weights.map {
                measurer.measure("12/23", TextStyle(fontFamily = OutfitFontFamily, fontWeight = it, fontSize = 100.sp))
                    .size.width
            }
        }
        compose.waitForIdle()
        // 太さを渡さないと5つとも初めの太さ (100) で描かれ、幅が全部同じになる
        assertEquals("太さごとの幅 $widths", weights.size, widths.distinct().size)
    }
}
