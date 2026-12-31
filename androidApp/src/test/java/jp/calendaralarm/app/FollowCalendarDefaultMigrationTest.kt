package jp.calendaralarm.app

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import jp.calendaralarm.app.data.FollowCalendarDefaultMigration
import jp.calendaralarm.app.data.InviteDefaultMigration
import jp.calendaralarm.app.data.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * 「カレンダーの通知どおり」(#482) を新しく入れた人だけの既定にする移行。
 * 前から使っている人の鳴り方は変えない。実際の DataStore を一時ファイルで開き直して確かめる。
 */
class FollowCalendarDefaultMigrationTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val otherKey = intPreferencesKey("alarm_volume_percent")

    private fun <T> open(
        file: File,
        migrate: Boolean,
        fresh: Boolean = true,
        block: suspend (androidx.datastore.core.DataStore<Preferences>) -> T,
    ): T {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val store = PreferenceDataStoreFactory.create(
            // 本物と同じ並び (招待の移行が先に印を書く)
            migrations = if (migrate) {
                listOf(InviteDefaultMigration { !fresh }, FollowCalendarDefaultMigration { fresh })
            } else {
                emptyList()
            },
            scope = scope,
            produceFile = { file },
        )
        return try {
            runBlocking { block(store) }
        } finally {
            runBlocking { scope.coroutineContext[Job]!!.cancelAndJoin() }
        }
    }

    private fun followOf(file: File, fresh: Boolean = true): Boolean? =
        open(file, migrate = true, fresh = fresh) { s -> s.data.first()[SettingsRepository.KEY_FOLLOW_CALENDAR] }

    @Test
    fun `新しく入れたばかりで何も保存していない人は通知どおりになる`() {
        assertEquals(true, followOf(File(tmp.root, "fresh.preferences_pb")))
    }

    @Test
    fun `前から使っている人 (何か保存済み) はそのまま`() {
        val file = File(tmp.root, "existing.preferences_pb")
        open(file, migrate = false) { s -> s.edit { it[otherKey] = 50 } }
        assertNull(followOf(file))
    }

    @Test
    fun `更新して入った人は何も保存していなくてもそのまま`() {
        assertNull(followOf(File(tmp.root, "upgrade.preferences_pb"), fresh = false))
    }

    @Test
    fun `判定は一度だけで、後で外した選択は戻さない`() {
        val file = File(tmp.root, "once.preferences_pb")
        open(file, migrate = true) { s -> s.edit { it[SettingsRepository.KEY_FOLLOW_CALENDAR] = false } }
        assertEquals(false, followOf(file))
    }
}
