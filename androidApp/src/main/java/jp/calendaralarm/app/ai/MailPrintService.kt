package jp.calendaralarm.app.ai

import android.app.NotificationChannel
import jp.calendaralarm.app.R
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.ParcelFileDescriptor
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import androidx.core.app.NotificationCompat
import jp.calendaralarm.app.MainActivity
import jp.calendaralarm.app.shared.ai.MailEventExtractor
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 「印刷→予定化」サービス (元アプリの PrintService に相当)。
 * Gmail等で「印刷」を選ぶと PDF がここへ届く。
 * PDF のテキストを OpenRouter で予定情報に変換し、確認用通知を出す。
 * ジョブそのものは印刷しない (プリンタではなく取込口として使う)。
 */
class MailPrintService : PrintService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** 実プリンタは存在しない (取込口としての利用) ので発見セッションは不要。 */
    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession? = null

    override fun onRequestCancelPrintJob(printJob: PrintJob) {
        // ユーザー側のキャンセル要求。非同期処理が走っていても即 cancel で返す
        printJob.cancel()
    }

    override fun onPrintJobQueued(printJob: PrintJob) {
        val info = printJob.info ?: return
        printJob.start()
        scope.launch {
            val tag = info.label ?: getString(R.string.mail_print_job)
            try {
                val text = extractText(printJob)
                val api = AiConfig.api()
                if (api == null) {
                    notifyExtract(getString(R.string.mail_ai_unavailable), null)
                    printJob.complete()
                    return@launch
                }
                if (text.isNullOrBlank()) {
                    notifyExtract(getString(R.string.mail_no_text, tag), null)
                    printJob.complete()
                    return@launch
                }
                val nowIso = SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US,
                ).format(Date())
                val ev = MailEventExtractor(api)
                    .extract(text, nowIso, TimeZone.currentSystemDefault())
                if (ev == null) {
                    notifyExtract(getString(R.string.mail_no_event, tag), null)
                } else {
                    notifyExtract(getString(R.string.mail_add_event, ev.title), json.encodeToString(ev))
                }
                printJob.complete()
            } catch (e: Exception) {
                notifyExtract(getString(R.string.mail_failed, tag, e.message ?: getString(R.string.mail_failed_unknown)), null)
                printJob.fail("extraction failed")
            }
        }
    }

    /** PDF をテキスト化 (PDFBox)。本文が取れなければ null。 */
    private fun extractText(printJob: PrintJob): String? {
        val pfd: ParcelFileDescriptor = printJob.document.data ?: return null
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { input ->
            runCatching {
                PDDocument.load(input).use { doc ->
                    PDFTextStripper().getText(doc)
                }
            }.getOrNull()
        }
    }

    private fun notifyExtract(text: String, eventJson: String?) {
        // 通知権限が無いと結果がどこにも届かないので、抽出結果は必ずファイルに退避。
        // MainActivity.onResume で拾われる
        if (eventJson != null) stashPending(this, eventJson)
        val mgr = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.mail_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (eventJson != null) putExtra(MainActivity.EXTRA_EXTRACTED_EVENT, eventJson)
        }
        val pi = PendingIntent.getActivity(
            this, (System.currentTimeMillis() % Int.MAX_VALUE).toInt(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        mgr.notify(
            (System.currentTimeMillis() % Int.MAX_VALUE).toInt(),
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_dialog_email)
                .setContentTitle(getString(R.string.mail_channel))
                .setContentText(text)
                .setContentIntent(pi)
                .setAutoCancel(true)
                .build(),
        )
    }

    companion object {
        private const val CHANNEL_ID = "mail_extract_v1"
        private const val PENDING_FILE = "mail_extract_pending.json"

        /** 抽出結果の退避 (通知に届かない経路の保険)。 */
        fun stashPending(context: Context, json: String) {
            runCatching {
                context.filesDir.resolve(PENDING_FILE).writeText(json)
            }
        }

        /** 退避された抽出結果を1回だけ取り出す。 */
        fun consumePending(context: Context): String? = runCatching {
            val f = context.filesDir.resolve(PENDING_FILE)
            if (!f.exists()) return null
            f.readText().also { f.delete() }
        }.getOrNull()
    }
}
