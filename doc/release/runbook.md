# 公開の手順書（runbook）

最初の公開と、その後のパッチの版を出す手順。#210 の詳細設計（子 R4）に従って作った。提出・公開・審査への送信・Cloud Console の操作は持ち主の手番。

## 1. 版

- 版の付け方は `メジャー.マイナー.パッチ`。最初の公開は `1.0.0`（Android）と `1.0`（iOS）
- 不具合だけの直しはパッチを上げる
- Android の versionCode は `10000 + 連番`（#212 の決めた事 5）。`-PversionCode` で渡す
- iOS のビルド番号は UTC の `date -u +%y%m%d%H%M` の10桁（例 `2611161200`。#214 の決めた事 3）。同じ版と番号は TestFlight に2回上げられないので、必ず増えるこの形を使う

## 2. 出す前

- `doc/release/release-gate.md` の判定表で、出す OS の「止める」が 0 件であること
- #421（実機・emulator・配布でしか確かめられない確認の一覧）のその OS の行が全部合格であること
- ストアの今の決まりを一次資料で読み直し、読んだ日を書く
- 国・価格・広告の有無を持ち主に見せる（既定: 日本だけ・無料・広告なし）
- この条件は、製品版を申請する前に満たす。クローズドテストを始める条件は `play-console.md` の 10（未決定）

## 3. 出す手順（Android）

1. 手元で `./gradlew :androidApp:bundleRelease`（署名の4つの環境変数と `-PversionCode`・`-PversionName` を渡す。子 D の入口）を回して AAB を作る。GitHub Actions の「Store build」（手動）でも作れる。アップロード鍵の secret が無い時は署名なしになる。成果物は1日で消えるので、その日のうちに落とす
2. 成果物の AAB を持ち主が Play Console の内部テストへ上げる。最初の1回は、上げた後に Play Console の「アプリの署名」の SHA-1 で、Google Cloud に `com.calendar_alarm.app` の Android 用 OAuth クライアントを作る。無いと、設定の Google 連携はアカウントを選んでも何も起きない（連携を使わなければ影響しない）
3. 内部テストの版を実機に入れて確かめる（#421 の release の版の行）
4. 最初の公開だけ: 個人のアカウントで 2023-11-13 より後に作った物なら、クローズドテストを12人以上で14日間続ける。内部テストに入れた人は、先に内部テストを抜けてから参加してもらう（`play-console.md` の 10）。始める時期は 10 を見る（未決定）
5. 4 をした時だけ: 12人以上がテストに参加したままのうちに製品版の利用を申請し、審査に通るのを待つ（ふつう7日以内。長引くことや、テストの続きを求められることがある）
6. 持ち主の承認
7. 持ち主が製品版へ進める

## 4. 出す手順（iOS）

#214 の子 I3 の順どおり:

1. GitHub Actions の「Store build」の `ios-check` で今の登録を見て、`ios-register` で3つの App ID を作る。持ち主が Apple Developer の画面で App Group（`group.com.calendar-alarm.app`）を3つの App ID に割り当て、App Store Connect にアプリ（`com.calendar-alarm.app`）を登録する（この2つは API ではできない）。その後、`ios-profile` で App Store 用の証明書と3つの profile を保管庫に作る
2. Mac で `fastlane ios testflight_upload build_number:$(date -u +%y%m%d%H%M) upload:false` を流して IPA を作る。GitHub Actions の「Store build」の `ios-ipa` でも作れる（成果物は1日で消える）
3. IPA の中身を確かめる
4. TestFlight へ上げる
5. TestFlight の版を実機で確かめる
6. 持ち主が申請する

### ID を変えた後、FAD の配布を戻す（1回だけ）

ID は Android が `com.calendar_alarm.app`、iOS が `com.calendar-alarm.app`（Apple の ID には下線を使えない）。

`fad.yml` は、アプリの ID から Firebase のアプリを探し、Android の `google-services.json` もその場で取る。人が入れ替える secret は無い（使うのは前からある `FIREBASE_TOKEN` だけ）。両方のアプリは 2026-12-31 に Firebase へ登録済み。

Android は、そのまま `fad.yml` を手で動かせば配れる。

FAD の版で設定の Google 連携を使うには、`com.calendar_alarm.app` と固定の debug 鍵の SHA-1 で、Android 用 OAuth クライアントが別に要る（ストアの版とは署名が違う）。2026-12-31 の時点で `calendar-alarm-kouiso` にはクライアントが1つも無い。無くても予定のアラームは鳴り、種類はタイトルから推測する。

iOS は、次が済むまで通らない。

1. 「Store build」の `ios-register` を動かし、App Group を3つの App ID に割り当てる（4 の 1）
2. `fad.yml` の iOS を手で1回動かす。それまでに `ios-device-sync.yml` が見つけた端末は、自動では配り直されない

### 前の版が入っている端末

ID が違うので、前の版（iPhone の `com.calendaralarm.ios`、Android の FAD 版 `com.calendaralarm`）とは別のアプリとして入る。設定と記録は移らない。両方あると同じ予定で2回鳴る。

1. 新しい版を入れ、カレンダー・通知・アラームを許可する
2. 設定の「テストで鳴らす（10秒後）」で、新しい版が鳴る事を確かめる
3. 前の版で自分で足したアラーム（予定から作られていない物）と、変えてある設定を、新しい版で作り直す。前の版を消すと戻せない
4. 前の版を消す

Android の FAD 版とストアの版は、ID が同じで署名が違う。入れ替える時は、先に入っている方を消す。

## 5. 出した後に不具合が出た

- 症状の表（`release-gate.md`）で段を決める
- 「止める」なら: 直す PR → パッチの版 → 同じ手順で出す
- Play は段階的な公開を止められる。App Store は版を取り下げられる

## 6. 問い合わせ

- 窓口はこの repo の [GitHub の issue](https://github.com/kouiso/calendar-alarm/issues)
- 受けたら bug の issue にし、判定表に行を足す

## 7. 見張り

- Play Console の Android vitals と App Store Connect のクラッシュの画面を使う（Crashlytics が動くのは `google-services.json` を入れて組む FAD の Android 版だけ。ストアの版には入れない）
- 出した後の1週間は毎日見る
