package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import jp.calendaralarm.app.ui.RING_TIME_LINE_TAG
import jp.calendaralarm.app.ui.RingTimeSection
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** 「鳴らす時刻」の3枚のカード (#207) の証跡。BOARD_SHOT_DIR がある時だけ PNG を書き出す */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h960dp-xhdpi")
class RingTimeSectionShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun shot(
        name: String,
        dark: Boolean,
        minutes: Int = 10,
        follow: Boolean = true,
        extras: List<Int> = emptyList(),
        calendarOnly: Boolean = false,
        startSilenced: Boolean = false,
    ) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(Modifier.padding(16.dp)) {
                        RingTimeSection(
                            followCalendar = follow,
                            minutesBefore = minutes,
                            extraOffsets = extras,
                            onFollowCalendarChange = {},
                            onMinutesBeforeChange = {},
                            onRemoveExtra = {},
                            onAddExtra = {},
                            calendarOnly = calendarOnly,
                            startSilenced = startSilenced,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(RING_TIME_LINE_TAG).assertIsDisplayed()
        BoardShot.save(controller.get(), "$name-${if (dark) "dark" else "light"}")
        // WHY: 次の1枚で根が2つにならないよう、描き終えた Activity は壊す
        controller.pause().stop().destroy()
    }

    private fun shotAll(tag: String) {
        for (dark in listOf(true, false)) {
            shot("ring-default-$tag", dark)
            shot("ring-at-start-off-$tag", dark, minutes = 0, follow = false)
            shot("ring-extra-$tag", dark, extras = listOf(20, 1440, 2880))
            shot("ring-calendar-only-$tag", dark, calendarOnly = true)
            shot("ring-start-silenced-$tag", dark, startSilenced = true)
        }
    }

    @Test
    fun `日本語`() = shotAll("ja")

    @Test
    @Config(qualifiers = "en-w360dp-h1040dp-xhdpi")
    fun `英語`() = shotAll("en")

    @Test
    @Config(qualifiers = "en-w360dp-h2000dp-xhdpi", fontScale = 2f)
    fun `英語の200パーセント`() = shotAll("en-large-text")
}
