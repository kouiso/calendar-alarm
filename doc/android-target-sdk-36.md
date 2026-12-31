# targetSdk 36 の挙動変更の確認

Android 16（API 36）の挙動変更が、アラームの動きに影響するかを確かめた結果である（#356）。

- 確認した日: 2026-12-24
- 確かめたコード: `main` の `bf34732`。行番号もこの版のもの。行 11 の直し（#508）はこの後に入れた
- 読んだ公式の頁（どちらも最終更新は 2026-12-22 UTC）
  - 対象 API が 36 のアプリだけの変更（下の表で「16」）: https://developer.android.com/about/versions/16/behavior-changes-16
  - 対象 API に関係なく全部のアプリの変更（下の表で「all」）: https://developer.android.com/about/versions/16/behavior-changes-all
- `bash scripts/ci.sh all`: この確認をした環境には Android SDK が無いので手元では流していない。`bf34732` の CI（Android CI の `build`）で同じコマンドが成功（`BUILD SUCCESSFUL`。https://github.com/kouiso/calendar-alarm/actions/runs/51465279498 ）
- API 36 の emulator: 停止の4つ（`unlocked`・`race`・`locked`・`locked_screen_on`）が `fix` と `fix-minified` の両方で PASS（https://github.com/kouiso/calendar-alarm/actions/runs/51456438252 ）。確かめたのは PR #506 の先頭 `6d8ed4d` で、中身は `bf34732` と同じ
- スヌーズと再起動の後の鳴動: API 36 の emulator で、停止の4つに `snooze` と `reboot` を足した6つが、`fix` と `fix-minified` の両方で PASS（https://github.com/kouiso/calendar-alarm/actions/runs/51543845196 ）。確かめたのは PR #508 の先頭 `ed36649` で、中身は `main` の `7d42c37` と同じ

## 結果の書き方

- `影響なし`・`影響あり（直した。PR 番号）`・`影響あり（別 issue。番号）` の3つのどれかで書く。
- まだ決められない行は `未決` と書き、何を待っているかを添える。待ちが済んだら3つのどれかへ直す。
- パスは `androidApp/src/main/java/jp/calendaralarm/app/` から書く。`AndroidManifest.xml` は `androidApp/src/main/` にある。

## 確認の表

