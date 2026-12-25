# CI の共通入口

現在のアプリは Kotlin Multiplatform である。
`task ci:fast` は shared JVM、shared Android、Android app unit を検査する。
`task ci` は同じ三つの検査と debug APK ビルドを実行する。
Android CI と同じ `scripts/ci.sh` を使う。
Gradle の三回の起動を一回へまとめ、必要な task をすべて指定する。
統合した検査は `--no-parallel` とし、project 間の並列実行を増やさない。
JDK 17 と Android SDK を使う。SDK が無い環境（クラウドなど）では `bash scripts/setup-android-sdk.sh` が commandline-tools・platform（compileSdk）・build-tools を入れ、`local.properties` を作る（入っていれば何もしない）。`GRADLE_USER_HOME` は変更しない。
UTF-8 のロケールが要る。テスト名が日本語なので、`C` などのロケールでは Kotlin のクラスファイル名が書けずに落ちる。
`scripts/ci.sh` は、`LC_ALL` と `LANG` が UTF-8 でない時に `C.UTF-8` を設定する。`./gradlew` を直接動かす時は自分で `LC_ALL=C.UTF-8` を付ける。
`bash scripts/ci.sh shared` は shared JVM だけを検査する（ロケールの確認に使う軽い入口）。

`task ci:ios` は既存手順と同じ iOS simulator ビルドである。
Xcode と xcodegen が必要である。署名、端末登録、配布は行わない。
`iosApp/**`・`shared/**`・`testdata/**`・Gradle 関連（`build.gradle.kts`・`settings.gradle.kts`・`gradle.properties`・`gradle/**`・`gradlew*`）・`scripts/ci.sh`・`scripts/ios-logic-test.sh`・`scripts/ios-notify-ahead-test.sh`・この workflow 自身を変える PR と main への push では、同じ simulator ビルドを `.github/workflows/ios_build.yml`（標準の macOS ランナー、署名・Secrets・配布なし）が走らせる。
同じ job が続けて `bash scripts/ci.sh ios-test` で XCTest も走らせる。
swiftc の試験（`bash scripts/ci.sh ios-logic`）も同じ job がビルドの前に走らせる。

`bash scripts/ci.sh ios-test`（`task ci:ios:test`）は iOS の XCTest（`iosApp/unit-test/` の `iosAppTests`）を simulator で走らせる。
Xcode、xcodegen、iPhone の simulator が必要である。署名、端末登録、配布は行わない。
simulator は `xcrun simctl list devices available` の最後の iPhone を使う。別の行き先で走らせる時は `IOS_TEST_DESTINATION='platform=iOS Simulator,name=<名前>'` を渡す。

`bash scripts/ci.sh ios-logic` は iOS の画面や SharedKit に依存しない計算を macOS の swiftc で動かす単体テストである。シミュレータは要らない。
次の3本を順に走らせ、1本でも落ちれば止まる。

- 鳴動の記録（`iosApp/iosApp/ring-history.swift`）
- アプリの外で止めたアラームの判定（`iosApp/iosApp/OffAppStopPlan.swift`。単体では `bash scripts/ios-logic-test.sh`）
- 通知で届く予定がこの先にあるかの判定（`iosApp/iosApp/Models.swift` の `notificationDeliveryAhead`。単体では `bash scripts/ios-notify-ahead-test.sh`。タイムゾーン2つと和暦で計4回走る）

Android の検査成功を iOS や emulator の成功とは扱わない。

## 日本語の直書き検査

`bash scripts/ci.sh i18n-check` は、Kotlin の文字列リテラルに日本語を直接書いた数が増えていないかを調べる（#289）。
Gradle も Android SDK も要らず、Node 22 だけで数秒で終わる。Android CI（`all_check.yml`）の `i18n-check` job が PR ごとに同じコマンドを回す。
先に検査器自身のテスト（`scripts/hardcoded-ja/check.test.mjs`）を回し、そのあと本体を回す。

