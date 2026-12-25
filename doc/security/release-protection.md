# 配布物の守り方

Android と iOS の配布物で、何を・どこまで・どう守るかの表（#220）。2026-12-25 時点のコードで確かめた。
逆解析を完全に防ぐ事はできない。守る物を絞り、配布物に秘密を入れない事を軸にする。

この repo は公開されている。鍵の値・指紋・取り出し方・再現の手順・見つけた弱点の詳細はここに書かない（7節）。

## 1. 守る物

| 守る物 | 置き場 | 誰が読めるか | 漏れた時に起きる事 |
|---|---|---|---|
| 署名の鍵（Android のアップロード鍵、Apple の証明書と秘密鍵） | Android はビルドの時に環境変数で渡す。repo には無い。Apple は証明書用の別の repo（fastlane match が暗号化して置く）と、ビルドする Mac のキーチェーン | 持ち主と、持ち主が渡したビルド環境 | 他人が持ち主の名前で更新を上げたり、本物に見える版を作ったりする恐れがある。鍵の取り替えが要る |
| API の鍵（OpenRouter） | ビルドする人の手元の環境変数か Gradle の引数。repo には無い | 鍵を渡した本人。鍵を入れて作った配布物を持つ人も読める | 他人の利用が持ち主の請求に乗る。鍵を無効にして作り直す |
| 利用者の端末の中のデータ（予定・設定・鳴動の記録・Google のトークン） | アプリ専用の領域。Google のトークンはアプリの保存領域に書かず、使う時に Google Play 開発者サービスから受け取る | 端末の利用者。バックアップを有効にした人は、その人自身のバックアップ先にも入る | 予定の題や場所から利用者の行動が分かる |

## 2. 守らない物

- ソースと画面の作り。repo が公開なので、難読化しても隠せない
- OAuth のクライアント ID。アプリは公開クライアントで、ID は公開してよい値。クライアントの秘密は使っていない

## 3. 配布の経路

| 経路 | 署名 | R8 | debuggable | 配布先 |
|---|---|---|---|---|
| Android の配布テスト（`.github/workflows/fad.yml`） | debug 鍵 | なし | はい | Firebase App Distribution。受け取る人は持ち主1人 |
| iOS の配布テスト（`fad.yml` と `fastlane/Fastfile` の `fad`） | ad-hoc | 対象外（Release 構成） | いいえ（未確認。#220 の子 G4 で IPA を見る） | Firebase App Distribution。受け取る人は持ち主1人 |
| iOS の TestFlight（`fastlane/Fastfile` の `testflight_upload`。手元の Mac） | App Store | 対象外（Release 構成） | いいえ（未確認。同上） | App Store Connect。テスターへの配布と審査への送信はしない |
| Android の Play（`scripts/ci.sh android-release`。手元） | アップロード鍵。4つの環境変数がそろった時だけ | あり | いいえ | 持ち主が Play Console へ上げる。上げる workflow はまだ無い |

ほかに、持ち主の実機へ入れるための手元の ad-hoc の IPA（`fastlane/Fastfile` の `adhoc_local`）がある。

## 4. 今の守り方

### Android

- release は R8（縮小・難読化・最適化）を通す。公開 repo なので中身を隠す効き目は無く、狙いは大きさと速さ（`androidApp/build.gradle.kts`）
- R8 を通した版でも鳴動と停止が動く事を、PR の emulator の試験（`fix-minified`）で見る
- release は debuggable でない。試験用の操作口は CI の中だけで差し込み、repo のビルドには入らない（`scripts/emulator/inject_harness.sh`）
- release の AI の鍵は、環境変数や引数で渡されても空に固定する。鍵が要る印刷の受け口も release では無効にする（`androidApp/build.gradle.kts`）
- アプリ自身の部品で、外から呼べる物は5つ（ライブラリが足す物は別。合成後の manifest で見る）。通知の読み取りと印刷の受け口は OS だけが持つ権限で守る。再起動と時刻変更の受け口は、受けた合図が決めた物かを確かめる。共有の受け口（`MainActivity`）は本文を 6000 字で切る
- 通信先は全部 `https://`
- ログ（`Log.w`・`Log.e`）に出すのは固定の文・予約の ID・例外。トークンを渡している所は無い
- Google の設定ファイルを入れたビルドでは、例外を Crashlytics へ送る
- 端末のバックアップは有効。通知の内容の印と、止めた後の確認待ちの2つはバックアップから外す（`res/xml/backup_rules.xml`・`data_extraction_rules.xml`）