| # | 挙動変更 | 公式の節 | 見た所 | 結果 |
|---|---|---|---|---|
| 1 | 正確なアラームの許可 | 該当の節なし | `engine/AlarmScheduler.kt:36`（`setAlarmClock`）<br>`AndroidManifest.xml:11-12`（`USE_EXACT_ALARM` と、API 32 までの `SCHEDULE_EXACT_ALARM`） | 影響なし（公式の一覧に該当の節なし。確認日 2026-12-24） |
| 2 | 全画面の通知 | 該当の節なし | `engine/AlarmService.kt:755`（`setFullScreenIntent`）、`:708`（`canUseFullScreenIntent`）<br>`engine/StopConfirmNotifier.kt:94` | 影響なし（公式の一覧に該当の節なし。確認日 2026-12-24）。API 36 の `locked` も PASS |
| 3 | 常駐サービスの型と、裏からの起動 | 該当の節なし（型の変更は health だけ。行 13） | `engine/AlarmReceiver.kt:53`（`startForegroundService`）<br>`engine/AlarmService.kt:639`（`FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED`）<br>`AndroidManifest.xml:83`（`systemExempted`） | 影響なし（公式の一覧に該当の節なし。確認日 2026-12-24）。API 36 の4つのシナリオで `NO_FIRE` は出ていない |
| 4 | 通知の許可 | 該当の節なし | `ui/Permissions.kt:109-113`（`POST_NOTIFICATIONS` の確認） | 影響なし（公式の一覧に該当の節なし。確認日 2026-12-24） |
| 5 | 再起動の後の受信と、そこからの起動 | 該当の節なし | `engine/BootReceiver.kt` の `handle`（予約を張り直した後に `SyncWorker` を頼む。常駐サービスは起動しない） | 影響なし（公式の一覧に該当の節なし。確認日 2026-12-24）。API 36 の `reboot` も PASS。下の「ジョブの実行枠」 |
| 6 | 戻る操作（予測型の戻るが既定で有効。3ボタンの長押しにも付く） | 16「Migration or opt-out required for predictive back」<br>all「Support for 3-button navigation」 | `onBackPressed`・`BackHandler`・`OnBackInvoked`・`KEYCODE_BACK`・`enableOnBackInvokedCallback` の検索は 0 件 | 影響なし。アプリのコードは戻るを横取りしない。画面の戻りは Navigation と Material3 と OS の既定に任せている |
| 7 | 画面の端まで描く動きの免除が使えなくなる | 16「Edge to edge opt-out going away」 | `windowOptOutEdgeToEdgeEnforcement` の検索は 0 件。余白を取る所は下の「画面の端の余白」 | 影響なし。免除を使っていない |
| 8 | 大きい画面で向きと大きさの固定が無視される | 16「Ignore orientation, resizability, and aspect ratio restrictions」<br>all「Virtual device owner overrides」 | `screenOrientation`・`resizeableActivity`・`minAspectRatio`・`maxAspectRatio`・`setRequestedOrientation` の検索は 0 件 | 影響なし。固定していないので、無視される指定が無い |
| 9 | `scheduleAtFixedRate` の取りこぼし分の実行回数 | 16「Fixed rate work scheduling optimization」 | `scheduleAtFixedRate` の検索は `androidApp/src/main` と `shared/src/commonMain` で 0 件 | 影響なし |
| 10 | 裏からの画面起動の許可の渡し方（`MODE_BACKGROUND_ACTIVITY_START_ALLOWED` の非推奨） | 該当の節なし（確認日 2026-12-24） | `engine/RingingActivity.kt` の `sourceOpenStartMode`。API 36 以上は `MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS` を渡す | 影響あり（直した。#506） |
| 11 | ジョブの実行枠（対象 API に関係なく Android 16 の端末で変わる） | all「JobScheduler quota optimizations」 | `engine/BootReceiver.kt` の `handle`<br>`data/AlarmRepository.kt` の `rearmPending`<br>`data/sync/SyncWorker.kt:84`（枠を超えたら通常の仕事に落ちる指定） | 影響あり（直した。#508）。下の「ジョブの実行枠」 |
| 12 | 16 KB のページの端末 | all「16 KB page size compatibility mode」 | 配布物の中の `.so`。この文書では見ていない | 影響あり（別 issue。#220）。検査 `page-size-16k` は #220 の子 G3 が受け持つ。実際に並びがずれた `.so` があるかは未確認 |
| 13 | 常駐サービスの型 health の権限 | 16「Health and fitness permissions」 | `BODY_SENSORS`・`FOREGROUND_SERVICE_TYPE_HEALTH` の検索は 0 件 | 影響なし。health の型を使っていない |
| 14 | 受信の優先度がプロセスをまたいで効かなくなる | all「Ordered broadcast priority scope no longer global」 | `android:priority`・`sendOrderedBroadcast`・`android:process` の検索は 0 件。`setPriority` の4件は全部通知の優先度 | 影響なし。受信の順番に頼っていない |
| 15 | ジョブの停止の理由と `setImportantWhileForeground` の廃止 | all「Abandoned empty jobs stop reason」「Fully deprecating JobInfo#setImportantWhileForeground」 | `JobService`・`JobInfo`・`setImportantWhileForeground` の検索は 0 件。仕事は WorkManager だけで出す | 影響なし。公式の節に、WorkManager を使うアプリは停止の理由の変更を受けないとある |
| 16 | Intent の付け替えへの守り | all「Improved security against Intent redirection attacks」 | `engine/RingingActivity.kt:250`（「通知元を開く」は `PendingIntent.send`） | 影響なし。extra に入った Intent を取り出して起動する所が無い |
| 17 | Intent と intent-filter の照合を厳しくする | 16「Safer Intents」 | `intentMatchingFlags` の検索は 0 件 | 影響なし。manifest で選んだアプリだけに効く |

