package jp.calendaralarm.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import jp.calendaralarm.app.shared.model.AlarmState
import jp.calendaralarm.app.data.db.EventOverrideEntity
import jp.calendaralarm.app.shared.model.EventAction
import jp.calendaralarm.app.shared.model.EventOverride
import jp.calendaralarm.app.ui.EventSwitchSnackbarEffect
import jp.calendaralarm.app.ui.ManualSyncSnackbarEffect
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import java.time.Duration
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSystemClock

/** 予定の行のスイッチは、保存と再同期を待たずに切り替わる (#222) */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ja-w360dp-h740dp-xhdpi")
class AgendaSwitchOptimisticTest : MainScaffoldTestBase() {
    private fun row() = compose.onNode(isToggleable())

    private fun showRow(dark: Boolean = false) {
        gate.complete(Unit)
        show(dark)
        // WHY: 先に予約を作っておかないと、「予約が消えた」が何もしなくても成り立つ
        runBlocking { repository.resync("seed") }
        waitFor(isToggleable())
        row().assertIsOn()
        assertEquals("押す前の予約", 1, pending())
    }

    private fun pending() = runBlocking {
        db.scheduledInstances().all().count { it.state == AlarmState.PENDING.name && it.id.startsWith("ev:") }
    }

    private fun savedAction() = runBlocking { db.eventOverrides().all().singleOrNull()?.action }

    private val notBooked = "変更は保存しましたが、アラームに反映できていません。"

    @Test
    fun `行のスイッチは保存が終わる前に切り替わる`() {
        showRow()
        val hold = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = { hold.await() }
        row().performClick()
        // NOTE: 押した値は画面の外を通って戻るので、描き直しまで回す。hold を開けるまで保存は終わらない
        waitFor(isToggleable() and isOff())
        row().assertIsNotEnabled()
        hold.complete(Unit)
        waitFor(isToggleable() and isEnabled())
        row().assertIsOff()
        assertEquals("切った予定の予約", 0, pending())
        repository.afterResyncReadForTest = null
        row().performClick()
        waitFor(isToggleable() and isOn())
        waitFor(isToggleable() and isEnabled())
        row().assertIsOn()
        assertEquals("入れ直した予定の予約", 1, pending())
    }

    @Test
    fun `押してすぐタブを替えても、保存と予約が最後まで済む`() {
        showRow()
        val hold = CompletableDeferred<Unit>()
        val reached = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = {
            reached.complete(Unit)
            hold.await()
        }
        row().performClick()
        compose.waitUntil(5_000) { reached.isCompleted }
        compose.onNodeWithText("タイマー").performClick()
        // NOTE: 予定の画面が片付くまで回す。片付く前に門を開けると、画面と一緒に切れる作りを見逃す
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals("予定の画面が残っている", 0, count(isToggleable()))
        hold.complete(Unit)
        compose.waitUntil(5_000) { pending() == 0 }
        assertEquals(EventAction.MUTE.name, savedAction())
        compose.onNodeWithText("予定").performClick()
        waitFor(isToggleable() and isEnabled())
        row().assertIsOff()
    }

    @Test
    fun `途中でタブを替えて戻っても、押した後の値のまま待つ`() {
        showRow()
        val hold = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = { hold.await() }
        row().performClick()
        compose.onNodeWithText("タイマー").performClick()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        compose.onNodeWithText("予定").performClick()
        waitFor(isToggleable())
        row().assertIsOff().assertIsNotEnabled()
        hold.complete(Unit)
        waitFor(isToggleable() and isEnabled())
        row().assertIsOff()
    }

