package jp.calendaralarm.app.engine

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import jp.calendaralarm.app.CalendarAlarmApp
import jp.calendaralarm.app.R
import jp.calendaralarm.app.shared.logic.DefaultTitle
import jp.calendaralarm.app.ui.theme.CalendarAlarmTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch

/**
 * 止めた後の確認の画面 (#483)。予定名と開始までの残りを大きく出し、「確認した」で鳴り直しを取り消す。
 * 確認せずに閉じても鳴り直しは残る (それがこの画面の目的)。ロック画面の上にも出す
 */
class StopConfirmActivity : ComponentActivity() {

    private val app get() = application as CalendarAlarmApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLockscreenFlags()
        val rootId = intent.getStringExtra(EXTRA_ROOT_ID)
        if (rootId == null) {
            finish()
            return
        }
        lifecycleScope.launch {
            // もう確認を待っていない (確認済み・鳴り直しが鳴った・上限) なら出さない
            val notice = app.container.repository.pendingStopConfirmNotice(rootId)
            if (notice == null) finish() else show(rootId, notice)
        }
    }

    private fun show(rootId: String, notice: StopConfirmNotice) {
        setContent {
            val settings by app.container.settings.flow.collectAsState(initial = null)
            // 鳴動画面と同じく常時ダーク (半睡状態で眩しくしないため)
            CalendarAlarmTheme(themeId = settings?.themeId ?: "default", darkTheme = true) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    LaunchedEffect(rootId) {
                        // 確認の通知が消された (別の所で確認した・鳴り直しが鳴った) ら閉じる
                        closedRoot.collect { if (it == rootId) finish() }
                    }
                    LaunchedEffect(rootId) {
                        // 知らせを取り逃した時のために、確認を待っているかを元の記録で読み直す
                        while (true) {
                            delay(2_000)
                            if (app.container.repository.pendingStopConfirmNotice(rootId) == null) finish()
                        }
                    }
                    StopConfirmScreen(
                        notice = notice,
                        onConfirm = {
                            // finish() で画面のスコープが畳まれても確認が消えないよう、アプリ寿命のスコープへ投げる
                            app.container.appScope.launch {
                                runCatching { app.container.repository.onStopConfirmed(rootId) }
                            }
                            finish()
                        },
                    )
                }
            }
        }
    }

    private fun applyLockscreenFlags() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
    }

    companion object {
        const val EXTRA_ROOT_ID = "stop_confirm_root_id"

        /**
         * 確認を待つ必要が無くなった鎖の元の id。開いている確認画面はこれを見て閉じる。
         * 値を持ち越さない流れにする (同じ鎖の次の確認画面が、前の「閉じる」で開いた途端に閉じないように)
         */
        internal val closedRoot = MutableSharedFlow<String>(extraBufferCapacity = 8)

        fun closeFor(rootId: String) {
            closedRoot.tryEmit(rootId)
        }

        fun intent(context: Context, rootId: String): Intent =
            Intent(context, StopConfirmActivity::class.java).apply {
                putExtra(EXTRA_ROOT_ID, rootId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            }
    }
}

internal const val STOP_CONFIRM_BUTTON_TAG = "stop_confirm_button"
internal const val STOP_CONFIRM_TITLE_TAG = "stop_confirm_title"
internal const val STOP_CONFIRM_REMAINING_TAG = "stop_confirm_remaining"

@Composable
internal fun StopConfirmScreen(
    notice: StopConfirmNotice,
    onConfirm: () -> Unit,
    clock: () -> Long = System::currentTimeMillis,
) {
    var now by remember { mutableLongStateOf(clock()) }
    LaunchedEffect(notice.rootId) {
        // 残りの分数を開いている間も進める
        while (true) {
            delay(15_000)
            now = clock()
        }
    }
    val left = StopConfirmPolicy.minutesUntilStart(notice.eventStartMillis, now)
    val remaining = if (left <= 0) {
        stringResource(R.string.stop_confirm_started)
    } else {
        pluralStringResource(R.plurals.stop_confirm_minutes_left, left, left)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            // 横向きや大きな文字でも「確認した」まで届くよう、はみ出す分はスクロールさせる
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            stringResource(R.string.stop_confirm_lead),
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(16.dp))
        Text(
            alarmTitle(notice.title, DefaultTitle.kindOfInstanceId(notice.rootId)),
            modifier = Modifier.testTag(STOP_CONFIRM_TITLE_TAG),
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 3,
        )
        Spacer(Modifier.height(12.dp))
        Text(
            remaining,
            modifier = Modifier.testTag(STOP_CONFIRM_REMAINING_TAG),
            fontSize = 28.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        Text(
            pluralStringResource(
                R.plurals.stop_confirm_rering_hint,
                StopConfirmPolicy.RERING_MINUTES,
                StopConfirmPolicy.RERING_MINUTES,
            ),
            style = MaterialTheme.typography.bodyLarge,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(40.dp))
        Button(
            onClick = onConfirm,
            modifier = Modifier
                .fillMaxWidth()
                .height(96.dp)
                .testTag(STOP_CONFIRM_BUTTON_TAG),
            shape = RoundedCornerShape(32.dp),
        ) {
            Text(stringResource(R.string.stop_confirm_button), fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}
