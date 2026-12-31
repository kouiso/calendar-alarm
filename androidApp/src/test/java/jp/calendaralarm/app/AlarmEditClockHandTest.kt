package jp.calendaralarm.app

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.shared.model.StandaloneAlarm
import jp.calendaralarm.app.ui.AlarmEditScreen
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 既存アラームを開いた時、時計の針が保存した時刻を指す (#340) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-notnight-mdpi")
class AlarmEditClockHandTest {
    // WHY: 既定のままだと保存の続きが IO のスレッドで動き、Toast を出せない
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private val app get() = ApplicationProvider.getApplicationContext<CalendarAlarmApp>()

    private var done = false

    // WHY: 文字盤の数字は読み上げの説明 (「8 時間」など) だけを持ち、文字としては探せない
    private fun dialNumber(hour: String) = SemanticsMatcher("文字盤の $hour") { node ->
        // WHY: 上の時刻の欄も同じ説明を持つが、文字がある
        SemanticsProperties.Text !in node.config && node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            .any { Regex("$hour\\D*").matches(it) }
    }

    @Test
    fun 針は保存した時刻を指す() {
        val id = runBlocking {
            app.container.repository.upsertStandaloneAlarm(StandaloneAlarm(hour = 8, minute = 30, label = "針"))
        }
        var hand = Color.Unspecified
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = false) {
                hand = MaterialTheme.colorScheme.primary
                AlarmEditScreen(app.container.repository, app.container.settings, id, onDone = { done = true })
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithText("針").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()

        val view = activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        // WHY: 針の先の丸は直径 48。数字に重ならないよう、数字の中心から上へ 16 の所の色を見る
        fun colorAt(hour: String): Int {
            val center = compose.onNode(dialNumber(hour)).fetchSemanticsNode().boundsInRoot.center
            return bitmap.getPixel(center.x.toInt(), center.y.toInt() - 16)
        }
        assertEquals("針が 8 を指していない", hand.toArgb(), colorAt("8"))
        assertNotEquals("針が 7 を指したまま", hand.toArgb(), colorAt("7"))
        // WHY: 針だけ直って数字や保存する時刻が初めの 07:00 に戻る作りを通さない
        compose.onNodeWithText("08").assertExists()
        compose.onNodeWithText("30").assertExists()
        assertEquals(8 to 30, savedTime(id))
    }

    /** 時刻に触らずに保存し、入った時刻を返す */
    private fun savedTime(id: Long): Pair<Int, Int> {
        compose.onNodeWithText("保存").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(5_000) { done }
        val saved = runBlocking { app.container.repository.standaloneAlarmsFlow().first() }.single { it.id == id }
        return saved.hour to saved.minute
    }
}