### iOS

- 配布は Release 構成（`fastlane/Fastfile`）
- 本体・ウィジェット・共有拡張のコードに `print`・`NSLog`・`os_log`・`Logger` は 0 件
- 権利の宣言は3つとも App Group だけ
- AI の鍵の既定は空。配布の lane は鍵を渡していない（`iosApp/project.yml`）
- IPA の中身の検査は未実施（#220 の子 G4。Mac が要る）

### 難読化の対応表と dSYM

どちらも repo と CI の成果物に置かない。Android の対応表（mapping.txt）は AAB に入って Play Console へ渡る。iOS の dSYM は TestFlight へ上げる IPA と、作った Mac に残る（未確認。#220 の子 G4 で見る）。

## 5. 入れない物と理由

改ざん・root・jailbreak・デバッガの検出と、証明書の固定は入れない。
このアプリには守るべきサーバー側の権限が無く、検出しても守れる物が増えない。正常な利用者のアラームが鳴らなくなる恐れだけが残る。

使える仕組みを公式の文書で確かめた結果（2026-12-25）:

| 仕組み | 検出できる事 | 検出した時に取れる動き | 正常な利用者に当たる害 |
|---|---|---|---|
| Android の APK の署名の照合 | 入っている版の署名が期待した物と違う事 | アプリの中で機能を止める。改ざんした版は照合ごと外せる | 署名の鍵を替えた時に、期待する値の更新が漏れると正しい版が止まる |
| [Play Integrity](https://developer.android.com/google/play/integrity/overview) | Google Play が知っている版か、認定された端末か、Play から入れた利用者か | 自前のサーバーが判定を読み、要求を許す・制限する・断る | Play 以外から入れた版や認定外の端末が外れる。判定に通信が要る |
| [App Attest](https://developer.apple.com/documentation/devicecheck/establishing-your-app-s-integrity)（iOS） | サーバーへの要求が、改変されていない本物のアプリから来たか。OS が破られた端末を確実には見分けられない | 自前のサーバーが証明を確かめ、要求を断る | 使えない端末がある。初めの証明に Apple のサーバーとの通信が要る |
| [DeviceCheck](https://developer.apple.com/documentation/devicecheck)（iOS） | 改ざんは直接には分からない。端末ごとに2ビットの印を Apple に置ける | 自前のサーバーが印を読み書きし、印の付いた端末を制限する | 端末が別の人に渡っても印が残る。戻すのは開発者の仕事になる |

下の3つは、どれも判定する自前のサーバーが前提になる。このアプリにはそのサーバーが無い。
アプリの中だけの検査は、改変されたアプリが結果を偽れる（Apple の App Attest の文書も同じ事を書いている）。
AI を配る時は鍵をサーバー側に置く。その時に Play Integrity と App Attest を考え直す。

## 6. 配布の前の検査

`scripts/release-audit.sh` が release の APK と mapping.txt を見る。1つでも落ちたら終了コードは 1。使い方は `doc/ci-local.md` の「release の配布物」。

| 検査 | 確かめる事 |
|---|---|
| `not-debuggable` | debuggable でない |
| `target-sdk` | 対象の SDK が `gradle/libs.versions.toml` と同じ |
| `no-test-harness` | 試験用の操作口が入っていない |
| `no-embedded-ai-key` | AI の鍵の形をした文字が、APK のどのファイルにも無い |
| `r8-ran` | R8 が動いた。mapping.txt の番号（`pg_map_id`）が dex の中の番号と同じ |
| `page-size-16k` | 圧縮していない `.so` が APK の中で 16 KB の境目に並んでいる。64 bit の `.so` の中の区切りも 16 KB で割り切れる |
| `permissions-match` | 求める権限が `scripts/release-audit/expected-permissions.txt` と同じ |

2026-12-25 に署名なしの release の APK で流し、7つとも通った。

残り: Play 用の workflow（`play_bundle.yml`。#212 の子 D）はまだ無い。作る時に、成果物を残す前にこの検査を必ず通す。それまでは手元で AAB を作るたびに流す。

## 7. 弱点を見つけた時

1. 詳しい中身は issue・PR・この repo の文書に書かない
2. この repo の GitHub の Security → Advisories に下書き（Draft security advisory）を作り、そこに書く
3. 直す issue には「守る物」と「直す所」だけを書く
