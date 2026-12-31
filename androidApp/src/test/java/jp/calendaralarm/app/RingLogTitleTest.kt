package jp.calendaralarm.app

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import jp.calendaralarm.app.data.db.AuditLogEntity
import jp.calendaralarm.app.ui.RingLogHead
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 鳴動ログの題。null は「分からない」、空は「題が無い」で、既定の題を出すのは後の方だけ (#292) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ja")
class RingLogTitleTest {

    @OptIn(ExperimentalTestApi::class)
    @get:Rule
    val compose = createEmptyComposeRule(effectContext = StandardTestDispatcher())

    private fun titleOf(title: String?): String {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            Column { RingLogHead(AuditLogEntity(atMillis = 0, action = "MISS", detail = "", instanceId = "ev:k:b0", title = title)) }
        }
        compose.settle()
        return compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text))
            .fetchSemanticsNodes().last().config[SemanticsProperties.Text].joinToString("") { it.text }
    }

    @Test
    fun nullTitleStaysBlank() = assertEquals("", titleOf(null))

    @Test
    fun emptyTitleShowsTheDefault() = assertEquals("(タイトルなし)", titleOf(""))
}
