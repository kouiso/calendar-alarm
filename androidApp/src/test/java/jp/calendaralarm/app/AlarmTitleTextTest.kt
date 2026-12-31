package jp.calendaralarm.app

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.db.ScheduledInstanceEntity
import jp.calendaralarm.app.engine.MissedNotifier
import jp.calendaralarm.app.engine.StopConfirmNotice
import jp.calendaralarm.app.engine.StopConfirmNotifier
import jp.calendaralarm.app.engine.alarmTitle
import jp.calendaralarm.app.shared.model.AlarmInstance
import jp.calendaralarm.app.shared.model.AlarmKind
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 題の無い鳴動に、種類の既定の題を端末の言語で出すこと (#292) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AlarmTitleTextTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val res = context.resources

    private fun titles() = listOf(
        alarmTitle(res, "", AlarmKind.EVENT),
        alarmTitle(res, " ", AlarmKind.STANDALONE),
        alarmTitle(res, null, AlarmKind.TIMER),
        alarmTitle(res, "会議", AlarmKind.EVENT),
    )

    private fun shown(): Notification =
        shadowOf(context.getSystemService(NotificationManager::class.java)).allNotifications.single()

    @Test
    @Config(qualifiers = "ja")
    fun japaneseTitles() = assertEquals(listOf("(タイトルなし)", "アラーム", "タイマー", "会議"), titles())

    @Test
    @Config(qualifiers = "en")
    fun englishTitles() = assertEquals(listOf("(No title)", "Alarm", "Timer", "会議"), titles())

    @Test
    @Config(qualifiers = "ja")
    fun rowWithUnknownKindFallsBackToAlarm() {
        val row = ScheduledInstanceEntity.of(AlarmInstance("tm:1", 0, "", AlarmKind.TIMER))
        assertEquals("タイマー", alarmTitle(res, row))
        assertEquals("アラーム", alarmTitle(res, row.copy(kind = "UNKNOWN")))
    }

    @Test
    @Config(qualifiers = "ja")
    fun missedNotificationGetsTheResolvedTitle() {
        val instance = AlarmInstance("sa:3:2026-11-16", 0, "", AlarmKind.STANDALONE)
        MissedNotifier.post(context, alarmTitle(res, instance), instance.id)
        assertEquals("「アラーム」を鳴らせませんでした", shown().extras.getCharSequence(Notification.EXTRA_TEXT).toString())
    }

    @Test
    @Config(qualifiers = "en")
    fun stopConfirmNotificationGetsTheResolvedTitle() {
        StopConfirmNotifier.post(context, StopConfirmNotice("ev:k:b0", "", System.currentTimeMillis() + 600_000, 0, 1))
        assertEquals("(No title)", shown().extras.getCharSequence(Notification.EXTRA_TITLE).toString())
    }
}
