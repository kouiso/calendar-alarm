package com.calendaralarm.engine

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.lifecycle.lifecycleScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.core.view.WindowCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.calendaralarm.CalendarAlarmApp
import com.calendaralarm.R
import com.calendaralarm.shared.logic.SlideToStopRule
import com.calendaralarm.shared.logic.SnoozePresetChoices
import com.calendaralarm.shared.model.CurrentWeather
import com.calendaralarm.ui.WeatherBackdrop
import com.calendaralarm.ui.theme.OutfitFontFamily
import com.calendaralarm.ui.theme.CalendarAlarmTheme
import com.calendaralarm.ui.weatherWord
import com.calendaralarm.shared.logic.RingRecord
import com.calendaralarm.ui.DatePattern
import com.calendaralarm.ui.DateTimeText
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * 鳴動画面。ロック・消灯の上に全面表示し、停止かスヌーズのどちらかを取るまで残る。
 * 操作は AlarmService に流すだけで、状態は持たない。
 */
class RingingActivity : ComponentActivity() {

    private val app get() = application as CalendarAlarmApp
    // singleTask: 鳴動中に別アラームが発火すると onNewIntent で差し替わるため state に持つ
    private val instanceIdState = androidx.compose.runtime.mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applyLockscreenFlags()
        useLightSystemBarIcons()
        instanceIdState.value = intent.getStringExtra(EXTRA_INSTANCE_ID)
        // FSI経由で本画面が出せたなら、フォールバックのオーバーレイ停止UIは畳む
        // (オーバーレイは常に最前面に描画されるので共存すると二重UIになる)。
        // onResume でも畳む: 既存 Activity への onNewIntent や、生成後に
        // サービスが overlay を出し直したケースで残存するのを防ぐ。
        RingingOverlay.hide(this)

