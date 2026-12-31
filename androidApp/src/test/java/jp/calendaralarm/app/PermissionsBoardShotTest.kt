package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import jp.calendaralarm.app.ui.AppPermission
import jp.calendaralarm.app.ui.PermissionsScreen
import jp.calendaralarm.app.ui.permRowTag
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

/**
 * #348: 板 d68/perm.dc.html の列1〜3 (何も無い・一部・全部) をダークとライトで描く。
 * BOARD_SHOT_DIR がある時だけ PNG を書き出す (perm-col1-dark.png 〜 perm-col3-light.png)。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-mdpi")
class PermissionsBoardShotTest {
    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun shot(name: String, dark: Boolean, state: Map<AppPermission, Boolean>) {
        RuntimeEnvironment.setQualifiers(if (dark) "+night" else "+notnight")
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent {
            CalendarAlarmTheme(darkTheme = dark) {
                // 背景はアプリでは MainActivity が敷く。画面だけ描くと、板と比べる絵の背景が白く抜ける
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    PermissionsScreen(onBack = {}, probe = { state })
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(permRowTag(AppPermission.CALENDAR)).assertExists()
        BoardShot.save(activity, "$name-${if (dark) "dark" else "light"}")
        // 次の1枚で根が2つにならないよう、描き終えた Activity は壊す
        controller.pause().stop().destroy()
    }

    @Test
    fun 列1から列3() {
        val none = AppPermission.entries.associateWith { false }
        val some = AppPermission.entries.associateWith { it == AppPermission.CALENDAR || it == AppPermission.NOTIFY }
        val allOn = AppPermission.entries.associateWith { true }
        for (dark in listOf(true, false)) {
            shot("perm-col1", dark, none)
            shot("perm-col2", dark, some)
            shot("perm-col3", dark, allOn)
        }
    }
}