    @Test
    fun `保存できなかった時は、画面も DB も予約も元のままで知らせる`() {
        showRow()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE INSERT ON event_overrides BEGIN SELECT RAISE(ABORT, 'disk is full'); END",
        )
        row().performClick()
        waitFor(hasText("変更できませんでした。もう一度押してください。"))
        waitFor(isToggleable() and isEnabled())
        row().assertIsOn()
        assertNull(savedAction())
        assertEquals(1, pending())
    }

    @Test
    fun `保存は済んで予約だけ直せなかった時は、保存した値を見せて、もう一度で予約が追いつく`() {
        showRow()
        repository.afterResyncReadForTest = { error("database is down") }
        row().performClick()
        waitFor(hasText(notBooked))
        waitFor(isToggleable() and isEnabled())
        row().assertIsOff()
        assertEquals(EventAction.MUTE.name, savedAction())
        assertEquals("予約はまだ残っている", 1, pending())
        repository.afterResyncReadForTest = null
        compose.onNodeWithText("もう一度").performClick()
        compose.waitUntil(5_000) { pending() == 0 }
        row().assertIsOff()
    }

    @Test
    fun `カレンダーを読めず一覧を読み直せない間も、保存した値のまま見せる`() {
        showRow()
        MeetingProvider.broken = true
        row().performClick()
        waitFor(hasText(notBooked))
        waitFor(isToggleable() and isEnabled())
        row().assertIsOff()
        assertEquals(EventAction.MUTE.name, savedAction())
    }

    @Test
    fun `鳴らすに変えた予定の予約を断られた時は、反映できていないと知らせる`() {
        showRow()
        row().performClick()
        compose.waitUntil(5_000) { pending() == 0 }
        waitFor(isToggleable() and isEnabled() and isOff())
        refuseAlarms = true
        row().performClick()
        waitFor(hasText(notBooked))
        row().assertIsOn()
        assertEquals(0, pending())
    }

    /** 行を押して詳細を開き、[choice] を選ぶ */
    private fun choose(choice: String) {
        openDetail()
        compose.onNodeWithText(choice).performSemanticsAction(SemanticsActions.OnClick)
    }

    @Test
    fun `詳細で鳴らさないを選んですぐ画面を閉じても、保存と予約が最後まで済む`() {
        showRow()
        val hold = CompletableDeferred<Unit>()
        val reached = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = {
            reached.complete(Unit)
            hold.await()
        }
        choose("鳴らさない")
        compose.waitUntil(5_000) { reached.isCompleted }
        reopen()
        hold.complete(Unit)
        compose.waitUntil(5_000) { pending() == 0 }
        assertEquals(EventAction.MUTE.name, savedAction())
        waitFor(isToggleable() and isEnabled() and isOff())
    }

    @Test
    fun `詳細で選んだ値を保存できて予約だけ直せない時は、落ちずに知らせて保存した値を見せる`() {
        showRow()
        repository.afterResyncReadForTest = { error("database is down") }
        choose("鳴らさない")
        waitFor(hasText(notBooked))
        waitFor(isToggleable() and isEnabled())
        row().assertIsOff()
        assertEquals(EventAction.MUTE.name, savedAction())
        assertEquals(1, pending())
    }

    @Test
    fun `詳細で既定に戻すを保存できない時は、画面も DB も予約も元のままで知らせる`() {
        showRow()
        choose("鳴らさない")
        waitFor(isToggleable() and isEnabled() and isOff())
        compose.waitUntil(5_000) { pending() == 0 }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE DELETE ON event_overrides BEGIN SELECT RAISE(ABORT, 'disk is full'); END",
        )
        choose("既定に戻す")
        waitFor(hasText("変更できませんでした。もう一度押してください。"))
        waitFor(isToggleable() and isEnabled())
        row().assertIsOff()
        assertEquals(EventAction.MUTE.name, savedAction())
        assertEquals(0, pending())
    }

    /** 最初の再同期を止めたまま [first] を選び、一覧を読み直す前に詳細を開き直して [checkAndPick] を行う */
    private fun chooseTwice(first: String, checkAndPick: () -> Unit) {
        val hold = CompletableDeferred<Unit>()
        val reached = CompletableDeferred<Unit>()
        repository.afterResyncReadForTest = {
            reached.complete(Unit)
            hold.await()
        }
        choose(first)
        compose.waitUntil(5_000) { reached.isCompleted }
        compose.waitUntil(5_000) { count(hasText("鳴らさない")) == 0 }
        checkAndPick()
        hold.complete(Unit)
        waitFor(isToggleable() and isEnabled())
    }

    private fun openDetail() {
        // NOTE: 次のアラームの欄にも同じ題があるので、後に描かれる行の方を押す
        val titles = compose.onAllNodesWithText("会議")
        titles[titles.fetchSemanticsNodes().size - 1].performClick()
        waitFor(hasText("鳴らさない"))
    }

    @Test
    fun `30分前を選んで開き直し通知のみを選んでも、30分前が残る`() {
        showRow()
        chooseTwice("30分前") {
            openDetail()
            compose.onNodeWithText("30分前").assertIsSelected()
            compose.onNodeWithText("通知のみ").performClick()
        }
        val saved = runBlocking { db.eventOverrides().all().single() }
        assertEquals(EventAction.NOTIFY.name to 30, saved.action to saved.minutesBefore)
    }

    @Test
    fun `鳴らさないを選んで開き直しても、鳴らさないのまま見える`() {
        showRow()
        chooseTwice("鳴らさない") {
            openDetail()
            compose.onNodeWithText("鳴らさない").assertIsSelected()
            assertEquals("鳴らさない予定に何分前は出さない", 0, count(hasText("10分前")))
            compose.onNodeWithText("鳴らさない").performClick()
        }
        assertEquals(EventAction.MUTE.name, savedAction())
        assertEquals(0, pending())
    }

    @Test
    fun `追加の時刻を続けて選ぶと、両方残る`() {
        showRow()
        chooseTwice("+30分前") {
            openDetail()
            // NOTE: 横に送る列の先にあるので、位置を決めて押さずに直に押す
            compose.onNodeWithText("+1時間前").performSemanticsAction(SemanticsActions.OnClick)
        }
        assertEquals("30,60", runBlocking { db.eventOverrides().all().single().extraOffsetsCsv })
    }

    @Test
    fun `既定に戻すを選んで開き直すと、既定の値が見える`() {
        showRow()
        choose("鳴らさない")
        waitFor(isToggleable() and isEnabled() and isOff())
        chooseTwice("既定に戻す") {
            openDetail()
            compose.onNodeWithText("鳴らさない").assertIsNotSelected()
            compose.onNodeWithText("30分前").performClick()
        }
        val saved = runBlocking { db.eventOverrides().all().single() }
        assertEquals(null to 30, saved.action to saved.minutesBefore)
        row().assertIsOn()
    }

    @Test
    fun `反映できない知らせは、出ている途中で回転しても出し直し、開き直しただけなら出さない`() {
        showRow()
        repository.afterResyncReadForTest = { error("database is down") }
        row().performClick()
        waitFor(hasText(notBooked))
        reopen(rotated = true)
        waitFor(hasText(notBooked))
        reopen()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals(0, count(hasText(notBooked)))
    }

    @Test
    fun `前の知らせの後に出た知らせは、出た時から数えて回転で出し直す`() {
        showRow()
        MeetingProvider.broken = true
        compose.onNode(hasContentDescription(activity.getString(R.string.sync_now))).performClick()
        val unreadable = hasText("カレンダーを読めませんでした。前の予約はそのままです。")
        waitFor(unreadable)
        row().performClick()
        compose.waitUntil(5_000) { repository.eventSwitchNotices.value.isNotEmpty() }
        compose.waitForIdle()
        assertEquals("前の知らせが出ている間は待つ", 0, count(hasText(notBooked)))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
        waitFor(hasText(notBooked))
        reopen(rotated = true)
        waitFor(hasText(notBooked))
    }

    @Test
    fun `並んで待っている間に回転しても、知らせは失われない`() {
        showRow()
        MeetingProvider.broken = true
        compose.onNode(hasContentDescription(activity.getString(R.string.sync_now))).performClick()
        waitFor(hasText("カレンダーを読めませんでした。前の予約はそのままです。"))
        row().performClick()
        compose.waitUntil(5_000) { repository.eventSwitchNotices.value.isNotEmpty() }
        compose.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
        reopen(rotated = true)
        waitFor(hasText(notBooked))
    }

    private val unreadable = hasText("カレンダーを読めませんでした。前の予約はそのままです。")

    /** 取り込み直しの結果が出ていて、「反映できていません」が順番を待っている所まで進める */
    private fun queueNotBooked() {
        showRow()
        MeetingProvider.broken = true
        compose.onNode(hasContentDescription(activity.getString(R.string.sync_now))).performClick()
        waitFor(unreadable)
        row().performClick()
        compose.waitUntil(5_000) { repository.eventSwitchNotices.value.isNotEmpty() }
        compose.waitForIdle()
        assertEquals("前の知らせが出ている間は待つ", 0, count(hasText(notBooked)))
    }

    @Test
    fun `待っている知らせは、別の予定を保存できなかった知らせで消えず、順に出る`() {
        queueNotBooked()
        failToSaveOther()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
        waitFor(hasText(notBooked))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
        waitFor(hasText(activity.getString(R.string.agenda_switch_failed)))
    }

    @Test
    fun `出ている知らせは、別の予定を保存できなくても、時間が来るまで残る`() {
        queueNotBooked()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
        waitFor(hasText(notBooked))
        failToSaveOther()
        repeat(5) { compose.settle() }
        assertEquals(1, count(hasText(notBooked)))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
        waitFor(hasText(activity.getString(R.string.agenda_switch_failed)))
    }

    /** 別の予定の変更を保存できず、その知らせが列に並んだ所まで進める */
    private fun failToSaveOther() {
        MeetingProvider.broken = false
        val other = runBlocking { repository.upcomingEvents().first() }.let { it.copy(event = it.event.copy(id = "999")) }
        MeetingProvider.broken = true
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER refuse BEFORE INSERT ON event_overrides BEGIN SELECT RAISE(ABORT, 'disk is full'); END",
        )
        repository.requestEventOverride(other, EventOverride(minutesBefore = 30))
        compose.waitUntil(5_000) { repository.eventSwitchNotices.value.size == 2 }
    }

    @Test
    fun `並んで待っている間に画面を閉じても、開き直した時に知らせる`() {
        queueNotBooked()
        reopen()
        waitFor(hasText(notBooked))
        assertEquals("出し終えた結果は出し直さない", 0, count(unreadable))
        reopen()
        compose.mainClock.advanceTimeBy(2_000)
        compose.waitForIdle()
        assertEquals("1回だけ", 0, count(hasText(notBooked)))
    }

    @Test
    fun `画面を見ていない間に順番が来た知らせは、開き直した時に出す`() {
        queueNotBooked()
        goHome()
        compose.mainClock.advanceTimeBy(15_000)
        compose.waitForIdle()
        reopen()
        waitFor(hasText(notBooked))
    }

    /** ホームにいる間に、並んだ知らせが2つとも出て消えるだけの時間を過ぎさせてから、同じ画面へ戻る */
    private fun stayHomeAndComeBack() {
        goHome()
        repeat(3) {
            compose.mainClock.advanceTimeBy(11_000)
            ShadowSystemClock.advanceBy(Duration.ofSeconds(11))
            compose.settle()
        }
        comeBack()
    }

    @Test
    fun `ホームにいる間に時間が切れた知らせは、同じ画面へ戻った時に出す`() {
        queueNotBooked()
        stayHomeAndComeBack()
        waitFor(hasText(notBooked))
        assertEquals("もう見せた結果は出し直さない", 0, count(unreadable))
        stayHomeAndComeBack()
        repeat(5) { compose.settle() }
        assertEquals("1回だけ", 0, count(hasText(notBooked)))
    }

    @Test
    fun `ホームにいる間に時間が切れた取り込み直しの結果も、同じ画面へ戻った時に出す`() {
        queueUnreadable()
        stayHomeAndComeBack()
        waitFor(unreadable)
        assertEquals("もう見せた知らせは出し直さない", 0, count(hasText(notBooked)))
    }

    /** 「反映できていません」が出ていて、取り込み直しの結果が順番を待っている所まで進める */
    private fun queueUnreadable() {
        showRow()
        MeetingProvider.broken = true
        row().performClick()
        waitFor(hasText(notBooked))
        compose.onNode(hasContentDescription(activity.getString(R.string.sync_now))).performClick()
        compose.waitUntil(5_000) {
            compose.settle()
            repository.manualSync.value.finishedAtMillis != null
        }
        // NOTE: 結果が画面へ届いて、順番待ちに並ぶまで回す
        repeat(3) { compose.settle() }
        assertEquals("前の知らせが出ている間は待つ", 0, count(unreadable))
    }

    @Test
    fun `取り込み直しの結果も、待っている間に閉じたら開き直した時に知らせる`() {
        queueUnreadable()
        reopen()
        waitFor(unreadable)
        assertEquals("出し終えた知らせは出し直さない", 0, count(hasText(notBooked)))
    }

    @Test
    fun `画面が2つ並んでいても、1つの結果は片方だけに出す`() {
        showRow()
        repository.afterResyncReadForTest = { error("database is down") }
        activity.setContent {
            CalendarAlarmTheme(darkTheme = false) {
                Column {
                    repeat(2) {
                        val host = remember { SnackbarHostState() }
                        EventSwitchSnackbarEffect(repository, host, onFixPermission = {})
                        ManualSyncSnackbarEffect(repository, host, onFixPermission = {})
                        SnackbarHost(host)
                    }
                }
            }
        }
        repository.requestEventSwitch(runBlocking { repository.upcomingEvents().single() }, on = false)
        waitFor(hasText(notBooked))
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(1, count(hasText(notBooked)))
        compose.mainClock.advanceTimeBy(15_000)
        compose.waitForIdle()
        repository.requestManualSync()
        val failed = hasText("取り込み直せませんでした。もう一度押してください。")
        waitFor(failed)
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(1, count(failed))
    }

    /** すべてミュート中に [chosen] を選んだ直後の行の値が、読み直した後の値と同じで [on] になる */
    private fun assertMutedRow(default: EventAction, saved: EventAction?, chosen: EventOverride, on: Boolean) {
        runBlocking {
            settings.setDefaultStartAction(default)
            settings.setMuteAll(true)
            val key = repository.upcomingEvents().single().event.instanceKey
            db.eventOverrides().upsert(EventOverrideEntity(key, saved?.name, null))
        }
        val item = runBlocking { repository.upcomingEvents().single() }
        repository.requestEventOverride(item, chosen)
        assertEquals("$default/$saved/$chosen", on, repository.eventSwitches.value.rows.values.single().on)
        compose.waitUntil(5_000) {
            compose.settle()
            repository.eventSwitches.value.rows.isEmpty()
        }
        assertEquals("読み直した後", on, !runBlocking { repository.upcomingEvents().single() }.muted)
    }

    @Test
    fun `すべてミュート中に詳細で選んだ直後も、鳴るかは読み直した後と同じに見せる`() {
        showRow()
        val minutes = EventOverride(minutesBefore = 30)
        assertMutedRow(EventAction.NOTIFY, EventAction.ALARM, minutes, on = false)
        assertMutedRow(EventAction.NOTIFY, null, minutes, on = true)
        assertMutedRow(EventAction.ALARM, EventAction.NOTIFY, minutes, on = true)
        assertMutedRow(EventAction.ALARM, null, minutes, on = false)
        assertMutedRow(EventAction.ALARM, null, EventOverride(action = EventAction.NOTIFY), on = true)
        assertMutedRow(EventAction.ALARM, EventAction.NOTIFY, EventOverride(action = EventAction.MUTE), on = false)
    }

    @Test
    fun `カレンダーの許可が外れていた時は、反映できていないと知らせて許可の画面へ行ける`() {
        showRow()
        permission = false
        row().performClick()
        waitFor(hasText(notBooked))
        assertEquals(EventAction.MUTE.name, savedAction())
        assertEquals("もう一度では直らない", 0, count(hasText("もう一度")))
        // NOTE: 許可の足りない帯にも同じ「直す」があるので、知らせの中の物 (後に描かれる方) を押す
        val fixes = compose.onAllNodesWithText("直す")
        fixes[fixes.fetchSemanticsNodes().size - 1].performClick()
        waitFor(hasText("権限"))
    }

    /** BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shotNotBooked(tag: String, dark: Boolean = false) {
        showRow(dark)
        repository.afterResyncReadForTest = { error("database is down") }
        row().performClick()
        waitFor(hasText(activity.getString(R.string.agenda_switch_not_booked)))
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        BoardShot.save(activity, "agenda-$tag-switch-not-booked-${if (dark) "dark" else "light"}")
    }

    @Test
    fun `証跡 反映できない 日本語 明`() = shotNotBooked("ja")

    @Test
    fun `証跡 反映できない 日本語 暗`() = shotNotBooked("ja", dark = true)

    @Test
    // NOTE: 200% では帯が高く、予定の行まで描かれるよう画面を高くする
    @Config(qualifiers = "en-w360dp-h1400dp-xhdpi", fontScale = 2f)
    fun `証跡 反映できない 英語の200パーセント`() = shotNotBooked("en-large-text")

    /** BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shotReopened(dark: Boolean) {
        showRow(dark)
        chooseTwice("30分前") {
            openDetail()
            compose.mainClock.advanceTimeBy(1_000)
            compose.waitForIdle()
            // NOTE: 詳細は別の窓に出るので、画面の側を撮っても写らない
            val sheet = checkNotNull(ShadowDialog.getLatestDialog()?.window?.decorView)
            BoardShot.saveView(sheet, "agenda-ja-detail-reopened-${if (dark) "dark" else "light"}")
        }
    }

    @Test
    fun `証跡 保存中に開き直した詳細 明`() = shotReopened(dark = false)

    @Test
    fun `証跡 保存中に開き直した詳細 暗`() = shotReopened(dark = true)

    /** BOARD_SHOT_DIR がある時だけ PNG を書き出す */
    private fun shot(tag: String, dark: Boolean = false) {
        showRow(dark)
        repository.afterResyncReadForTest = { awaitCancellation() }
        row().performClick()
        waitFor(isToggleable() and isOff())
        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        BoardShot.save(activity, "agenda-$tag-switch-pressed-${if (dark) "dark" else "light"}")
    }

    @Test
    fun `証跡 日本語 明`() = shot("ja")

    @Test
    fun `証跡 日本語 暗`() = shot("ja", dark = true)

    @Test
    @Config(qualifiers = "en-w360dp-h740dp-xhdpi")
    fun `証跡 英語 明`() = shot("en")
}