        setContent {
            val settings by app.container.settings.ringFlow.collectAsState(initial = null)
            // 鳴動画面は端末設定に依らず常時ダーク固定 (半睡状態で眩しくしないため)
            CalendarAlarmTheme(themeId = settings?.themeId ?: "default", darkTheme = true) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    // 鳴動中に別アラームが座席を奪った時、通知は張替え (FSI が再起動
                    // されないことがある) なので onNewIntent が来ない場合がある。
                    // 鳴動中 id が別の id に変わったら追従し、停止が旧インスタンスへ飛ばないようにする
                    androidx.compose.runtime.LaunchedEffect(Unit) {
                        AlarmService.ringingInstanceId.collect { id ->
                            if (id != null && id != instanceIdState.value) instanceIdState.value = id
                        }
                    }
                    val watchedId = instanceIdState.value ?: ""
                    val rowFlow = androidx.compose.runtime.remember(watchedId) {
                        app.container.repository.instanceWithStateFlow(watchedId)
                    }
                    // id 切替直後は直前の id の行が残るので、監視中の id の行だけを使う
                    val row = rowFlow.collectAsState(initial = null).value
                        ?.takeIf { it.first.id == watchedId }
                    val instance = row?.first
                    // 通知の「停止」放送など画面外経路で終端化された時、本画面が
                    // 残り続けると無音の鳴動画面になる (早期停止の実機報告)。
                    // サービスが死んでいても DB の状態監視だけで確実に畳める。
                    val instState = row?.second
                    androidx.compose.runtime.LaunchedEffect(instState) {
                        if (instState != null &&
                            instState != com.calendaralarm.shared.model.AlarmState.PENDING &&
                            instState != com.calendaralarm.shared.model.AlarmState.FIRED
                        ) {
                            finish()
                        }
                    }
                    val presets by app.container.settings.ringFlow
                        .map { it.snoozePresets }
                        // WHY: 読み終わるまでの間に「スヌーズ時間を選ぶ」を出すと、全部外した人の画面にも一瞬出て押せてしまう
                        .collectAsState(initial = emptyList())
                    val largeButtons by app.container.settings.ringFlow
                        .map { it.largeButtons }
                        .collectAsState(initial = false)
                    // 鳴動画面の天気演出: 地点設定がある時だけ引く。
                    // 鳴動画面でネットが遅くても鳴動自体を待たせないよう非同期読み。
                    var weather by androidx.compose.runtime.remember {
                        androidx.compose.runtime.mutableStateOf<CurrentWeather?>(null)
                    }
                    androidx.compose.runtime.LaunchedEffect(settings?.weatherLocation) {
                        val loc = settings?.weatherLocation.orEmpty()
                        if (settings?.weatherOnAlarmScreen == true && loc.isNotBlank()) {
                            // WHY: 圏外だと通信の例外が飛ぶ。受け止めないと、鳴っている最中に画面ごと落ちる
                            weather = runCatching { app.container.weather.nowForLocation(loc)?.current }.getOrNull()
                        }
                    }
                    // 通知アラーム由来なら「元の通知を開く」を出す
                    val instKind = instance?.kind
                    val canOpenSource = instKind ==
                        com.calendaralarm.shared.model.AlarmKind.NOTIFICATION &&
                        NotificationAlarmService.pendingOpens.containsKey(instanceIdState.value)
                    // 鳴動ごとに画面の状態 (スライダーの丸の位置を含む) を分ける。ドラッグ中に
                    // 別の鳴動へ切り替わった時、離した指で見ていない方を止めてしまわないため
                    androidx.compose.runtime.key(watchedId) {
                        // 操作は「この画面が表示している鳴動」に固定する。離した瞬間に
                        // instanceIdState が差し替わっていても別の鳴動を止めない
                        val pinned = { action: String, minutes: Int? ->
                            sendAction(
                                action, minutes,
                                // id 不明 (null) の時は従来どおり null を送り、サービス側で
                                // 「今鳴っている鳴動」に解決させる (空文字だと解決されず止まらない)
                                targetId = watchedId.ifEmpty { null },
                                finishScreen = watchedId == (instanceIdState.value ?: ""),
                            )
                        }
                        RingingScreen(
                            weather = weather,
                            title = instance?.let { alarmTitle(resources, it) } ?: getString(R.string.alarm_title_default),
                            triggerAtMillis = instance?.triggerAtMillis ?: System.currentTimeMillis(),
                            eventStartMillis = instance?.eventStartMillis,
                            snoozeMinutes = instance?.snoozeMinutes ?: 10,
                            snoozePresets = presets,
                            largeButtons = largeButtons,
                            canOpenSource = canOpenSource,
                            onOpenSource = { openSourcePendingIntent() },
                            onDismiss = { pinned(AlarmService.ACTION_DISMISS, null) },
                            onSnooze = { pinned(AlarmService.ACTION_SNOOZE, null) },
                            onSnoozeAt = { m -> pinned(AlarmService.ACTION_SNOOZE, m) },
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // 生成後にサービスがオーバーレイを出し直した場合や、覆い被さっていた
        // 状態から復帰した場合にもフォールバック停止UIが残らないように畳む
        RingingOverlay.hide(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // 鳴動画面が出たまま次のアラームが発火した時、停止/スヌーズが
        // 旧インスタンスへ飛ばないよう差し替える
        instanceIdState.value = intent.getStringExtra(EXTRA_INSTANCE_ID)
    }

    /**
     * 通知アラームの「通知元を開く」。元アプリの contentIntent を送信してから鳴動を止める。
     * API34+ は BAL hardening で裸の send() がブロックされるため、
     * SystemUI と同じ MODE_BACKGROUND_ACTIVITY_START_ALLOWED をオプションで渡す。
     * API 36 以上は後継の MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS を渡す (#395)。
     */
    @androidx.annotation.VisibleForTesting
    internal fun openSourcePendingIntent() {
        // 解除待ちの間に別の鳴動が座席を奪うと instanceIdState が差し替わるので、押した時点の対象で処理する
        val id = instanceIdState.value
        // 鳴動画面はキーガード解除を要求しないので、ロック中に送ると元アプリはキーガードの裏で開き
        // 何も起きないように見える。この操作に限り解除を求め、解除できてから開いて止める
        // (止めると鳴動画面が畳まれ解除要求も取り消されるので、停止は解除後に行う)
        val km = getSystemService(android.app.KeyguardManager::class.java)
        if (km?.isKeyguardLocked == true) {
            km.requestDismissKeyguard(
                this,
                object : android.app.KeyguardManager.KeyguardDismissCallback() {
                    override fun onDismissSucceeded() = sendSourceAndDismiss(id)
                },
            )
            return
        }
        sendSourceAndDismiss(id)
    }

    private fun sendSourceAndDismiss(id: String?) {
        val pi = id?.let { NotificationAlarmService.pendingOpens.remove(it) }
        if (pi != null) {
            val options = if (Build.VERSION.SDK_INT >= 34) {
                sourceOpenOptions(Build.VERSION.SDK_INT).toBundle()
            } else {
                null
            }
            runCatching { pi.send(this, 0, null, null, null, null, options) }
        }
        // 対象が既に別の鳴動へ差し替わっていたら、その鳴動の画面は閉じない
        sendAction(
            AlarmService.ACTION_DISMISS, targetId = id, finishScreen = id == instanceIdState.value,
            source = RingRecord.How.OPEN_SOURCE,
        )
    }

    private fun sendAction(
        action: String,
        snoozeMinutes: Int? = null,
        targetId: String? = instanceIdState.value,
        finishScreen: Boolean = true,
        // 鳴動の終わりの記録に残す経路 (#481)。鳴動画面の停止とスヌーズを既定にする
        source: RingRecord.How =
            if (action == AlarmService.ACTION_DISMISS) RingRecord.How.SCREEN else RingRecord.How.SNOOZE_SCREEN,
    ) {
        // 押下が画面に届いた事実を先に残す。「押しても止まらない」報告を、
        // タップ未到達 (ログ無し) とサービス側の停止失敗 (TAP はあるが DISMISS 無し) に切り分ける
        val tapLabel = if (action == AlarmService.ACTION_DISMISS) "STOP_TAP" else "SNOOZE_TAP"
        // finish() で lifecycleScope が畳まれて書き込みが消えないよう、
        // アプリ寿命のスコープへ投げる (CodeRabbit/Codex #63)
        app.container.appScope.launch {
            runCatching { app.container.repository.audit(tapLabel, "画面: ${targetId ?: "(id不明)"}") }
        }
        val delivered = runCatching {
            startService(
                Intent(this, AlarmService::class.java).apply {
                    this.action = action
                    putExtra(AlarmService.EXTRA_INSTANCE_ID, targetId)
                    putExtra(AlarmService.EXTRA_STOP_SOURCE, source.key)
                    if (snoozeMinutes != null) {
                        putExtra(AlarmService.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
                    }
                },
            )
        }.isSuccess
        if (!delivered) {
            // サービスが既に死んでいる時でも停止が必ず効くよう直接終端化する
            // (onDismissed は DB の終端化 + AlarmManager 予約の取消を含む冪等処理)
            app.container.appScope.launch {
                runCatching {
                    app.container.repository.onDismissed(targetId)
                }
            }
        }
        if (finishScreen) finish()
    }

    /**
     * ロック画面の上に出して画面を点けるだけにする。キーガード解除は要求しない:
     * PIN/パターンのロック中に要求すると、鳴動画面の上に PIN 入力 (bouncer) が重なり
     * 停止ボタンが隠れる。停止に端末のロック解除は不要。
     */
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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /**
     * 画面は常時ダークで描くので、時計・電池・電波のアイコンは明るい色にする。
     * アプリのテーマは windowLightStatusBar=true (ライト用の暗いアイコン) のままなので、
     * この画面だけ上書きしないと、暗い背景に暗いアイコンで見えなくなる。
     */
    private fun useLightSystemBarIcons() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    companion object {
        const val EXTRA_INSTANCE_ID = "instance_id"

        fun intent(context: Context, instanceId: String): Intent =
            Intent(context, RingingActivity::class.java).apply {
                putExtra(EXTRA_INSTANCE_ID, instanceId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
            }
    }
}

@androidx.annotation.VisibleForTesting
@Composable
internal fun RingingScreen(
    title: String,
    triggerAtMillis: Long,
    eventStartMillis: Long?,
    snoozeMinutes: Int,
    snoozePresets: List<Int>,
    weather: CurrentWeather?,
    largeButtons: Boolean = false,
    canOpenSource: Boolean = false,
    onOpenSource: () -> Unit = {},
    onDismiss: () -> Unit,
    onSnooze: () -> Unit,
    onSnoozeAt: (Int) -> Unit,
) {
    val context = LocalContext.current
    val time = DateTimeText.format(context, DatePattern.TIME, triggerAtMillis)
    val timeFit = remember(time) { ringTimeFit(context, time) }
    val date = DateTimeText.format(context, DatePattern.MONTH_DAY_WEEKDAY, triggerAtMillis)
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = MaterialTheme.colorScheme.onPrimary
    // WHY: 板の札の文字色は暗い単色の地に合わせた色。天気の明るい下地では明るさの差が 4.5 を割るので、その時だけ明るくする
    val pillColor = Color(if (weather == null) RingingSlideSpec.SUB_TEXT_ARGB else RingingSlideSpec.BUTTON_TEXT_ARGB)
    // 鳴動画面はテーマに依らず常時ダーク (Night UI spec: bg #0A0C11 フラット)
    Box(Modifier.fillMaxSize()) {
        if (weather != null) {
            WeatherBackdrop(weatherCode = weather.weatherCode, isDay = weather.isDay)
        } else {
            Box(Modifier.fillMaxSize().background(Color(RingingSlideSpec.BACKGROUND_ARGB)))
        }
        // AlarmKit 同様、小画面でも停止操作が隠れないよう上部 (日付/時刻/件名) は
        // スクロール領域、下部の操作群 (スヌーズ/スライド停止) はピン留めする構造。
        Column(
            // targetSdk 35 は edge-to-edge 強制なので、停止ボタンがナビゲーションバーの下に潜らないよう避ける
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(
                    start = RingingSlideSpec.SCREEN_PAD_H_DP.dp,
                    end = RingingSlideSpec.SCREEN_PAD_H_DP.dp,
                    top = RingingSlideSpec.SCREEN_PAD_TOP_DP.dp,
                    bottom = RingingSlideSpec.SCREEN_PAD_BOTTOM_DP.dp,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                val viewportHeight = maxHeight
                Column(
                    modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    // 内容が窓より低い時は余白を両端の weight で埋めて見た目を維持し、
                    // 高い時はスクロールに任せる (minHeight=viewport が境界条件)
                    Column(
                        modifier = Modifier.defaultMinSize(minHeight = viewportHeight),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
            // 日付チップ
            RingingPill(AnnotatedString(date), pillColor, Modifier.testTag(RING_DATE_TAG))
            // 時計〜タイトルは残りの高さに収める。下の停止/スヌーズは固定高で先に確保され、
            // 小さい画面や大きい文字サイズでも画面外に押し出されない
            BoxWithConstraints(
                modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                contentAlignment = Alignment.Center,
            ) {
                // 本来の高さ (リング + 下の文字群) に足りない分だけリングと時刻を縮める
                // 大きいボタンモードの文字盤は盤の dial.sm (176) に縮める (#154)
                // 式は RingingSlideSpec に置き、重ねて出す停止画面 (View) と同じ大きさにする
                val ringScale = RingingSlideSpec.dialScale(maxHeight.value, largeButtons)
                val ringOuter = RingingSlideSpec.dialOuterDp(maxHeight.value, maxWidth.value, largeButtons).dp
                val ringInnerRatio = RingingSlideSpec.dialInnerRatio(largeButtons)
                val timeRatio = RingingSlideSpec.dialTimeRatio(largeButtons)
                val density = LocalDensity.current
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    // アクセントリング 2重 + 大時刻
                    Box(contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(ringOuter).testTag(RING_DIAL_TAG).border(
                                RingingSlideSpec.DIAL_OUTER_STROKE_DP.dp,
                                accent.copy(alpha = RingingSlideSpec.DIAL_OUTER_ALPHA),
                                CircleShape,
                            ),
                        )
                        Box(
                            Modifier.size(ringOuter * ringInnerRatio).border(
                                RingingSlideSpec.DIAL_INNER_STROKE_DP.dp,
                                accent.copy(alpha = RingingSlideSpec.DIAL_INNER_ALPHA),
                                CircleShape,
                            ),
                        )
                        // 時刻はリングに収める飾りなので端末の文字サイズ設定では拡大しない
                        Text(
                            text = time,
                            modifier = Modifier.testTag(RING_TIME_TAG),
                            fontSize = with(density) { (ringOuter * timeRatio * timeFit).toSp() },
                            fontFamily = OutfitFontFamily,
                            fontWeight = FontWeight.ExtraLight,
                            letterSpacing = with(density) { (ringOuter * RingingSlideSpec.DIAL_TIME_LETTER_SPACING_PER_DIAL * timeFit).toSp() },
                            color = Color(RingingSlideSpec.TEXT_ARGB),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                    Spacer(Modifier.height(RingingSlideSpec.DIAL_TO_STARTS_IN_DP.dp * ringScale))
                    // 開始までの残り (eventStartMillis が無い通知由来等は「まもなく開始」)。
                    // 文言は重ねて出す停止画面と同じ startsInText から引く
                    Box(
                        Modifier.height(RingingSlideSpec.STARTS_IN_HEIGHT_DP.dp).testTag(RING_STARTS_IN_TAG),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            startsInText(LocalContext.current, eventStartMillis, System.currentTimeMillis()),
                            fontSize = RingingSlideSpec.STARTS_IN_TEXT_SP.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = accent,
                        )
                    }
                    Spacer(Modifier.height(RingingSlideSpec.STARTS_IN_TO_TITLE_DP.dp))
                    // 題の高さは「行数 x 行の高さ」に固定する。重ねて出す停止画面 (View) はこの高さに固定している。
                    // 文字の測りに任せると、書体や環境 (Robolectric の描画など) で行の高さが lineHeight と
                    // ずれ (大きいボタンで 36 になった)、中央寄せの輪の位置が View とずれる。
                    // 行数は描いた結果から引き、高さは lineHeight から決める
                    val titleLineHeightSp = if (largeButtons) {
                        RingingSlideSpec.LARGE_TITLE_LINE_SP
                    } else {
                        RingingSlideSpec.TITLE_LINE_SP.toFloat()
                    }
                    var titleLines by remember { mutableStateOf(1) }
                    // 高さを固定した枠の中で、文字には高さの上限を渡さない (wrapContentHeight の unbounded)。
                    // 上限を渡すと、1 行ぶんの枠では折り返しが 1 行に切られ、行数が 1 のまま 2 行の題が省略記号になる
                    Text(
                        text = title,
                        modifier = Modifier
                            .testTag(TITLE_TAG)
                            .height(with(density) { titleLineHeightSp.sp.toDp() } * titleLines)
                            .wrapContentHeight(align = Alignment.Top, unbounded = true),
                        onTextLayout = { titleLines = it.lineCount.coerceIn(1, 2) },
                        fontSize = if (largeButtons) RingingSlideSpec.LARGE_TITLE_SP.sp else RingingSlideSpec.TITLE_SP.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = titleLineHeightSp.sp,
                        color = Color(RingingSlideSpec.TEXT_ARGB),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (weather != null) {
                        Spacer(Modifier.height(RingingSlideSpec.WEATHER_TOP_GAP_DP.dp))
                        RingingPill(
                            buildAnnotatedString {
                                append(weatherWord(weather.weatherCode))
                                append(" ")
                                withStyle(
                                    SpanStyle(
                                        color = Color(RingingSlideSpec.BUTTON_TEXT_ARGB),
                                        fontSize = RingingSlideSpec.WEATHER_NUM_SP.sp,
                                        fontFamily = OutfitFontFamily,
                                    ),
                                ) { append("${weather.temperature.toInt()}°") }
                            },
                            pillColor,
                            Modifier.testTag(RINGING_WEATHER_TAG),
                        )
                    }
                }
            }
                    }
                }
            }
            // スヌーズは大きい1ボタンのみ: プリセット常時表示は押し間違いの元なので畳む。
            // 大きいボタンモード (#154) では盤 p154 の 2 列目どおり、スヌーズも停止と同じ大きさ (.bb) にして、
            // 「スヌーズ時間を選ぶ」は出さない (チップは小さく、大きいボタンにした目的に反する)
            Surface(
                onClick = onSnooze,
                modifier = Modifier.fillMaxWidth()
                    .height(
                        if (largeButtons) RingingSlideSpec.LARGE_BUTTON_HEIGHT_DP.dp
                        else RingingSlideSpec.SNOOZE_HEIGHT_DP.dp,
                    )
                    .testTag(SNOOZE_BUTTON_TAG),
                color = Color(RingingSlideSpec.BUTTON_FILL_ARGB),
                shape = RoundedCornerShape(
                    if (largeButtons) RingingSlideSpec.LARGE_BUTTON_CORNER_DP.dp
                    else RingingSlideSpec.SNOOZE_CORNER_DP.dp,
                ),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        stringResource(R.string.ring_snooze_minutes, snoozeMinutes),
                        fontSize = if (largeButtons) RingingSlideSpec.LARGE_BUTTON_TEXT_SP.sp else RingingSlideSpec.SNOOZE_TEXT_SP.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = Color(RingingSlideSpec.BUTTON_TEXT_ARGB),
                    )
                }
            }
            // プリセットが空なら見出しも出さない: 重ねて出す停止画面 (View) と同じ条件で位置を合わせる
            if (!largeButtons && snoozePresets.isNotEmpty()) {
                // 別分数スヌーズは開閉式: 「スヌーズ時間を選ぶ」タップ時のみチップを展開
                var presetsOpen by remember { mutableStateOf(false) }
                Spacer(Modifier.height(RingingSlideSpec.ACTS_GAP_DP.dp))
                Surface(
                    onClick = { presetsOpen = !presetsOpen },
                    modifier = Modifier.height(RingingSlideSpec.SNOOZE_CHOOSE_HEIGHT_DP.dp).testTag(SNOOZE_CHOOSE_TAG).semantics {
                        if (presetsOpen) {
                            collapse { presetsOpen = false; true }
                        } else {
                            expand { presetsOpen = true; true }
                        }
                    },
                    color = Color.Transparent,
                    shape = RoundedCornerShape(14.dp),
                ) {
                    // 高さは固定で文字は縦中央: 重ねて出す停止画面 (View) と位置を合わせるため
                    Row(
                        modifier = Modifier.padding(horizontal = RingingSlideSpec.SNOOZE_CHOOSE_PAD_H_DP.dp),
                        horizontalArrangement = Arrangement.spacedBy(RingingSlideSpec.SNOOZE_CHOOSE_ICON_GAP_DP.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.ring_snooze_choose),
                            fontSize = RingingSlideSpec.SNOOZE_CHOOSE_TEXT_SP.sp,
                            fontWeight = FontWeight.Medium,
                            color = Color(RingingSlideSpec.SUB_TEXT_ARGB),
                            // WHY: 狭い幅で文字が大きいと、文字が幅を使い切って印の幅が 0 になる。印の幅を先に取る
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        Icon(
                            painterResource(if (presetsOpen) R.drawable.ic_ring_chevron_up else R.drawable.ic_ring_chevron_down),
                            contentDescription = null,
                            tint = Color(RingingSlideSpec.SUB_TEXT_ARGB),
                            modifier = Modifier.testTag(
                                if (presetsOpen) SNOOZE_CHOOSE_OPEN_ICON_TAG else SNOOZE_CHOOSE_CLOSED_ICON_TAG,
                            ),
                        )
                    }
                }
                if (presetsOpen) {
                    Spacer(Modifier.height(RingingSlideSpec.ACTS_GAP_DP.dp))
                    SnoozeChips(SnoozePresetChoices.onRingingScreen(snoozePresets), onSnoozeAt)
                }
            }
            Spacer(Modifier.height(if (largeButtons) RingingSlideSpec.LARGE_BUTTON_GAP_DP.dp else RingingSlideSpec.STOP_GAP_DP.dp))
            // 停止は既定でスライド式: 誤タップで止まらないよう左端の丸を右へドラッグ。
            // 大ボタンモード (#154) ではスライドを止めて、盤の .bb.p (高さ124・角丸32・24px・太さ600) にする
            if (largeButtons) {
                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().height(RingingSlideSpec.LARGE_BUTTON_HEIGHT_DP.dp).testTag(LARGE_STOP_TAG),
                    shape = RoundedCornerShape(RingingSlideSpec.LARGE_BUTTON_CORNER_DP.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = accent,
                        contentColor = onAccent,
                    ),
                ) {
                    Text(
                        stringResource(R.string.common_stop),
                        fontSize = RingingSlideSpec.LARGE_BUTTON_TEXT_SP.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                SlideToStop(accent = accent, onAccent = onAccent, onStop = onDismiss)
            }
            Spacer(Modifier.height(if (largeButtons) RingingSlideSpec.LARGE_BUTTON_GAP_DP.dp else RingingSlideSpec.FOOT_GAP_DP.dp))
            Row(
                modifier = Modifier.heightIn(min = RingingSlideSpec.FOOT_HEIGHT_DP.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(R.string.app_name), fontSize = RingingSlideSpec.FOOT_TEXT_SP.sp, color = Color(RingingSlideSpec.FOOT_TEXT_ARGB))
                if (canOpenSource) {
                    Text(stringResource(R.string.ring_footer_separator), fontSize = RingingSlideSpec.FOOT_TEXT_SP.sp, color = Color(RingingSlideSpec.FOOT_TEXT_ARGB))
                    TextButton(onClick = onOpenSource) {
                        Text(stringResource(R.string.ring_open_source), fontSize = 12.sp, color = accent)
                    }
                }
            }
        }
    }
}

internal const val SLIDE_THUMB_TAG = "slide-stop-thumb"

/** 大ボタンモード (#154) の停止ボタン。テストで押す対象を他の「停止」と取り違えないための目印 */
internal const val LARGE_STOP_TAG = "large-stop-button"

/** スヌーズの大ボタン・「スヌーズ時間を選ぶ」・文字盤の目印。大きいボタンモードの寸法と出し分けをテストで確かめる */
internal const val SNOOZE_BUTTON_TAG = "snooze-button"
internal const val SNOOZE_CHOOSE_TAG = "snooze-choose"

/** 「選ぶ」の開閉は文字に出ないので、印の目印で見分ける (#346) */
internal const val SNOOZE_CHOOSE_CLOSED_ICON_TAG = "snooze-choose-closed-icon"
internal const val SNOOZE_CHOOSE_OPEN_ICON_TAG = "snooze-choose-open-icon"

internal const val RINGING_WEATHER_TAG = "ring-weather"
internal const val RING_DIAL_TAG = "ring-dial"
internal const val TITLE_TAG = "ring-title"

/** 日付の札・輪の中の時刻・「○分後に開始」・停止のトラックの目印。重ねて出す停止画面との位置の比べに使う (#336) */
internal const val RING_DATE_TAG = "ring-date"
internal const val RING_TIME_TAG = "ring-time"
internal const val RING_STARTS_IN_TAG = "ring-starts-in"
internal const val SLIDE_TRACK_TAG = "slide-stop-track"

/** 日付と天気の札。高さは固定: 重ねて出す停止画面 (View) と位置を合わせるため、文字の行の高さに任せない */
@Composable
private fun RingingPill(text: AnnotatedString, color: Color, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.height(RingingSlideSpec.DATE_HEIGHT_DP.dp),
        color = Color(RingingSlideSpec.DATE_FILL_ARGB),
        shape = RoundedCornerShape(RingingSlideSpec.DATE_CORNER_DP.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(RingingSlideSpec.DATE_STROKE_ARGB)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            // WHY: 文字を2倍にすると行の高さが札を超える。高さの上限を渡すと文字の下が切れるので、渡さず中央に置く
            Text(
                text,
                fontSize = RingingSlideSpec.DATE_TEXT_SP.sp,
                color = color,
                modifier = Modifier
                    .padding(horizontal = RingingSlideSpec.DATE_PAD_H_DP.dp)
                    .wrapContentHeight(unbounded = true),
            )
        }
    }
}

@Composable
private fun SnoozeChips(presets: List<Int>, onSnoozeAt: (Int) -> Unit) {
    val labels = presets.map { stringResource(R.string.ring_snooze_chip, it) }
    val style = LocalTextStyle.current.copy(
        fontSize = RingingSlideSpec.CHIP_TEXT_SP.sp,
        letterSpacing = RingingSlideSpec.TEXT_LETTER_SPACING_SP.sp,
        color = Color(RingingSlideSpec.BUTTON_TEXT_ARGB),
    )
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val gapPx = with(density) { RingingSlideSpec.CHIP_GAP_DP.dp.roundToPx() }
        val widths = RingingSlideSpec.chipWidths(
            rowPx = constraints.maxWidth,
            gapPx = gapPx,
            padPx = with(density) { RingingSlideSpec.CHIP_PAD_H_DP.dp.roundToPx() },
            textPx = labels.map { measurer.measure(it, style, maxLines = 1).size.width },
        )
        // WHY: 48dp より細い札は、押せる大きさの補正で右へ約1dp ずれて描かれる。収まる時まで送れるようにすると、右端がそこで切れる
        val fits = widths.sum() + gapPx * (widths.size - 1) <= constraints.maxWidth
        Row(
            if (fits) Modifier else Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(RingingSlideSpec.CHIP_GAP_DP.dp),
        ) {
            presets.forEachIndexed { i, m ->
                Surface(
                    onClick = { onSnoozeAt(m) },
                    modifier = Modifier.width(with(density) { widths[i].toDp() }).height(RingingSlideSpec.CHIP_HEIGHT_DP.dp),
                    color = Color(RingingSlideSpec.BUTTON_FILL_ARGB),
                    shape = RoundedCornerShape(RingingSlideSpec.CHIP_CORNER_DP.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        // WHY: 文字を2倍にすると行の高さ (48dp) が札の高さを超える。札を伸ばすと重ねて出す停止画面とずれるので、
                        // 高さの上限を渡さず中央に置く。文字そのものは札に収まる
                        Text(labels[i], Modifier.wrapContentHeight(unbounded = true), style = style, maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * 「スライドして停止」トラック。左端の丸を右へドラッグし、トラック幅の80%を
 * 超えた時点で停止を実行する (誤タップ防止の閾値)。TalkBack ではトラックの
 * ダブルタップ (semantics onClick) がそのまま停止になる。
 */
@Composable
private fun SlideToStop(
    accent: Color,
    onAccent: Color,
    onStop: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val progress = remember { Animatable(0f) }
    var trackWidthPx by remember { mutableStateOf(0f) }
    var downX by remember { mutableStateOf(0f) }
    val density = LocalDensity.current
    val thumbPx = with(density) { RingingSlideSpec.THUMB_DP.dp.toPx() }
    val padPx = with(density) { RingingSlideSpec.PAD_DP.dp.toPx() }
    val travel = (trackWidthPx - thumbPx - padPx * 2).coerceAtLeast(1f)
    val slideLabel = stringResource(R.string.ring_slide_to_stop)
    val stopLabel = stringResource(R.string.common_stop)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(RingingSlideSpec.TRACK_HEIGHT_DP.dp)
            .testTag(SLIDE_TRACK_TAG)
            .clip(RoundedCornerShape(RingingSlideSpec.TRACK_CORNER_DP.dp))
            .background(Color(RingingSlideSpec.BUTTON_FILL_ARGB))
            .border(
                1.dp,
                accent.copy(alpha = RingingSlideSpec.TRACK_STROKE_ALPHA),
                RoundedCornerShape(RingingSlideSpec.TRACK_CORNER_DP.dp),
            )
            .onSizeChanged { trackWidthPx = it.width.toFloat() }
            .semantics(mergeDescendants = true) {
                contentDescription = slideLabel
                onClick(label = stopLabel, action = { onStop(); true })
            }
            .pointerInput(Unit) {
                // onDragStart はタッチスロップを越えた後の位置しか渡さない。速いスワイプだと
                // 丸の上で触れても判定幅の外になるので、指を置いた位置を先に覚えておく
                awaitEachGesture {
                    downX = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).position.x
                }
            }
            .pointerInput(trackWidthPx) {
                // 掴み始めが丸の範囲内の時だけ受理: トラック右側からの横スワイプで
                // 止まってしまうと誤停止になるため起点を縛る。幅と閾値は iOS と共通の SlideToStopRule
                var grabbed = false
                detectDragGestures(
                    onDragStart = { grabbed = SlideToStopRule.isGrab(downX, thumbPx, padPx) },
                    onDragEnd = {
                        if (grabbed) {
                            scope.launch {
                                if (SlideToStopRule.shouldStop(progress.value)) {
                                    progress.snapTo(1f)
                                    onStop()
                                } else {
                                    progress.animateTo(0f, spring(stiffness = Spring.StiffnessMedium))
                                }
                            }
                        }
                        grabbed = false
                    },
                    onDragCancel = {
                        if (grabbed) {
                            scope.launch { progress.animateTo(0f, spring(stiffness = Spring.StiffnessMedium)) }
                        }
                        grabbed = false
                    },
                ) { change, dragAmount ->
                    if (grabbed) {
                        change.consume()
                        scope.launch {
                            progress.snapTo((progress.value + dragAmount.x / travel).coerceIn(0f, 1f))
                        }
                    }
                }
            },
        // 掴み判定とドラッグ量は左端起点・右向きの物理座標なので、丸の配置も RTL で反転させない
        contentAlignment = AbsoluteAlignment.CenterLeft,
    ) {
        // つまみは RTL でも左なので、文字の左の余白も左右を反転させない
        Box(
            Modifier.fillMaxSize().absolutePadding(left = RingingSlideSpec.TRACK_LABEL_START_DP.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                slideLabel,
                fontSize = RingingSlideSpec.SLIDE_LABEL_SP.sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(RingingSlideSpec.BUTTON_TEXT_ARGB).copy(alpha = (1f - progress.value).coerceIn(0f, 1f)),
            )
        }
        Box(
            modifier = Modifier
                .absoluteOffset { IntOffset((padPx + progress.value * travel).toInt(), 0) }
                .testTag(SLIDE_THUMB_TAG)
                .size(RingingSlideSpec.THUMB_DP.dp)
                .clip(CircleShape)
                .background(accent),
            contentAlignment = Alignment.Center,
        ) {
            // 丸の中は停止の■ (デザイン正本: 矢印ではなく停止アイコン)
            Box(Modifier.size(RingingSlideSpec.STOP_ICON_DP.dp).clip(RoundedCornerShape(RingingSlideSpec.STOP_ICON_CORNER_DP.dp)).background(onAccent))
        }
    }
}

/** 「通知元を開く」で PendingIntent に添える指定。背景からの起動の許しが抜けると、元アプリが黙って開かない */
@androidx.annotation.RequiresApi(34)
@androidx.annotation.VisibleForTesting
internal fun sourceOpenOptions(sdkInt: Int): android.app.ActivityOptions =
    android.app.ActivityOptions.makeBasic()
        .setPendingIntentBackgroundActivityStartMode(sourceOpenStartMode(sdkInt))

/**
 * 「通知元を開く」で PendingIntent を送る時の、背景からの画面起動の指定。
 * API 36 で MODE_BACKGROUND_ACTIVITY_START_ALLOWED が非推奨になったので、36 以上は後継の定数を使う (#395)。
 * 後継は今までの許しを全部含み、「他のアプリの上に重ねて表示」の権限なども根拠に数える。
 * API 34 未満では呼ばない (呼び出し側が SDK_INT で分ける)
 */
@android.annotation.SuppressLint("InlinedApi")
@androidx.annotation.VisibleForTesting
internal fun sourceOpenStartMode(sdkInt: Int): Int =
    if (sdkInt >= 36) {
        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
    } else {
        @Suppress("DEPRECATION")
        android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
    }
