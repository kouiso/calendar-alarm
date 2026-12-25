package com.calendaralarm

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.performSemanticsAction

/*
 * 画面の試験は createEmptyComposeRule(effectContext = StandardTestDispatcher()) で作り、ここの道具で待つ・送る。
 * WHY: 既定の UnconfinedTestDispatcher だと、DataStore や Room の値が届いた裏のスレッドの上で collectAsState と
 * 描き直しの続きが走る。試験のスレッドと同時に動いて、状態を変えても描き直されないまま固まる事がある
 */

/** 描き直しの係を動かし始めてから、落ち着くまで待つ。WHY: waitForIdle は時計に積まれた係の始まりを数えず、進めずに帰る事がある */
internal fun ComposeTestRule.settle() {
    mainClock.advanceTimeByFrame()
    waitForIdle()
}

/** 縦の一覧を [target] が丸ごと見える所まで送る。WHY: performScrollTo は時計を進めずに繰り返し、StandardTestDispatcher では終わらない */
internal fun ComposeTestRule.scrollIntoView(target: SemanticsMatcher): SemanticsNodeInteraction {
    settle()
    repeat(MAX_SCROLLS) {
        val pane = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange))[0]
        val view = pane.fetchSemanticsNode().boundsInRoot
        val node = onAllNodes(target).fetchSemanticsNodes().firstOrNull()
        val top = node?.positionInRoot?.y
        val delta = when {
            node == null || top == null -> view.height / 2
            top + node.size.height > view.bottom + 1f -> top + node.size.height - view.bottom
            top < view.top - 1f -> top - view.top
            else -> return onNode(target)
        }
        pane.performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, delta) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }
    throw AssertionError("$MAX_SCROLLS 回送っても見えない: ${target.description}")
}

private const val MAX_SCROLLS = 20
