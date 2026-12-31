package jp.calendaralarm.app

import android.content.Context
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performSemanticsAction
import androidx.room.Room
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import jp.calendaralarm.app.data.db.AppDatabase

/*
 * 画面の試験は createEmptyComposeRule(effectContext = StandardTestDispatcher()) で作り、ここの道具で待つ・送る。
 * WHY: 既定の UnconfinedTestDispatcher だと、DataStore や Room の値が届いた裏のスレッドの上で collectAsState と
 * 描き直しの続きが走る。試験のスレッドと同時に動いて、状態を変えても描き直されないまま固まる事がある。
 * settle() は、DataStore や Room の値が届くのを待たない。値が届いてから出る物は、先に waitUntil で待つ
 */

/** 描き直しの係を動かし始めてから、落ち着くまで待つ。WHY: waitForIdle は時計に積まれた係の始まりを数えず、進めずに帰る事がある */
internal fun ComposeTestRule.settle() {
    mainClock.advanceTimeByFrame()
    waitForIdle()
}

/**
 * 縦の一覧を [target] が丸ごと見える所まで送る。[target] は1つに決まる物を渡す。
 * WHY: performScrollTo は時計を進めずに繰り返し、StandardTestDispatcher では終わらない
 */
internal fun ComposeTestRule.scrollIntoView(target: SemanticsMatcher): SemanticsNodeInteraction {
    settle()
    var down = true
    repeat(MAX_SCROLLS + 1) { scrolled ->
        val found = onAllNodes(target).fetchSemanticsNodes()
        // WHY: 1つ目を黙って選ぶと、別の部品を測ったまま試験が通る
        if (found.size > 1) throw AssertionError("当てはまる物が2つ以上ある: ${target.description}")
        val node = found.firstOrNull()
        val pane = if (node == null) onAllNodes(VERTICAL_SCROLL)[0] else onAllNodes(VERTICAL_SCROLL and hasAnyDescendant(target)).onLast()
        val paneNode = pane.fetchSemanticsNode()
        val view = paneNode.boundsInRoot
        val top = node?.positionInRoot?.y
        val delta = when {
            node == null || top == null -> {
                // WHY: まだ作られていない行は上か下か分からない。端まで送ったら向きを返す
                val range = paneNode.config[SemanticsProperties.VerticalScrollAxisRange]
                if (range.value() >= range.maxValue()) down = false else if (range.value() <= 0f) down = true
                if (down) view.height / 2 else -view.height / 2
            }
            top + node.size.height > view.bottom + 1f -> top + node.size.height - view.bottom
            top < view.top - 1f -> top - view.top
            else -> return onNode(target)
        }
        // WHY: 最後に送った後も、見えたかは確かめる
        if (scrolled == MAX_SCROLLS) return@repeat
        pane.performSemanticsAction(SemanticsActions.ScrollBy) { scrollBy -> scrollBy(0f, delta) }
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }
    throw AssertionError("$MAX_SCROLLS 回送っても見えない: ${target.description}")
}

/**
 * 画面の試験で使う、メモリの中の DB。画面を閉じ、アプリの scope も止めてから [close] する。
 * WHY: 画面が集めている Flow の読み取りは、画面を閉じても Room のスレッドで最後まで走る。
 * その途中で DB を閉じると読み取りが落ちて、関係の無い試験が失敗する
 */
internal class ScreenTestDb(context: Context) {
    // NOTE: 本数は、渡さない時に Room が使うプールと同じ
    private val readers = Executors.newFixedThreadPool(4)
    val db: AppDatabase = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).setQueryExecutor(readers).build()

    /** 走っている読み書きが終わるのを待ってから閉じる */
    fun close() {
        readers.shutdown()
        check(readers.awaitTermination(30, TimeUnit.SECONDS)) { "DB の読み書きが終わらない" }
        db.close()
    }
}

private val VERTICAL_SCROLL = SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
private const val MAX_SCROLLS = 20