- 対象: build に入る全 source set。`androidApp/src/main/**/*.kt`（java / kotlin）と `shared/src/*Main/**/*.kt`（commonMain / androidMain / jvmMain / iosMain など）。`src/test` と `*Test` は見ない。
- 数えるもの: `"..."` と `"""..."""` の中の日本語（ひらがな・カタカナ・漢字・全角半角形・CJK 記号句読点、`\uXXXX` 書きも）。`${...}` の中の文字列は別に 1 個と数える。
- 数えないもの: `//` `/* */` `/** */` のコメントと KDoc（AGENTS.md が日本語コメントを求めるため）。
- 判定は構文だけで、文の意味は見ない。
- 比べる相手は base ブランチの `scripts/hardcoded-ja-baseline.json`（ファイルごとの個数）。PR（`GITHUB_BASE_REF` あり）では `git show origin/<base>:scripts/hardcoded-ja-baseline.json` で読むので、PR の中で baseline を上げても通らない。workflow は `fetch-depth: 0` で base ref を取る。ローカルや push では作業ツリーのファイルと比べる。
- 1 ファイルでも base より増える、または載っていないファイルに 1 個でも出れば失敗する。baseline ファイルを base より上げる変更も失敗する。baseline を下げるのは通る。
- 減ったのに baseline を下げていないときも失敗する（余白を後の PR が再利用できないように）。`node scripts/hardcoded-ja/check.mjs --update` を実行し、下がった数字をコミットする。
- baseline を実際の数より手で下げた（項目を消した）ときも失敗する。merge 後に main が赤になるため。baseline は手で編集せず `--update` で作る。
- ファイルの rename は `git diff --name-status -M origin/<base>...HEAD` で検出し、旧パスの base の数を新パスの上限として引き継ぐ。分割（1 ファイルを複数に分ける）は検出しない。分割するときは、先に文言を resources へ移して数を減らしてから分けるか、元のファイルを残す。rename の検出はコミットを読み、数えるのは作業ツリーなので、手元で確かめるときは rename をコミットしてから回す（コミット前だと `understated` と出る）。
- `audit` などと同じ名前の自前関数で包んだ文字列は数えない（名前だけで見ているため）。
- base に baseline ファイルがまだ無いとき（この検査を入れる最初の PR）だけ、その PR の baseline を基準にする。base ref が取れないときは失敗する。
- 失敗の文は、ファイル名と何個から何個に増えたかを出す。androidApp のファイルには `strings.xml`（values と values-en）へ移して `stringResource` / `getString` を使うよう、shared のファイルには shared から種類（kind / enum）か引数を返し、文言への変換は各プラットフォーム側で行うよう案内する。

数えない常設の許可（`scripts/hardcoded-ja/check.mjs` の `ALLOWLIST`。理由もそこに書く）:

- `engine/NotificationRuleTemplates.kt` はファイル全体（この置き場だけ）。キーワード一覧は通知本文との照合用で、表示文言ではない。
- `Models.kt` は `hit(...)` の直接引数だけ。予定タイトルとの照合キーワードである。
- `DiagnosticReport.kt` は `Regex(...)` の直接引数だけ。題の後ろの決まった書式（iOS の記録に書かれる `通知`）との照合で、表示文言ではない（#286）。
- `StopUiPlan.kt` はファイル全体。停止手段の警告文は設定の「鳴動ログ」にそのまま出るが、診断ログの文面であり、このフェーズの対象外とするのがプロダクト判断（#289）。
- どのファイルでも、`audit(` `markMissed(` `markMissedIfFired(` `markDndSuppressed(` `markSkipped(` と `Log.v/d/i/w/e(` の直接引数。診断ログの文面（detail）で、鳴動ログには出るが、このフェーズの対象外とするのがプロダクト判断。

## Android lint