## 画面の端の余白

行 7 は、免除の有無だけでなく、文字や操作が上下の帯に隠れないかもコードで見た。

| 画面 | 余白を取る所 |
|---|---|
| 主な画面 | `MainActivity.kt:309` の `Scaffold` の余白を `:326` で中身に当てる |
| 下のタブ | `ui/NightTabBar.kt:86`（`navigationBars`） |
| アラームの編集 | 外側の `Scaffold` の余白を使う。`ui/AlarmEditScreen.kt:171-173` は二重にしないために 0 を渡す |
| 鳴動画面 | `engine/RingingActivity.kt:376`（`safeDrawing`） |
| 止めた後の確認の画面 | `engine/StopConfirmActivity.kt:167`（`safeDrawing`） |
| 重ねて出す停止画面 | `engine/RingingOverlay.kt:211-215`（帯と切り欠きの幅を足す） |
| 下から出る面 | `ui/theme/NightParts.kt:482` の `ModalBottomSheet` の既定 |

文字を打つ時にキーボードが入力欄を隠さないかは、コードだけでは決められない（未確認）。
`imePadding` と `windowSoftInputMode` はどちらも使っていない。
免除を使っていないので、対象 API を 35 から 36 に上げたことで変わる点ではない。

## ジョブの実行枠

- 予約済みのアラームは `setAlarmClock` で鳴る。ジョブの枠には左右されない。
- 再起動の直後は違う。AlarmManager の予約は再起動で消える。前は予約を戻すのが `SyncWorker` だけで、枠を使い切っていると戻るのが遅れ、その間のアラームを逃しうる作りだった。
- 今は `BootReceiver` が、WorkManager を待たずに DB の鳴動待ちの行を `setAlarmClock` へ張り直す（#508）。カレンダーとの突き合わせは、その後に頼む `SyncWorker` が行う。
- これから鳴る行と猶予内の行を先に張る。期限切れの行を見逃しにして知らせるのは、張り終えた後に行う。
- 張り直しと見逃しの後始末は、合わせて 8 秒で待つのをやめる。待つのをやめた時と失敗した時も `SyncWorker` は頼む。その時に張り残した行は、前と同じく仕事が走るまで戻らない。
- シナリオ `reboot` は、鳴動ログの `BOOT_REARM`（1 件以上）が再起動の後の最初の `RESYNC` より前にある事も見る。API 36 での結果は次のとおり（https://github.com/kouiso/calendar-alarm/actions/runs/51543845196 ）。
  - `fix`（debug の APK）: 予定の時刻の 0 秒後に鳴った。`BOOT_REARM` は `armed=1` で、最初の `RESYNC` より前にあった。
  - `fix-minified`: 予定の時刻の 1 秒後に鳴った。`run-as` が断られてログを読めないので、`BOOT_REARM` は確かめていない。
- 公式の説明では、Android 16 から active の区分にも枠が付く。急ぎの仕事は 24 時間で 30 分、通常の仕事は 60 分で 20 分が目安である（https://developer.android.com/topic/performance/power/power-details 。2026-12-24 に確認）。
- 枠を使い切った端末での再起動は試していない（未確認）。

## 表に入れなかった公式の節

アラーム・通知・常駐サービス・起動時の受信に関わらないため、行にしていない。

- 16: Elegant font APIs、Bluetooth の2節、MediaStore version lockdown、GPU syscall filtering、Local Network Permission、App-owned photos
- all: ART internal changes、Deprecating disruptive accessibility announcements、Automatic themed app icons、Companion apps no longer notified of discovery timeouts、Improved bond loss handling
