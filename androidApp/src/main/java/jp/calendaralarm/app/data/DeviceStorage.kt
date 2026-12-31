package jp.calendaralarm.app.data

import android.content.Context
import android.util.Log
import androidx.core.os.UserManagerCompat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference
import java.security.DigestInputStream
import java.security.MessageDigest

/**
 * 最初のロック解除の前でも読める置き場 (端末保護領域) の入口 (#236)。
 * 予約の DB は 1 つだけで、通常の領域から 1 回だけここへ移す (#266)。
 */
object DeviceStorage {
    const val DB_NAME = "calendar-alarm.db"

    /**
     * 移行済みの印。中身は写した元のファイルの [fingerprints]。
     * バックアップに入らない場所に置くので、復元された端末は必ず未移行から始まる
     */
    internal const val READY_MARKER = "storage-de-v1"

    private const val TAG = "DeviceStorage"

    /** 移した後に、#266 を含まない版が通常の領域へ作った DB の退避先 (通常の領域の noBackupFilesDir の下) */
    private const val KEPT_DIR = "old-database"
    private const val KEPT_MAX = 3

    // WHY: 本体を先頭に置く。消すのが途中で終わっても、本体だけが古い中身で残る形を作らない
    private val DB_FILE_SUFFIXES = listOf("", "-wal", "-shm", "-journal")

    /**
     * 移せずに通常の領域の DB を使っている起動の Application。
     * WHY: 開いている DB を同じ起動の中で移すと、写した後の書き込みを元のファイルごと消してしまう
     */
    private var stayedOnOldStorage: WeakReference<Context>? = null

    /** 端末保護領域の Context。引数は Application でも他の Context でもよい */
    fun deviceContext(context: Context): Context = context.createDeviceProtectedStorageContext()

    fun isUserUnlocked(context: Context): Boolean = UserManagerCompat.isUserUnlocked(context)

    /** DB が端末保護領域にあり、ロック中でも開ける (移行済みの印がある) */
    fun isReady(context: Context): Boolean = marker(context).isFile

    /**
     * DB を開く Context を返す。移行済みなら端末保護領域。
     * 未移行でロック解除済みなら、この場で写して端末保護領域を返す。写しに失敗したら通常の領域を返す。
     * 未移行でロック中なら IllegalStateException (呼ぶ前に [isReady] を確かめる決まり)
     */
    @Synchronized
    fun databaseContext(context: Context): Context {
        // WHY: 端末保護領域の Context をそのまま使うと、写す元と行き先が同じになり DB を消してしまう
        val app = context.applicationContext ?: context
        val device = deviceContext(app)
        val oldDir = databaseDir(app)
        val unlocked = isUserUnlocked(app)
        // WHY: この版が読むのは端末保護領域の id だけ。DB を移せない起動や、前の起動が移し残した時も拾えるよう毎回見る。
        // 通知だけの予定が鳴動に回った行は、id を失うと FIRED から見分けられず鳴らし直せない
        if (unlocked) {
            runCatching { WaitingRingStore.mergeInto(device, from = app) }
                .onFailure { Log.w(TAG, "could not move the waiting rings", it) }
        }
        if (isReady(app)) {
            if (unlocked) clearOldDatabase(app, oldDir)
            return device
        }
        check(unlocked) { "database is not migrated and the user is locked" }
        if (stayedOnOldStorage?.get() === app) return app

        val deviceDir = databaseDir(device)
        val hadOldDatabase = File(oldDir, DB_NAME).exists()
        // WHY: 読めない時は空の印にする。次の起動では移行の残りと見なさず、消さずに退避する側に倒れる
        val copied = runCatching { fingerprints(oldDir) }.getOrDefault(emptyList())
        if (!copyDatabase(oldDir, deviceDir, DB_NAME)) return stayOnOldStorage(app)
        if (!placeMarker(marker(app), copied)) {
            // WHY: 元が無い時に行き先を消すと、バックアップから戻った DB を失う
            if (!hadOldDatabase) return device
            deleteDatabaseFiles(deviceDir, DB_NAME)
            return stayOnOldStorage(app)
        }
        deleteOldDatabase(oldDir)
        return device
    }

    /**
     * [srcDir] の [name]・-wal・-shm・-journal のうち在る物を [dstDir] へ写し、長さが元と同じ事を確かめる。元は消さない。
     * 元の本体が無ければ何もせず true。失敗したら、この呼び出しで写したファイルを消して false。[copy] は試験用の差込口
     */
    internal fun copyDatabase(
        srcDir: File,
        dstDir: File,
        name: String,
        copy: (File, File) -> Unit = ::copyDurably,
    ): Boolean {
        // WHY: 本体の無い WAL だけの残りを「元」と数えると、行き先の DB を消して空の DB で始めてしまう
        if (!File(srcDir, name).exists()) return true
        return try {
            if (!deleteDatabaseFiles(dstDir, name)) throw IOException("cannot clear $dstDir")
            if (!dstDir.isDirectory && !dstDir.mkdirs()) throw IOException("cannot create $dstDir")
            DB_FILE_SUFFIXES.map { name + it }.filter { File(srcDir, it).exists() }.forEach { file ->
                val src = File(srcDir, file)
                val dst = File(dstDir, file)
                copy(src, dst)
                if (dst.length() != src.length()) throw IOException("size mismatch: $file")
            }
            true
        } catch (e: IOException) {
            Log.w(TAG, "could not copy the database", e)
            deleteDatabaseFiles(dstDir, name)
            false
        }
    }

