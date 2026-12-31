package jp.calendaralarm.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.os.UserManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import jp.calendaralarm.app.data.DeviceStorage
import jp.calendaralarm.app.data.WaitingRingStore
import jp.calendaralarm.app.data.db.AppDatabase
import jp.calendaralarm.app.data.db.EventOverrideEntity
import jp.calendaralarm.app.data.db.StandaloneAlarmEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.Collections
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread

/** DB を端末保護領域へ移す時に、利用者のアラームと予定の指定を失わない (#266) */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeviceStorageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val app: CalendarAlarmApp = ApplicationProvider.getApplicationContext()

    /**
     * 1 回の起動の代わり。置き場は [root] の下なので、アプリ本体が開いている DB に触らない。
     * 同じ [root] で作り直すと「次の起動」になる
     */
    private class Launch(
        private val base: Context,
        private val root: File,
        private val area: String = "ce",
        private val brokenPrefs: Boolean = false,
    ) : ContextWrapper(base) {
        private val dir = File(root, area)
        override fun getApplicationContext(): Context = this
        override fun createDeviceProtectedStorageContext(): Context =
            if (area == "de") this else object : ContextWrapper(Launch(base, root, "de", brokenPrefs)) {
                // NOTE: 本物も、端末保護領域の Context の applicationContext は通常の領域を指す
                override fun getApplicationContext(): Context = this@Launch
            }
        override fun getDatabasePath(name: String) = File(dir, "databases/$name")
        override fun getNoBackupFilesDir() = File(dir, "no_backup").apply { mkdirs() }
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            if (brokenPrefs) throw IllegalStateException("cannot open $name")
            return base.getSharedPreferences("$area-$name", mode)
        }
        override fun deleteSharedPreferences(name: String) = base.deleteSharedPreferences("$area-$name")
    }

    private fun launch() = Launch(app, tmp.root)
    private val ceDb get() = File(tmp.root, "ce/databases/$NAME")
    private val deDb get() = File(tmp.root, "de/databases/$NAME")
    private val marker get() = File(tmp.root, "de/no_backup/${DeviceStorage.READY_MARKER}")
    private fun side(db: File, suffix: String) = File(db.path + suffix)

    private fun setUnlocked(unlocked: Boolean) =
        shadowOf(app.getSystemService(UserManager::class.java)).setUserUnlocked(unlocked)

    @After
    fun tearDown() = setUnlocked(true)

    private fun write(db: File, vararg values: String) {
        db.parentFile!!.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(db, null).use { d ->
            d.execSQL("CREATE TABLE IF NOT EXISTS t (v TEXT)")
            values.forEach { d.execSQL("INSERT INTO t VALUES (?)", arrayOf(it)) }
        }
    }

    private fun read(db: File): List<String> =
        SQLiteDatabase.openDatabase(db.path, null, SQLiteDatabase.OPEN_READWRITE).use { d ->
            d.rawQuery("SELECT v FROM t ORDER BY rowid", null).use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
        }

    /** 書いた行がまだ WAL にしか無い DB を [db] に置く (アプリが落ちた・止められた直後の形) */
    private fun writeWithPendingWal(db: File, vararg values: String) {
        val live = File(tmp.newFolder(), NAME)
        SQLiteDatabase.openOrCreateDatabase(live, null).use { d ->
            d.enableWriteAheadLogging()
            d.execSQL("CREATE TABLE t (v TEXT)")
            d.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null).use { it.moveToFirst() }
            values.forEach { d.execSQL("INSERT INTO t VALUES (?)", arrayOf(it)) }
            db.parentFile!!.mkdirs()
            live.copyTo(db, overwrite = true)
            side(live, "-wal").copyTo(side(db, "-wal"), overwrite = true)
            side(live, "-shm").copyTo(side(db, "-shm"), overwrite = true)
        }
        assertTrue("前提: 行は WAL にある", side(db, "-wal").length() > 0)
    }

    private fun assertOpensDevice(context: Context) = assertEquals(deDb, context.getDatabasePath(NAME))
    private fun assertOpensOld(context: Context) = assertEquals(ceDb, context.getDatabasePath(NAME))
    private fun assertNoOldFiles() = assertEquals(emptyList<String>(), filesOf(ceDb))
    private fun filesOf(db: File) =
        db.parentFile!!.list().orEmpty().filter { it.startsWith(NAME) }.sorted()

    // ---------- 設計のテスト表 ----------

    @Test
    fun `アプリの DB は端末保護領域に開く`() {
        val device = DeviceStorage.deviceContext(app)
        val path = app.container.db.openHelper.writableDatabase.path
        assertEquals(device.getDatabasePath(DeviceStorage.DB_NAME).path, path)
        assertNotEquals("通常の領域とは別の場所", app.getDatabasePath(DeviceStorage.DB_NAME).path, path)
        assertTrue(File(device.noBackupFilesDir, "storage-de-v1").exists())
    }

    @Test
    fun `DB を写すと行が残り、元は消さない`() {
        val a = tmp.newFolder()
        val b = File(tmp.root, "b")
        write(File(a, "copy-test.db"), "x")
        assertTrue(DeviceStorage.copyDatabase(a, b, "copy-test.db"))
        assertEquals(listOf("x"), read(File(b, "copy-test.db")))
        assertTrue(File(a, "copy-test.db").exists())
    }

    @Test
    fun `deleteDatabaseFiles は本体と WAL を消す`() {
        val a = tmp.newFolder()
        listOf("", "-wal", "-shm", "-journal").forEach { File(a, "copy-test.db$it").writeText("x") }
        File(a, "other.db").writeText("x")
        assertTrue(DeviceStorage.deleteDatabaseFiles(a, "copy-test.db"))
        assertEquals(listOf("other.db"), a.list()!!.toList())
    }

    @Test
    fun `写せない時は false を返し、元を残し、写しかけを残さない`() {
        val a = tmp.newFolder()
        write(File(a, "copy-test.db"), "x")
        assertFalse(DeviceStorage.copyDatabase(a, File(tmp.newFile(), "databases"), "copy-test.db"))
        assertEquals(listOf("x"), read(File(a, "copy-test.db")))

        // 本体を写した後の WAL で失敗する形。フォルダは中身を読めない
        val b = File(tmp.root, "b")
        File(a, "copy-test.db-wal").mkdirs()
        assertFalse(DeviceStorage.copyDatabase(a, b, "copy-test.db"))
        assertEquals(emptyList<String>(), b.list().orEmpty().toList())
        assertTrue(File(a, "copy-test.db").exists())
    }

    @Test
    fun `元が無ければ何もせず true`() {
        val b = File(tmp.root, "b")
        assertTrue(DeviceStorage.copyDatabase(tmp.newFolder(), b, "copy-test.db"))
        assertFalse(b.exists())
    }

    @Test
    fun `未移行でロック中は isReady が false で、databaseContext は例外`() {
        write(ceDb, "x")
        setUnlocked(false)
        val locked = launch()
        assertFalse(DeviceStorage.isReady(locked))
        assertThrows(IllegalStateException::class.java) { DeviceStorage.databaseContext(locked) }
        assertEquals(listOf("x"), read(ceDb))

        // 同じプロセスのまま解除されたら、次の呼び出しで移る
        setUnlocked(true)
        assertOpensDevice(DeviceStorage.databaseContext(locked))
        assertEquals(listOf("x"), read(deDb))
    }

    @Test
    fun `写した長さが元と違えば失敗にし、写しかけを残さない`() {
        val a = tmp.newFolder()
        val b = File(tmp.root, "b")
        write(File(a, "copy-test.db"), "x")
        assertFalse(
            DeviceStorage.copyDatabase(a, b, "copy-test.db") { src, dst ->
                dst.writeBytes(src.readBytes().dropLast(1).toByteArray())
            },
        )
        assertEquals(emptyList<String>(), b.list()!!.toList())
        assertEquals(listOf("x"), read(File(a, "copy-test.db")))
    }

    // WHY: WAL を先に消して途中で落ちると、最後の書き込みを欠いた本体が「元」として残る
    @Test
    fun `DB のファイルは本体から消す`() {
        val a = tmp.newFolder()
        val deleted = mutableListOf<String>()
        assertFalse("消えていなければ false", File(a, "copy-test.db").run {
            writeText("x")
            DeviceStorage.deleteDatabaseFiles(a, name) { deleted += it.name }
        })
        assertEquals("copy-test.db", deleted.first())
        assertEquals(4, deleted.size)
    }

    @Test
    fun `置き損ねた印が消せずに残ったら、置けた扱いにする`() {
        fun failingWrite(file: File) {
            file.writeText("")
            throw IOException("sync failed")
        }
        val removable = File(tmp.newFolder(), "marker")
        assertFalse(DeviceStorage.placeMarker(removable, write = ::failingWrite))
        assertFalse(removable.exists())

        val stuck = object : File(tmp.newFolder(), "marker") {
            override fun delete() = false
        }
        assertTrue(DeviceStorage.placeMarker(stuck, write = ::failingWrite))
    }

    // ---------- 更新の後の最初の起動 ----------

    @Test
    fun `更新の後の最初の起動で、アラームと予定の指定が残る`() = runBlocking {
        val old = Room.databaseBuilder(launch(), AppDatabase::class.java, NAME).build()
        val alarm = StandaloneAlarmEntity(
            enabled = true, hour = 6, minute = 30, daysMask = 0, label = "wake",
            soundUri = null, snoozeMinutes = 5, exceptionsCsv = "",
        )
        old.standaloneAlarms().upsert(alarm)
        old.eventOverrides().upsert(EventOverrideEntity(instanceKey = "1:2000", action = null, minutesBefore = 30))
        old.close()

        val context = DeviceStorage.databaseContext(launch())
        assertOpensDevice(context)
        val moved = Room.databaseBuilder(context, AppDatabase::class.java, NAME).build()
        assertEquals(listOf("wake"), moved.standaloneAlarms().all().map { it.label })
        assertEquals(listOf<Int?>(30), moved.eventOverrides().all().map { it.minutesBefore })
        moved.close()
        assertNoOldFiles()
        assertTrue(marker.isFile)
    }

    @Test
    fun `WAL にしか無い行も移る`() {
        writeWithPendingWal(ceDb, "x", "y")
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x", "y"), read(deDb))
        assertNoOldFiles()
    }

    @Test
    fun `新しく入れた端末は端末保護領域から始まる`() {
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertTrue(DeviceStorage.isReady(launch()))
        assertFalse("空の DB を先に作らない", deDb.exists())
    }

    @Test
    fun `端末保護領域の Context を渡しても、元の DB を移す`() {
        write(ceDb, "x")
        assertOpensDevice(DeviceStorage.databaseContext(DeviceStorage.deviceContext(launch())))
        assertEquals(listOf("x"), read(deDb))
    }

    // ---------- 途中で落ちた後 ----------

    @Test
    fun `写しの途中で落ちたら、次の起動で写し直す`() {
        write(ceDb, "x")
        deDb.parentFile!!.mkdirs()
        deDb.writeBytes(ceDb.readBytes().copyOf(100))
        // 前の写しかけの WAL が残ると、写し直した本体に混ざる
        side(deDb, "-wal").writeText("stale")
        side(deDb, "-journal").writeText("stale")
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf(NAME), filesOf(deDb))
        assertEquals(listOf("x"), read(deDb))
        assertNoOldFiles()
    }

    @Test
    fun `写し済みで印が無ければ、元から写し直す`() {
        write(ceDb, "x", "newer")
        write(deDb, "x")
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x", "newer"), read(deDb))
        assertNoOldFiles()
    }

    @Test
    fun `印があり元が残っていれば、写し直さずに元を消す`() {
        writeWithPendingWal(ceDb, "x")
        val leftovers = listOf(ceDb, side(ceDb, "-wal")).map { it to it.readBytes() }
        DeviceStorage.databaseContext(launch())
        write(deDb, "newer")
        // 消し損ねた元は、写した時の中身のまま残る
        leftovers.forEach { (file, bytes) -> file.writeBytes(bytes) }
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x", "newer"), read(deDb))
        assertNoOldFiles()
        assertFalse("移行の残りは退避しない", kept.exists())
    }

    @Test
    fun `印があればロック中でも開け、元の残りには触らない`() {
        DeviceStorage.databaseContext(launch())
        write(deDb, "x")
        write(ceDb, "old")
        setUnlocked(false)
        assertTrue(DeviceStorage.isReady(launch()))
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertTrue(ceDb.exists())
    }

    @Test
    fun `元の本体だけ消えて WAL が残っていても、移した DB を消さない`() {
        write(deDb, "x")
        ceDb.parentFile!!.mkdirs()
        side(ceDb, "-wal").writeText("orphan")
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x"), read(deDb))
        assertNoOldFiles()
    }

    // ---------- 移した後に、この変更を含まない版が動いた ----------

    private val kept get() = File(tmp.root, "ce/no_backup/old-database")
    private fun keptRows() =
        kept.listFiles().orEmpty().sortedBy { it.name.toInt() }.map { read(File(it, NAME)) }

    private fun beforeMarker(vararg files: File) =
        files.forEach { assertTrue(it.setLastModified(marker.lastModified() - 60_000)) }

    private fun afterMarker(vararg files: File) =
        files.forEach { assertTrue(it.setLastModified(marker.lastModified() + 60_000)) }

    private fun migrateWithRow(value: String) {
        write(ceDb, value)
        DeviceStorage.databaseContext(launch())
    }

    @Test
    fun `移した後に古い版が作った DB は消さずに退避し、移した DB を使う`() {
        migrateWithRow("x")
        write(ceDb, "by old version")
        afterMarker(ceDb)
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x"), read(deDb))
        assertEquals(listOf(listOf("by old version")), keptRows())
        assertNoOldFiles()
    }

    @Test
    fun `端末の時計が戻っている間に古い版が作った DB も消さずに退避する`() {
        migrateWithRow("x")
        write(ceDb, "by old version")
        beforeMarker(ceDb)
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x"), read(deDb))
        assertEquals(listOf(listOf("by old version")), keptRows())
        assertNoOldFiles()
    }

    @Test
    fun `長さと更新時刻が元と同じでも、中身が違う DB は退避する`() {
        write(ceDb, "x")
        val (length, modifiedAt) = ceDb.length() to ceDb.lastModified()
        DeviceStorage.databaseContext(launch())
        write(ceDb, "y")
        assertTrue(ceDb.setLastModified(modifiedAt))
        assertEquals("前提: 長さが同じ", length, ceDb.length())
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x"), read(deDb))
        assertEquals(listOf(listOf("y")), keptRows())
    }

    @Test
    fun `本体が移行の残りのままでも、WAL だけ変わっていれば退避する`() {
        writeWithPendingWal(ceDb, "x")
        val unchanged = listOf(ceDb, side(ceDb, "-shm")).map { it to it.readBytes() }
        DeviceStorage.databaseContext(launch())
        writeWithPendingWal(ceDb, "by old version")
        unchanged.forEach { (file, bytes) -> file.writeBytes(bytes) }
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x"), read(deDb))
        assertTrue(File(kept, "1/$NAME-wal").length() > 0)
        assertNoOldFiles()
    }

    @Test
    fun `残った DB を読めない時は消さず、読めるようになった起動で退避する`() {
        migrateWithRow("x")
        write(ceDb, "by old version")
        side(ceDb, "-wal").mkdirs()
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertTrue(ceDb.exists())
        assertEquals(listOf("x"), read(deDb))

        side(ceDb, "-wal").delete()
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf(listOf("by old version")), keptRows())
        assertNoOldFiles()
    }

    @Test
    fun `元を読めない時は落ちずに元の DB を使い続ける`() {
        write(ceDb, "x")
        side(ceDb, "-wal").mkdirs()
        assertOpensOld(DeviceStorage.databaseContext(launch()))
        assertFalse(DeviceStorage.isReady(launch()))
        assertTrue(ceDb.exists())
    }

    @Test
    fun `印が空なら、残った DB を消さずに退避する`() {
        write(ceDb, "x")
        val main = ceDb.readBytes()
        DeviceStorage.databaseContext(launch())
        ceDb.writeBytes(main)
        marker.writeText("")
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x"), read(deDb))
        assertEquals(listOf(listOf("x")), keptRows())
    }

    @Test
    fun `古い版の書き込みが WAL にしか無くても、本体とまとめて退避する`() {
        migrateWithRow("x")
        writeWithPendingWal(ceDb, "by old version")
        beforeMarker(ceDb)
        afterMarker(side(ceDb, "-wal"))
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf(listOf("by old version")), keptRows())
        assertNoOldFiles()
    }

    @Test
    fun `退避した DB は次の退避で上書きせず、新しい 3 つまで残す`() {
        migrateWithRow("x")
        for (i in 1..12) {
            write(ceDb, "v$i")
            afterMarker(ceDb)
            DeviceStorage.databaseContext(launch())
            // 退避の無い起動では何も変わらない
            DeviceStorage.databaseContext(launch())
            assertEquals((maxOf(1, i - 2)..i).map { listOf("v$it") }, keptRows())
        }
        assertEquals(listOf("x"), read(deDb))
    }

    @Test
    fun `退避できない時は消さず、次の起動でやり直す`() {
        migrateWithRow("x")
        write(ceDb, "by old version")
        afterMarker(ceDb)
        kept.parentFile!!.mkdirs()
        kept.writeText("not a directory")
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("by old version"), read(ceDb))

        kept.delete()
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf(listOf("by old version")), keptRows())
        assertNoOldFiles()
    }

    @Test
    fun `退避の途中で落ちた残りがあっても、退避をやり直す`() {
        migrateWithRow("x")
        write(ceDb, "by old version")
        afterMarker(ceDb)
        File(kept, "copying").mkdirs()
        File(kept, "copying/$NAME").writeText("partial")
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf(listOf("by old version")), keptRows())
        assertNoOldFiles()
    }

    // ---------- 失敗した起動 ----------

    @Test
    fun `写しに失敗した起動は元の DB を使い続け、次の起動で移す`() {
        write(ceDb, "x")
        val blocker = deDb.parentFile!!.apply { parentFile!!.mkdirs() }
        blocker.writeText("not a directory")
        val failed = launch()
        assertOpensOld(DeviceStorage.databaseContext(failed))
        assertFalse(DeviceStorage.isReady(failed))

        // 途中で写せるようになっても、開いている DB を同じ起動の中で動かさない
        blocker.delete()
        write(ceDb, "after")
        assertOpensOld(DeviceStorage.databaseContext(failed))
        assertEquals(listOf("x", "after"), read(ceDb))

        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x", "after"), read(deDb))
        assertNoOldFiles()
    }

    @Test
    fun `印を置けない起動は写しを消して元の DB を使い、次の起動で移す`() {
        write(ceDb, "x")
        File(marker, "blocker").mkdirs()
        assertOpensOld(DeviceStorage.databaseContext(launch()))
        assertEquals(emptyList<String>(), filesOf(deDb))
        assertEquals(listOf("x"), read(ceDb))

        marker.deleteRecursively()
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("x"), read(deDb))
    }

    @Test
    fun `元が無く印を置けない時は、端末保護領域の DB を消さずに使う`() {
        write(deDb, "restored")
        File(marker, "blocker").mkdirs()
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("restored"), read(deDb))
    }

    // ---------- 復元 ----------

    @Test
    fun `この版のバックアップから戻った DB はそのまま使う`() {
        write(deDb, "restored")
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("restored"), read(deDb))
        assertTrue(marker.isFile)
    }

    @Test
    fun `古い版のバックアップが戻ったら、次の起動で戻った DB を使う`() {
        DeviceStorage.databaseContext(launch())
        write(deDb, "before restore")
        write(ceDb, "restored")
        DeviceStorage.onRestoreFinished(launch())
        assertFalse(DeviceStorage.isReady(launch()))
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(listOf("restored"), read(deDb))
        assertNoOldFiles()
    }

    @Test
    fun `通常の領域に DB が無い復元では印を残す`() {
        DeviceStorage.databaseContext(launch())
        DeviceStorage.onRestoreFinished(launch())
        assertTrue(DeviceStorage.isReady(launch()))
    }

    // ---------- 二重の呼び出し ----------

    @Test
    fun `同時に何度呼ばれても 1 回だけ移り、移した後の書き込みを失わない`() {
        write(ceDb, "x")
        val context = launch()
        val start = CountDownLatch(1)
        val opened = Collections.synchronizedList(mutableListOf<File>())
        val threads = List(8) {
            thread {
                start.await()
                val path = DeviceStorage.databaseContext(context).getDatabasePath(NAME)
                synchronized(opened) { write(path, "t$it") }
                opened += path
            }
        }
        start.countDown()
        threads.forEach { it.join() }
        assertEquals(List(8) { deDb }, opened.toList())
        assertEquals(setOf("x") + List(8) { "t$it" }, read(deDb).toSet())
        assertNoOldFiles()
    }

    // WHY: databaseContext の排他は同じプロセスの中でしか効かない。別プロセスの部品を足すなら、移し方から見直す
    @Test
    fun `アプリの部品は 1 つのプロセスで動く`() {
        assertFalse(File("src/main/AndroidManifest.xml").readText().contains("android:process"))
    }

    // ---------- 鳴らし直しを待つ id ----------

    @Test
    fun `鳴らし直しを待つ id も端末保護領域へ移る`() {
        val device = DeviceStorage.deviceContext(app)
        File(device.noBackupFilesDir, DeviceStorage.READY_MARKER).delete()
        app.getSharedPreferences("waiting_rings", Context.MODE_PRIVATE).edit().putStringSet("ids", setOf("a")).commit()

        DeviceStorage.databaseContext(app)

        assertEquals(setOf("a"), WaitingRingStore(app).all())
        assertEquals(setOf("a"), device.getSharedPreferences("waiting_rings", Context.MODE_PRIVATE).getStringSet("ids", null))
        assertFalse(File(app.dataDir, "shared_prefs/waiting_rings.xml").exists())
    }

    private fun ids(context: Context) =
        context.getSharedPreferences("waiting_rings", Context.MODE_PRIVATE).getStringSet("ids", emptySet())!!.toSet()

    private fun putIds(context: Context, vararg values: String) =
        assertTrue(
            context.getSharedPreferences("waiting_rings", Context.MODE_PRIVATE).edit()
                .putStringSet("ids", values.toSet()).commit(),
        )

    @Test
    fun `写しに失敗した起動の間に増えた id と、前からの id の両方が残る`() {
        write(ceDb, "x")
        putIds(launch(), "before")
        val blocker = deDb.parentFile!!.apply { parentFile!!.mkdirs() }
        blocker.writeText("not a directory")
        val failed = launch()
        assertOpensOld(DeviceStorage.databaseContext(failed))
        val store = WaitingRingStore(failed)
        assertEquals("失敗した起動でも、前からの id を鳴らし直せる", setOf("before"), store.all())
        store.add("during")

        blocker.delete()
        assertOpensDevice(DeviceStorage.databaseContext(launch()))
        assertEquals(setOf("before", "during"), WaitingRingStore(launch()).all())
        assertEquals(emptySet<String>(), ids(launch()))
    }

    @Test
    fun `移せずに残った id は、今ある id を消さずに足す`() {
        write(ceDb, "x")
        putIds(launch(), "old")
        putIds(DeviceStorage.deviceContext(launch()), "new")
        DeviceStorage.databaseContext(launch())
        assertEquals(setOf("old", "new"), WaitingRingStore(launch()).all())
    }

    @Test
    fun `印を置いた直後に落ちて残った id は、次のロック解除済みの起動で拾う`() {
        DeviceStorage.databaseContext(launch())
        putIds(launch(), "left")
        setUnlocked(false)
        DeviceStorage.databaseContext(launch())
        assertEquals("ロック中は通常の領域を見ない", setOf("left"), ids(launch()))
        setUnlocked(true)
        DeviceStorage.databaseContext(launch())
        assertEquals(setOf("left"), WaitingRingStore(launch()).all())
        assertEquals(emptySet<String>(), ids(launch()))
    }

    @Test
    fun `待ち行列を移せなくても、DB は移って起動が続く`() {
        write(ceDb, "x")
        assertOpensDevice(DeviceStorage.databaseContext(Launch(app, tmp.root, brokenPrefs = true)))
        assertEquals(listOf("x"), read(deDb))
        assertNoOldFiles()
        // 移行済みの起動でも同じ
        assertOpensDevice(DeviceStorage.databaseContext(Launch(app, tmp.root, brokenPrefs = true)))
    }

    private companion object {
        const val NAME = DeviceStorage.DB_NAME
    }
}
