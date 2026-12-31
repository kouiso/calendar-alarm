# Google 連携の確認（OAuth verification）に出す文の下書き

最初の版から Google 連携（Android の `calendar.events.readonly`）を外さない決定（持ち主 2026-12-12）に従い、Google の OAuth 確認に要る文をここに用意する。確認の送信そのものは持ち主の手番。

## 1. スコープの理由

使うスコープは `https://www.googleapis.com/auth/calendar.events.readonly`（「すべてのカレンダーの予定の表示」）1つだけ。

### アプリが何に使うか

`androidApp/src/main/java/jp/calendaralarm/app/data/calendar/GoogleCalendarTypes.kt` の1機能だけ:

- 予定の種別（誕生日・外出中・勤務場所など Google カレンダーの正規の `eventType`）を読み、種別ごとに鳴らすかどうかを決める
- 読む項目は `iCalUID` と `eventType` の2つだけ（`fields=items(iCalUID,eventType)` を指定。タイトル・場所・参加者は読まない）
- OS のカレンダー経路（CalendarContract）には `eventType` が載らないため、この連携が種別の判定に必須

### なぜ狭いスコープでは足りないか

Calendar API の資料（「Choose Google Calendar API scopes」）で確かめた（2026-12-13）:

| 候補 | 意味 | 足りない理由 |
|---|---|---|
| `calendar.events.owned.readonly` | 自分が**所有する**カレンダーの予定だけ見える | 家族や職場の**共有カレンダー**・購読カレンダーの予定が見えなくなる。アプリは利用者のカレンダー一覧（自分の分＋共有分）を全部対象に鳴らすので、共有カレンダー上の予定で種別の判定が黙って壊れる |
| `calendar.events.freebusy` | 空き時間だけ見える | 予定の `eventType` を読めない。そもそも用途に合わない |
| `calendar.readonly` | カレンダー全体を読める | `eventType` は読めるが、カレンダーの共有設定やメタデータまで読めてしまう。予定の読み取りに限る `events.readonly` の方が狭い |
| `calendar.events` | 予定の閲覧と編集 | 書き込みは要らない |

結論: 利用者がアクセスできる全カレンダーの予定の読み取りに限る `calendar.events.readonly` が、この機能に必要な最も狭いスコープ。

## 2. ホームページとプライバシーポリシーに足す文（Google のデータの扱い）

### 日本語

> **Google カレンダーのデータの扱いについて**
>
> Calendar Alarm は、任意で行う Google 連携において、Google Calendar API から受け取ったデータを次のように扱います。
>
> - 読み取るのは予定の識別子（iCalUID）と種別（誕生日・外出中などの eventType）だけです。予定のタイトル・場所・参加者は読み取りません
> - データは予定の種別に応じてアラームを鳴らすかどうかを決めるためだけに使います
> - データはすべて端末の中だけで扱います。私たちのサーバーへの送信は行いません（そもそもサーバーを運営していません）
> - 広告の目的には使いません。第三者への販売・共有は行いません
> - 連携の認証情報は Android OS のアカウント管理に預けられ、アプリ自体は保存しません
> - 連携はいつでもアプリの設定から外せます。Google アカウントの設定画面からアクセスを取り消すこともできます
>
> 本アプリによる Google API からの情報の使用および他のアプリへの転送は、Limited Use の要件を含む Google API Services User Data Policy に従います。

### English

> **How we handle Google Calendar data**
>
> In the optional Google integration, Calendar Alarm handles data received from the Google Calendar API as follows:
>
> - We read only the event identifier (iCalUID) and the event type (eventType such as birthday or out-of-office). We do not read event titles, locations, or attendees
> - The data is used solely to decide whether the alarm rings for each event based on its type
> - All data stays on your device. We never send it to our servers — we do not operate any servers
> - We never use the data for advertising. We never sell or share it with third parties
> - Sign-in credentials are held by the Android OS account manager; the app itself does not store them
> - You can disconnect at any time in the app settings, or revoke access from your Google account settings
>
> Calendar Alarm's use and transfer of information received from Google APIs adheres to the Google API Services User Data Policy, including the Limited Use requirements.

## 3. デモ動画の台本（英語）

撮影はローカルの emulator だけで行う。stg は使わない。収録は1本の連続した操作で、2分前後を目安にする。

1. **(0:00–0:10) Home screen** — "This is Calendar Alarm, an app that rings an alarm before your calendar events."
2. **(0:10–0:25) Open the app → Settings** — "In settings, I tap 'Connect Google Calendar'."
3. **(0:25–0:45) Google sign-in sheet** — Show the account chooser and the scope consent screen. Narrate: "The app requests read-only access to events. This is the only scope it uses."
4. **(0:45–1:05) Back in the app** — The connected account appears in settings. "Once connected, the app reads only the event type of each event — such as birthdays or out-of-office."
5. **(1:05–1:30) Calendar with events** — Open the device calendar, show a test event ("Morning meeting" at a few minutes ahead). "Here is a test event I created. The app schedules an alarm for it automatically."
6. **(1:30–1:50) Alarm rings** — The alarm screen appears and rings at the event's time. "At the event time, the alarm rings and keeps ringing until I stop it." Slide to stop.
7. **(1:50–2:00) Audit log** — "Every ring is recorded in the app's log. That's all the Google integration does — read-only, on-device, nothing sent anywhere."

## 4. 確認に進む前の確認

- [ ] ホームページ（`docs/index.md`）とプライバシーポリシー（`docs/privacy/`。子 R2）に上の文が入り、公開された URL になっている
- [ ] Cloud Console の OAuth 同意画面にホームページとプライバシーポリシーの URL が入っている（持ち主）
- [ ] デモ動画を emulator で撮って、YouTube などの公開 URL にした（持ち主）