`bash scripts/ci.sh lint` は `:androidApp:lintDebug` を回す。Android CI（`all_check.yml`）の `build` job が同じコマンドを回す。
今ある指摘は `androidApp/lint-baseline.xml` に固定してあり、新しい error だけが失敗になる。新しい warning は失敗にならない。
`SetTextI18n` と `HardcodedText` は error に上げてある（#386）。`View` の `text` や XML に文言を直接書くと失敗する。文言は `strings.xml`（values と values-en）へ置く。
「新しい版がある」系（`GradleDependency`・`AndroidGradlePluginVersion`・`NewerVersionAvailable`）は、日付と通信で結果が変わるので切ってある。
CI は lint の報告（HTML と XML）を artifact `calendar-alarm-lint-report` に残す。

## release の配布物

Play へ出す AAB は手元で作る (#453)。

```bash
bash scripts/ci.sh android-release
```

- `VERSION_CODE`・`VERSION_NAME` を環境変数で渡すと `-PversionCode`・`-PversionName` へ運ぶ。渡さなければ versionCode は 1・versionName は `0.1.0`
- 署名は環境変数の4つ（`ANDROID_UPLOAD_KEYSTORE_FILE`・`ANDROID_UPLOAD_KEYSTORE_PASSWORD`・`ANDROID_UPLOAD_KEY_ALIAS`・`ANDROID_UPLOAD_KEY_PASSWORD`）がそろった時だけ入る。4つのうち一部だけあるとビルドを止める。無ければ署名なしで作れる（Play には上げられないが、R8 の通りと AAB の組み立ては確かめられる）
- mapping.txt が無ければ R8 が動いていないので失敗する

成果物は `androidApp/build/outputs/bundle/release/androidApp-release.aab`。

Play へ上げる前に、同じビルドの APK を検査する（#220）。

```bash
bash scripts/ci.sh release-audit \
  androidApp/build/outputs/apk/release/androidApp-release-unsigned.apk \
  androidApp/build/outputs/mapping/release/mapping.txt
```

- 署名の4つの環境変数を渡したビルドでは、APK の名前が `androidApp-release.apk` になる。署名そのものは検査しない
- 検査は7つ。一覧は `doc/security/release-protection.md` の6節。検査ごとに `PASS <名前>` か `FAIL <名前>: <理由>` を出す
- 終了コードは、全部通れば 0、1つでも落ちれば 1、引数・APK・道具が無ければ 2
- 道具は `ANDROID_HOME` の一番新しい build-tools の `aapt2` と `zipalign`、それと `python3`。別の物を使う時は `AAPT2`・`ZIPALIGN` で渡す
- `permissions-match` が落ちたら、増えた権限の出どころを調べて `doc/android-manifest-declaration.md` に行を足し、`scripts/release-audit/expected-permissions.txt` を直す
- `page-size-16k` が落ちた時は、出力の行で直す所が分かれる。`LOAD alignment` の行なら、その `.so` を持つ依存を上げる。`BAD` の行なら、APK の詰め方なので Android Gradle Plugin の設定を見る。検査は外さない
- 検査器の試験は `bash scripts/test-release-audit.sh`（SDK の道具は偽物。`python3` は要る）。CI では `ci-contract.yml` が回す

## Emulator の各レーン

CI と同じ API 36、google_apis、x86_64 の emulator を準備する (API 35 を確かめる時は 35 の emulator)。
アプリ用の隔離 checkout を `CI_EMULATOR_APP` で指定する。
`task ci:emulator:build` はその checkout へ既存 harness を注入する。
既存 debug manifest があれば上書きせず失敗する。

作成した APK を `CI_EMULATOR_APK`、証跡先を `CI_EMULATOR_OUT` に指定する。
`task ci:emulator` は実行後に既存 evaluator で期待値を評価する。
検査途中の失敗は `SCENARIO_OUTCOME` に反映する。
実行前に今回の results.tsv を空にし、古い陰性対照を成功根拠に使わない。

修正側は `EXPECT=pass` と次の全シナリオを使う。

```text
SCENARIOS="unlocked race locked locked_screen_on snooze reboot"
```

- `snooze`: 鳴動中に1分のスヌーズを送り、止まってから約1分後にもう一度鳴って停止できるか
- `reboot`: 予約してから端末を再起動し、ロックを解除した後に時刻どおり鳴って停止できるか（ロック解除の前に鳴るかは見ない。#236）。予約を戻したのが再起動直後の張り直しである事も鳴動ログで見る。debuggable でない APK ではログを読めないので、結果に `BOOT_REARM NOT CHECKED` と残す

CI の `fix-api35` レーンは停止の4つ（`unlocked race locked locked_screen_on`）だけを回す。

陰性対照は既存の `3d106817a95987a3b22c0669f8cc6490bceb29b1` を使う。
別の隔離 checkout と APK、証跡先を指定する。
`EXPECT=stop-ui-missing SCENARIOS=unlocked` とする。
陰性対照は停止 UI 欠落を再現できた場合だけ成功となる。
修正側だけの成功を二つのレーンの成功とは扱わない。

CI の source SHA、注入済み harness、署名鍵が異なるため、
CI、emulator、FAD の APK を横断して再利用しない。
FAD 配布と iOS device sync の既存 workflow は保持する。

```bash
bash scripts/test-ci-contract.sh
```

この契約検査は `task`（go-task）の実物を使う。無い環境では、入れ方を出して非ゼロで止まる。
入れ方は次のいずれか。

- macOS: `brew install go-task`
- どの OS でも: `go install github.com/go-task/task/v3/cmd/task@latest`
- そのほか: <https://taskfile.dev/installation/>

`scripts/ci.sh`・`scripts/ios-logic-test.sh`・`scripts/ios-notify-ahead-test.sh`・`scripts/emulator/**`・`scripts/test-ci-contract.sh`・`scripts/release-audit.sh`・`scripts/release-audit/**`・`scripts/test-release-audit.sh`・`Taskfile.yml` を変える PR では、
CI の `CI contract test` workflow（`.github/workflows/ci-contract.yml`、go-task 3.40.1 を固定）が同じ検査を回す。

契約検査では Gradle、Xcode、実デバイス呼出しを代替する。
既存 harness 注入と evaluator は実際のコードを実行する。
この結果は実 SDK の build、emulator、実機、配布の成功とは区別する。

## デザイン差分のスクリーンショット

「360×740dp の emulator で撮って板と並べる」確かめ方の画像は、`.github/workflows/design_shot.yml`（`(design) screenshots at 360x740dp`）が GitHub のランナーで撮る。
手動実行か、この workflow と `scripts/design-shot/**` を変える PR（下書きを含む）で回る。

- 画像は `evidence/design-shot-<sha の先頭7文字>-<run_id>` ブランチの `evidence/design-shot/` に置かれる（同じ repo の PR と手動実行だけ）
- `evidence/design-shot-*` ブランチは自動では消えずたまるので、使い終わった物は手で消す
- 画面ごとの結果は `manifest.tsv` と job のログの末尾にある。失敗した画面は `FAIL-<名前>.png`
- `EXPECTED-FAIL` は OS の決まりで撮れない画面（ロック中の重ねた停止画面。#337 で扱う）。鳴動の通知がロック画面に出ている事を確かめた時だけ付き、job は落とさない
- 期待の文字を uiautomator の中身で確かめてから撮る。確かめられない画面は PASS にしない
- 撮り直しは手動実行の `phases` で絞る。手元の KVM のある機械では次で撮れる（`adb root` が効く google_apis の emulator を起こしておく）。端末のアプリのデータ・画面の大きさ・時計・言語を書き換えるので、使い捨ての emulator で流す。`inject.sh` が差し込んだ `androidApp/src/debug` はコミットせず、終わったら消す

```bash
bash scripts/design-shot/inject.sh "$PWD"
LC_ALL=C.UTF-8 ./gradlew :androidApp:assembleDebug
bash scripts/design-shot/run.sh androidApp/build/outputs/apk/debug/androidApp-debug.apk build/design-shot 272
python3 scripts/design-shot/test_shot.py   # 判定の部品の試験 (adb 不要)
rm -rf androidApp/src/debug                 # 差し込んだ操作口の片付け
```