    /** [dir] の [name]・-wal・-shm・-journal を消す。1 つも残らなければ true。[delete] は試験用の差込口 */
    internal fun deleteDatabaseFiles(dir: File, name: String, delete: (File) -> Unit = { it.delete() }): Boolean =
        DB_FILE_SUFFIXES.map { File(dir, name + it) }.onEach(delete).none { it.exists() }

    /**
     * 復元の完了の時に呼ぶ。通常の領域に DB があれば (古い版のバックアップ)、移行済みの印を消す。
     * 消さないと、次の起動が戻った DB を移行の残りとして捨てる
     */
    fun onRestoreFinished(context: Context) {
        val app = context.applicationContext ?: context
        if (!File(databaseDir(app), DB_NAME).exists()) return
        val marker = marker(app)
        if (!marker.delete() && marker.exists()) Log.w(TAG, "could not clear ${marker.path}")
    }

    private fun marker(context: Context) = File(deviceContext(context).noBackupFilesDir, READY_MARKER)

    private fun databaseDir(context: Context): File = checkNotNull(context.getDatabasePath(DB_NAME).parentFile)

    private fun stayOnOldStorage(app: Context): Context {
        Log.w(TAG, "keep using the old database location until the next start")
        stayedOnOldStorage = WeakReference(app)
        return app
    }

    /** [dir] の DB のファイルごとの「名前 中身の SHA-256」 */
    private fun fingerprints(dir: File): List<String> =
        DB_FILE_SUFFIXES.map { File(dir, DB_NAME + it) }.filter { it.exists() }.map { "${it.name} ${sha256(it)}" }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        DigestInputStream(file.inputStream(), digest).use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (input.read(buffer) >= 0) Unit
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * 移行済みの端末で、通常の領域に残った DB を片付ける。写した時から変わっていない物は移行の残りなので消す。
     * それ以外は、移した後に #266 を含まない版が書いた物なので、消さずに退避する。
     * WHY: 更新時刻で比べると、端末の時計が戻っている間に書かれた DB を移行の残りと取り違えて消す
     * WHY: 写し戻さないのは、その版が作った空に近い DB で、移した本物を上書きしうるため
     */
    private fun clearOldDatabase(app: Context, oldDir: File) {
        val isLeftover = !File(oldDir, DB_NAME).exists() ||
            runCatching { marker(app).readLines().containsAll(fingerprints(oldDir)) }.getOrDefault(false)
        if (!isLeftover && !keepAside(oldDir, File(app.noBackupFilesDir, KEPT_DIR))) {
            Log.w(TAG, "could not keep the newer old database aside, leaving it in place")
            return
        }
        deleteOldDatabase(oldDir)
    }

    /** [oldDir] の DB を [keptDir] の下の新しい番号へ写す。古い番号から消し、[KEPT_MAX] 個まで残す */
    private fun keepAside(oldDir: File, keptDir: File): Boolean {
        // WHY: 写し終えてから番号を付ける。途中で落ちた写しかけを、退避した物として数えない
        val copying = File(keptDir, "copying")
        copying.deleteRecursively()
        if (!copyDatabase(oldDir, copying, DB_NAME)) return false
        val kept = keptDir.list().orEmpty().mapNotNull { it.toIntOrNull() }.sorted()
        val number = (kept.lastOrNull() ?: 0) + 1
        if (!copying.renameTo(File(keptDir, "$number"))) return false
        Log.w(TAG, "kept a database written after the move as $KEPT_DIR/$number")
        (kept + number).dropLast(KEPT_MAX).forEach {
            Log.w(TAG, "dropping the oldest kept database $KEPT_DIR/$it")
            File(keptDir, "$it").deleteRecursively()
        }
        return true
    }

    private fun deleteOldDatabase(dir: File) {
        if (!deleteDatabaseFiles(dir, DB_NAME)) Log.w(TAG, "could not delete the old database files")
    }

    private fun copyDurably(src: File, dst: File) {
        src.inputStream().use { input ->
            FileOutputStream(dst).use { output ->
                input.copyTo(output)
                // WHY: 元を消した後に電源が落ちても写しが残るよう、端末に書き終えるのを待つ
                output.fd.sync()
            }
        }
    }

    /** [copied] を書いた印を置く。置けたか、置き損ねた印を消せずに残った時 true。[write] は試験用の差込口 */
    internal fun placeMarker(
        marker: File,
        copied: List<String> = emptyList(),
        write: (File) -> Unit = { file ->
            FileOutputStream(file).use {
                it.write(copied.joinToString("\n").toByteArray())
                it.fd.sync()
            }
        },
    ): Boolean =
        try {
            marker.parentFile?.mkdirs()
            write(marker)
            true
        } catch (e: IOException) {
            Log.w(TAG, "could not place the migration marker", e)
            marker.delete()
            // WHY: 印だけ残ったまま通常の領域を使うと、次の起動がその DB を移行の残りとして捨てる
            marker.isFile
        }
}
