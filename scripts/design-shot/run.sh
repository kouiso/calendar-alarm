#!/usr/bin/env bash
# 360x740dp の emulator で画面を撮る。design_shot.yml から呼ばれる。
#
#   run.sh <apk> <out_dir> <phase>...
#     205 222 272 280 288 290 293 333 338 340 342 350 352 354 407 408 416 367 337 : API 35 で撮る (205・222・293・367・337 は鳴らすので最後に置く)
#     350-api32               : 正確なアラームの許可が欠ける列 (API 32 だけで起きる)
#     352-api32               : 3ボタンの後ろの帯をアプリが塗る版 (API 34 以下)
#   環境変数 PHASES_ONLY (空白区切り) があれば、その中の phase だけを撮る。
#
# どの画面も、uiautomator の中身が期待どおりと確かめてから撮る。
# 結果: <out_dir>/manifest.tsv (name<TAB>PASS|FAIL<TAB>理由)。失敗した画面は FAIL-<name>.png。
# 1 つでも FAIL なら exit 1。
# pipefail は使わない: grep -q が先に終わると書く側が SIGPIPE で失敗し、在る物を無いと読む
set -u

usage="usage: run.sh <apk> <out_dir> <phase>..."
APK=${1:?$usage}
OUT=${2:?$usage}
shift 2
[ $# -gt 0 ] || { echo "$usage" >&2; exit 2; }
# 手動実行の入力の打ち間違いを、何も撮らずに成功にしない
read -r -d '' -a ONLY <<< "${PHASES_ONLY:-}"
for phase in "$@" ${ONLY[@]+"${ONLY[@]}"}; do
  case "$phase" in
    205 | 222 | 272 | 280 | 288 | 290 | 293 | 333 | 338 | 340 | 342 | 350 | 350-api32 | 352 | 352-api32 | 354 | 367 | 407 | 408 | 416 | 337) ;;
    *) echo "unknown phase: $phase" >&2; exit 2 ;;
  esac
done

HERE=$(cd "$(dirname "$0")" && pwd)
SHOT=(python3 "$HERE/shot.py")
# E2E の判定の小道具を読むだけで使う (応答なしダイアログ・重ねた窓の数)
EMU=(python3 "$HERE/../emulator/emu_check.py")
PKG=com.calendaralarm
RECEIVER="$PKG/.designshot.DesignShotReceiver"
SLIDE_DESC="スライドして停止"
PIN=1111

mkdir -p "$OUT"
: > "$OUT/manifest.tsv"

log() { echo "[$(date -u +%H:%M:%S)] $*" >&2; }
sh_() { adb shell "$@" 2>&1 | tr -d '\r'; }

record() {
  printf '%s\t%s\t%s\n' "$1" "$2" "$3" >> "$OUT/manifest.tsv"
  log "RESULT $1: $2 $3"
}

# ---------- 画面 ----------

ui_dump() {
  local dst=$1 _ xy
  for _ in 1 2 3 4; do
    adb shell rm -f /sdcard/ui.xml >/dev/null 2>&1
    if sh_ uiautomator dump --windows /sdcard/ui.xml | grep -q "dumped to" ||
      sh_ uiautomator dump /sdcard/ui.xml | grep -q "dumped to"; then
      if adb pull /sdcard/ui.xml "$dst" >/dev/null 2>&1; then
        # 他アプリの「応答なし」は閉じて取り直す。自アプリの物は閉じない
        if xy=$("${EMU[@]}" anr-wait "$dst" "Calendar Alarm"); then
          # shellcheck disable=SC2086
          sh_ input tap $xy >/dev/null
          sleep 2
          continue
        fi
        return 0
      fi
    fi
    sleep 1
  done
  rm -f "$dst"
  return 1
}

crash_report() {
  adb logcat -d -b crash 2>/dev/null | grep -q "Process: $PKG" || return 0
  echo "--- crash log ($PKG)"
  adb logcat -d -b crash 2>/dev/null | grep -A40 "FATAL EXCEPTION" | tail -60
}

# 撮る前に追加で確かめる関数の名前。shot の reason に理由を入れて非ゼロを返すと失敗にする
PRECHECK=""
# 鳴動の画面で見えていた窓。manifest に添える
WINDOW_STATE=""
# 失敗の理由に添える注記
NOTE=""

# shot <name> <待つ秒数> <shot.py check の引数>...
shot() {
  local name=$1 limit=$2 xml deadline reason="ui dump failed" ok=0
  shift 2
  WINDOW_STATE=""
  xml="$OUT/$name.xml"
  deadline=$((SECONDS + limit))
  while :; do
    if ui_dump "$xml" && reason=$("${SHOT[@]}" check "$xml" "$@"); then
      # 画面の切り替わりの途中を撮らないよう、1秒後にもう一度確かめる
      sleep 1
      if ui_dump "$xml" && reason=$("${SHOT[@]}" check "$xml" "$@"); then
        if [ -z "$PRECHECK" ] || "$PRECHECK"; then
          ok=1
          break
        fi
      fi
    fi
    [ "$SECONDS" -lt "$deadline" ] || break
    sleep 1
  done
  if [ "$ok" = 1 ] && adb exec-out screencap -p > "$OUT/$name.png" && [ -s "$OUT/$name.png" ]; then
    record "$name" PASS "$NOTE${WINDOW_STATE:+ $WINDOW_STATE}"
    return 0
  fi
  [ "$ok" = 1 ] && reason="screencap failed"
  adb exec-out screencap -p > "$OUT/FAIL-$name.png" 2>/dev/null
  [ -f "$xml" ] && mv "$xml" "$OUT/FAIL-$name.xml"
  record "$name" FAIL "${reason}${NOTE:+ ($NOTE)}${WINDOW_STATE:+ $WINDOW_STATE}"
  if [ -f "$OUT/FAIL-$name.xml" ]; then
    echo "--- visible texts at $name"
    "${SHOT[@]}" texts "$OUT/FAIL-$name.xml"
  fi
  crash_report
  return 1
}

# 撮る前の段で失敗した画面を記録し、その時の画面を残す
fail_shot() {
  adb exec-out screencap -p > "$OUT/FAIL-$1.png" 2>/dev/null
  record "$1" FAIL "$2"
}

# tap <文字か content-desc> [--below <文字>]  複数あれば一番下の物 (下タブ・予定の行) か、--below の下で一番近い物を押す
tap() {
  local xy deadline=$((SECONDS + 15))
  while :; do
    if ui_dump "$OUT/.tap.xml" && xy=$("${SHOT[@]}" center "$OUT/.tap.xml" "$@"); then
      # shellcheck disable=SC2086
      sh_ input tap $xy >/dev/null
      sleep 2
      return 0
    fi
    [ "$SECONDS" -lt "$deadline" ] || break
    sleep 1
  done
  log "tap target not found: $*"
  return 1
}

# 撮影の前の待ち。結果は記録しない
wait_for() {
  local query=$1 deadline=$((SECONDS + $2))
  while :; do
    ui_dump "$OUT/.wait.xml" && "${SHOT[@]}" check "$OUT/.wait.xml" --expect "$query" >/dev/null && return 0
    [ "$SECONDS" -lt "$deadline" ] || return 1
    sleep 1
  done
}

scroll_to_end() {
  local prev="" now i
  for i in $(seq 1 25); do
    sh_ input swipe 540 1600 540 500 200 >/dev/null
    sleep 1
    ui_dump "$OUT/.scroll.xml" || continue
    now=$("${SHOT[@]}" signature "$OUT/.scroll.xml")
    [ "$now" = "$prev" ] && return 0
    prev=$now
  done
  log "scroll did not settle after $i swipes"
  return 1
}

# 文字が画面の上から6割に入るまで送る (その下に出る物も下タブに隠れないように)
scroll_to() {
  local xy i prev="" now
  for i in $(seq 1 25); do
    if ui_dump "$OUT/.scroll.xml" && xy=$("${SHOT[@]}" center "$OUT/.scroll.xml" "$1"); then
      now=$("${SHOT[@]}" signature "$OUT/.scroll.xml")
      # 短い画面では、下の端まで送っても上から6割に入らない
      if [ "${xy#* }" -le 1300 ] || [ "$now" = "$prev" ]; then return 0; fi
      prev=$now
    fi
    # はじいて行き過ぎないよう、ゆっくり送る
    sh_ input swipe 540 1500 540 900 1200 >/dev/null
    sleep 1
  done
  log "not reached by scrolling: $1 ($i swipes)"
  return 1
}

# ---------- 端末 ----------

wait_boot() {
  local deadline=$((SECONDS + 240))
  adb wait-for-device
  until [ "$(sh_ getprop sys.boot_completed)" = 1 ] && sh_ pm path android | grep -q '^package:'; do
    [ "$SECONDS" -lt "$deadline" ] || { log "boot did not complete"; return 1; }
    sleep 3
  done
  sleep 10
}

unlock_screen() {
  sh_ input keyevent KEYCODE_WAKEUP >/dev/null
  sleep 1
  sh_ wm dismiss-keyguard >/dev/null
  sleep 1
}

set_locale() {
  local locale=$1 config attempt
  for attempt in 1 2 3; do
    sh_ setprop persist.sys.locale "$locale" >/dev/null
    sh_ settings put system system_locales "$locale" >/dev/null
    # WHY: 設定は最大2秒遅れてディスクへ書かれる。書かれる前に止めると、前の言語のまま起動する
    sleep 5
    sh_ setprop sys.boot_completed 0 >/dev/null
    sh_ stop >/dev/null
    sh_ start >/dev/null
    wait_boot
    unlock_screen
    config=$(sh_ am get-config | head -1)
    log "locale=$locale attempt=$attempt config=$config"
    case "$config" in *[-\ ]"${locale%-*}-r${locale#*-}-"*) return 0 ;; esac
  done
  record "locale-$locale" FAIL "the device did not switch to $locale"
  return 1
}

night() { sh_ cmd uimode night "$1" >/dev/null; sleep 2; }
font_scale() { sh_ settings put system font_scale "$1" >/dev/null; sleep 2; }
theme_name() { [ "$1" = yes ] && echo dark || echo light; }

appop() {
  # 版によって uid ごとの指定が優先するので、両方に書く
  sh_ appops set --uid "$PKG" "$1" "$2" >/dev/null
  sh_ appops set "$PKG" "$1" "$2" >/dev/null
}

reset_app() {
  sh_ am force-stop "$PKG" >/dev/null
  sh_ pm clear "$PKG" >/dev/null
  drop_account design
}

drop_account() {
  sh_ content delete --uri "'content://com.android.calendar/calendars?caller_is_syncadapter=true&account_name=$1&account_type=LOCAL'" \
    --where "\"account_name='$1'\"" >/dev/null
}

grant() { sh_ pm grant "$PKG" "android.permission.$1" >/dev/null; }

grant_all() {
  grant READ_CALENDAR
  grant WRITE_CALENDAR
  grant POST_NOTIFICATIONS
  appop SCHEDULE_EXACT_ALARM allow
  appop USE_FULL_SCREEN_INTENT allow
}

# harness <ACTION> <am の extra>...  結果の data を出す
harness() {
  local action=$1 out
  shift
  out=$(sh_ am broadcast --include-stopped-packages -n "$RECEIVER" -a "com.calendaralarm.designshot.$action" "$@")
  if ! grep -q "result=1," <<< "$out"; then
    log "harness $action failed: $out"
    return 1
  fi
  sed -n 's/.*result=1, data="\([^"]*\)".*/\1/p' <<< "$out"
}

launch() {
  sh_ am force-stop "$PKG" >/dev/null
  sh_ am start -W -n "$PKG/.MainActivity" >/dev/null
  sleep 3
}

# new_calendar [名前] [色] [アカウント]  CALENDAR_ID に入れる
new_calendar() {
  local name=${1:-design} color=${2:--7686920} account=${3:-design}
  sh_ "content insert --uri 'content://com.android.calendar/calendars?caller_is_syncadapter=true&account_name=$account&account_type=LOCAL' \
    --bind account_name:s:$account --bind account_type:s:LOCAL --bind name:s:$name --bind calendar_displayName:s:$name \
    --bind calendar_color:i:$color --bind calendar_access_level:i:700 --bind ownerAccount:s:$account --bind visible:i:1 --bind sync_events:i:1"
  CALENDAR_ID=$(sh_ content query --uri content://com.android.calendar/calendars --projection _id:name |
    sed -n 's/.*_id=\([0-9]*\), name='"$name"'$/\1/p' | tail -1)
  [ -n "$CALENDAR_ID" ] || log "calendar was not created"
}

# event <題> <開始ms> <終了ms> [場所]
event() {
  sh_ "content insert --uri content://com.android.calendar/events --bind calendar_id:i:${CALENDAR_ID:-0} \
    --bind title:s:$1 --bind dtstart:l:$2 --bind dtend:l:$3 --bind eventTimezone:s:Asia/Tokyo ${4:+--bind eventLocation:s:$4}"
}

allday() {
  sh_ "content insert --uri content://com.android.calendar/events --bind calendar_id:i:${CALENDAR_ID:-0} \
    --bind title:s:$1 --bind dtstart:l:$2 --bind dtend:l:$3 --bind allDay:i:1 --bind eventTimezone:s:UTC"
}

# ---------- #272 全ミュートの帯 ----------

mute_setup() {
  reset_app
  grant_all
  new_calendar
  event 定例 "$D1_0900" "$D1_1000"
  harness ALARM --ei hour 7 --ei minute 0 --es label 起床 >/dev/null
  harness MUTE --ez on true >/dev/null
  launch
}

phase_272() {
  night yes
  mute_setup
  shot mute-agenda-ja 30 --expect すべてのアラームをミュート中です --expect 解除 --expect 定例
  tap アラーム
  shot mute-alarms-ja 20 --expect すべてのアラームをミュート中です --expect 解除 --expect ミュート中 --expect 7:00 --forbid "re:次 .*"
  tap 解除
  shot mute-after-unmute-ja 20 --expect "次 明日 7:00" --forbid すべてのアラームをミュート中です --forbid ミュート中 --forbid 解除
  set_locale en-US || return
  mute_setup
  tap Alarms
  shot mute-alarms-en 20 --expect "All alarms are muted" --expect Unmute --expect Muted --expect "7:00 AM"
  set_locale ja-JP || exit 1
}

# ---------- #280 次に鳴る日時 ----------

toast_shown() {
  # 時刻と AM/PM の間の U+202F・U+00A0 は普通の空白として比べる (shot.py と同じ)
  sh_ dumpsys notification | LC_ALL=C sed 's/\xe2\x80\xaf/ /g; s/\xc2\xa0/ /g' |
    grep -F "TextToastRecord{" | grep -F ":$PKG/" | grep -qF " text=$1 "
}

# save_notice <name> <開く行の時刻> <保存の文字> <知らせの文>  編集の画面で保存し、知らせが出ている間に撮る
save_notice() {
  local name=$1 row=$2 save=$3 text=$4 xy deadline
  if ! tap "$row" || ! scroll_to_end || ! xy=$("${SHOT[@]}" center "$OUT/.scroll.xml" "$save"); then
    fail_shot "$name" "the save button was not reached"
    return
  fi
  # shellcheck disable=SC2086
  sh_ input tap $xy >/dev/null
  # WHY: Toast は uiautomator の中身に出ないので、OS の知らせの列で確かめる
  deadline=$((SECONDS + 15))
  until toast_shown "$text"; do
    if [ "$SECONDS" -ge "$deadline" ]; then
      sh_ dumpsys notification | grep -A5 "Toast Queue" > "$OUT/FAIL-$name.txt"
      fail_shot "$name" "no toast: $text"
      return
    fi
  done
  sleep 1
  if ! adb exec-out screencap -p > "$OUT/$name.png" || [ ! -s "$OUT/$name.png" ]; then
    fail_shot "$name" "screencap failed"
    return
  fi
  if toast_shown "$text"; then
    record "$name" PASS "$text"
  else
    record "$name" FAIL "the toast was gone when the screen was captured: $text"
  fi
  # WHY: 前の知らせが残っている間に次を撮ると、どちらの知らせか分からない
  sleep 4
}

# WHY: 端末の時計は 8 時台。60分以内の過去は保存の直後に鳴るので、それより前の 6 時台だけを使う
phase_280() {
  local mode monthly weekday day name=next280-emu
  local weekdays=(日 月 火 水 木 金 土)
  reset_app
  grant_all
  monthly=$(date -d "$(sh_ date +%Y-%m-15) +1 month" +%Y-%m-%d)
  weekday=${weekdays[$(date -d "$monthly" +%w)]}
  day=$(date -d "$monthly" +%-m/%-d)
  harness ALARM --ei hour 6 --ei minute 0 --es label 一回 >/dev/null
  harness ALARM --ei hour 6 --ei minute 10 --es label 毎月の分 --es monthlyFrom "$monthly" >/dev/null
  harness ALARM --ei hour 6 --ei minute 20 --es label 切った分 --ez enabled false >/dev/null
  for mode in no yes; do
    night "$mode"
    launch
    tap アラーム
    shot "$name-list-$(theme_name "$mode")" 20 --expect "次 明日 6:00" --expect "次 $day($weekday) 6:10" \
      --expect 6:20 --forbid 're:次 .*6:20'
  done
  save_notice "$name-saved-once" 6:00 保存 "明日 6:00 に鳴ります"
  save_notice "$name-saved-monthly" 6:10 保存 "$day($weekday) 6:10 に鳴ります"
  save_notice "$name-saved-off" 6:20 保存 "保存しました。このアラームはオフです"
  harness MUTE --ez on true >/dev/null
  save_notice "$name-saved-muted" 6:00 保存 "保存しました。すべてのアラームをミュート中なので鳴りません"
  # NOTE: 文は出ていれば PASS になる。Android は文字の Toast を2行で切るので、「鳴りません」まで見えるかは写真で見る
  font_scale 2.0
  save_notice "$name-saved-muted-large" 6:00 保存 "保存しました。すべてのアラームをミュート中なので鳴りません"
  font_scale 1.0
  harness MUTE --ez on false >/dev/null
  set_locale en-US || return
  launch
  tap Alarms
  shot "$name-list-en" 20 --expect "Next tomorrow 6:00 AM" --expect 're:Next (Sun|Mon|Tue|Wed|Thu|Fri|Sat), \d+/\d+ 6:10 AM'
  save_notice "$name-saved-once-en" "6:00 AM" Save "Rings tomorrow at 6:00 AM"
  set_locale ja-JP || exit 1
  reset_app
}

# ---------- #288 設定の画面の日本語と英語 ----------

# open_section <設定のタブ> <入口>  設定のトップの入口を押し、その画面を開く (#211)
open_section() {
  local first=鳴らす時刻
  [ "$1" = Settings ] && first="Ring times"
  launch
  tap "$1"
  # WHY: 「カレンダー」は上の点検の行にも出る。入口の並びまで送ってから探す
  scroll_to "$first"
  scroll_to "$2"
  tap "$2"
}

# settings_pages <名前> <最初に出る文字> <shot の引数>...  開いている画面を上から下まで1画面ずつ撮る。送っても変わらなくなったら終わり
settings_pages() {
  local name=$1 first=$2 page prev="" now
  shift 2
  if ! wait_for "$first" 15; then
    fail_shot "$name-01" "'$first' was not found"
    return 1
  fi
  for page in $(seq -w 1 20); do
    # 1画面に収まる時に同じ絵を2枚撮らないよう、送る前の中身も覚える
    ui_dump "$OUT/.scroll.xml" && prev=$("${SHOT[@]}" signature "$OUT/.scroll.xml")
    shot "$name-$page" 15 "$@" || return 1
    # WHY: はじいて行き過ぎないよう、ゆっくり送る
    sh_ input swipe 540 1750 540 450 1500 >/dev/null
    sleep 1
    ui_dump "$OUT/.scroll.xml" || continue
    now=$("${SHOT[@]}" signature "$OUT/.scroll.xml")
    [ "$now" = "$prev" ] && return 0
  done
  fail_shot "$name-end" "the end of the screen was not reached in $page pages"
}

# section_pages <名前の頭> <設定のタブ> <戻るの読み上げ> <鍵|入口|中の文字>... [-- <shot の引数>...]  入口の先の画面を全部撮る
section_pages() {
  local prefix=$1 tab=$2 back=$3 entry key title inside
  local entries=()
  shift 3
  while [ $# -gt 0 ] && [ "$1" != -- ]; do
    entries+=("$1")
    shift
  done
  [ $# -gt 0 ] && shift
  for entry in "${entries[@]}"; do
    IFS='|' read -r key title inside <<< "$entry"
    open_section "$tab" "$title"
    settings_pages "$prefix-$key" "$inside" --expect "$title" --expect "$back" "$@"
  done
}

SECTIONS_JA=(
  "ring-times|鳴らす時刻|このアプリで足す時刻"
  "ring-actions|鳴らし方|予定の開始"
  "ring-targets|鳴らす予定|どの返事の招待を鳴らすか"
  "calendars|カレンダー|今すぐ取り込み直す"
  "snooze|スヌーズ|いつものスヌーズ"
  "sound|音|アラーム音: 標準"
  "appearance|見た目|背景画像"
  "notification-alarm|通知アラーム|＋ルール"
)
SECTIONS_EN=(
  "ring-times|Ring times|Times added by this app"
  "ring-actions|How it rings|Event start"
  "ring-targets|Which events ring|Which invitations ring, by your reply"
  "calendars|Calendars|Import again now"
  "snooze|Snooze|Usual snooze"
  "sound|Sound|Alarm sound: default"
  "appearance|Appearance|Background image"
  "notification-alarm|Notification alarms|+ Rule"
)

# ring_times_shot <name> <設定のタブ> <入口> <見出し> <押す札> <shot の引数>...  「鳴らす時刻」で札を押し、設定の先頭に出る例を撮る (#313)
ring_times_shot() {
  local name=$1 tab=$2 entry=$3 heading=$4 chip=$5
  shift 5
  open_section "$tab" "$entry"
  scroll_to "$heading"
  tap "$chip" --below "$heading"
  launch
  tap "$tab"
  shot "$name" 15 "$@"
}

phase_288() {
  local japanese='re:(?s).*[ぁ-んァ-ヶ一-龠].*'
  reset_app
  grant_all
  new_calendar work
  night yes
  launch
  tap 設定
  settings_pages settings288-emu-ja-dark-top 鳴る時刻 --expect 設定
  section_pages settings211-emu-ja-dark 設定 戻る "${SECTIONS_JA[@]}"
  night no
  launch
  tap 設定
  # NOTE: 入口の先は日本語をダーク、英語をライトで撮る。両方の組み合わせを撮ると35分の打ち切りに当たる
  settings_pages settings288-emu-ja 鳴る時刻 --expect 設定
  ring_times_shot settings313-emu-ja-at-start 設定 鳴らす時刻 予定ごとに1つ 開始時 \
    --expect "8:55 に鳴る（Google）・9:00 に鳴る（アプリ・予定）"

  set_locale en-US || return
  launch
  tap Settings
  settings_pages settings288-emu-en "When it rings" --expect Settings --forbid "$japanese"
  section_pages settings211-emu-en Settings Back "${SECTIONS_EN[@]}" -- --forbid "$japanese"
  ring_times_shot settings313-emu-en-at-start Settings "Ring times" "One per event" "At start" \
    --expect "Rings at 8:55 AM (Google) · Rings at 9:00 AM (App, Event)" --forbid "$japanese"
  launch
  tap Settings
  scroll_to "See all"
  tap "See all"
  shot settings288-emu-en-dialog-history 15 --expect "Ring history" --expect "No records yet" --expect Close --forbid "$japanese"
  tap Close
  open_section Settings Calendars
  scroll_to work
  tap work
  shot settings288-emu-en-calendar-row 15 --expect "Default (At start)" --expect "5 min before" --forbid "$japanese"
  scroll_to "About importing"
  tap "About importing"
  shot settings288-emu-en-dialog-help 15 --expect 're:Calendars of the accounts(.|\n)*' --forbid "$japanese"
  tap Close
  open_section Settings "Ring times"
  scroll_to "Add to every event (any number)"
  tap Add --below "Add to every event (any number)"
  shot settings288-emu-en-dialog-extra 15 --expect "Extra reminder" --expect Hours --forbid "$japanese"
  tap Cancel
  ring_times_shot settings313-emu-en-same-time Settings "Ring times" "One per event" "5 min before" \
    --expect "Rings at 8:55 AM (App, Google) · Event at 9:00 AM" --forbid "$japanese"
  font_scale 2.0
  launch
  tap Settings
  shot settings288-emu-en-large-top 15 --expect "When it rings" --forbid "$japanese"
  scroll_to Snooze
  shot settings288-emu-en-large-entries 15 --expect Snooze --forbid "$japanese"
  tap Snooze
  scroll_to "Again at 6:40 AM"
  shot settings288-emu-en-large 15 --expect "Rings at 6:30 AM, then snooze" --expect "Again at 6:40 AM" --forbid "$japanese"
  font_scale 1.0
  set_locale ja-JP || exit 1
  reset_app
}

# ---------- #290 予定の画面の日本語と英語 ----------

# search_shot <name> <検索の印> <shot の引数>...  どの予定にも当たらない文字で絞り込んで撮る
search_shot() {
  local name=$1 icon=$2 xy
  shift 2
  if ! wait_for "$icon" 20 || ! xy=$("${SHOT[@]}" center "$OUT/.wait.xml" "$icon"); then
    fail_shot "$name" "the search button was not found"
    return
  fi
  # shellcheck disable=SC2086
  sh_ input tap $xy >/dev/null
  sleep 2
  # NOTE: 絞り込みの欄は文字で探せないので、検索の印から測る (印の下半分 22 + 間 12 + 欄の上半分 28 = 62dp)
  sh_ input tap 400 "$((${xy#* } + 186))" >/dev/null
  sleep 1
  sh_ input text zzz >/dev/null
  sleep 1
  # WHY: キーボードが出ていない時に戻るを押すと、アプリが閉じる
  if sh_ dumpsys input_method | grep -q "mInputShown=true"; then sh_ input keyevent KEYCODE_BACK >/dev/null; fi
  shot "$name" 15 "$@"
}

# 日本語は 338・407・408 でも撮るので、ここではそこに無い検索だけを撮る
phase_290() {
  local name=strings290-emu week='(Sun|Mon|Tue|Wed|Thu|Fri|Sat)' japanese='re:(?s).*[ぁ-んァ-ヶ一-龠].*'
  night no
  reset_app
  grant_all
  launch
  search_shot "$name-ja-search" 予定を検索 --expect 該当する予定はありません --expect クリア

  set_locale en-US || return
  launch
  shot "$name-en-empty" 30 --expect "No events in the next 2 weeks" --expect "Next alarm" --expect None \
    --expect 're:Add events to your calendar .*' --forbid "$japanese"
  search_shot "$name-en-search" "Search events" --expect "No matching events" --expect Clear --forbid "$japanese"

  new_calendar work
  harness CALENDAR_MINUTES --es id "$CALENDAR_ID" --ei minutes 10 >/dev/null
  allday offsite "$D0_ALLDAY" "$D0_ALLDAY_END"
  event gym "$((D0_0900 + 32400000))" "$((D0_0900 + 36000000))"
  event standup "$D1_0900" "$D1_1000" Tokyo
  harness SHOW --ez weeks true --ez next true >/dev/null
  launch
  shot "$name-en-list" 30 --expect Today --expect Tomorrow --expect "All day" --expect "10 min before" --expect "re:Week \d+" \
    --expect "re:$week, \d+/\d+" --expect "Ring for standup" --expect 're:Ringing status: .*' --forbid "$japanese"
  tap standup
  shot "$name-en-detail" 15 --expect Location --expect "Notify only" --expect "Don't ring" --expect "At start" \
    --expect "30 min before" --expect "+5 min before" --expect "re:$week, \d+/\d+  9:00 AM–10:00 AM  work" --forbid "Reset to default" --forbid "$japanese"
  tap "Notify only"
  tap standup
  shot "$name-en-detail-override" 15 --expect "Reset to default" --forbid "$japanese"
  launch
  tap "3 days"
  shot "$name-en-three-days" 20 --expect "re:\d+ $week" --expect standup --forbid Today --forbid "$japanese"
  tap Month
  shot "$name-en-month" 20 --expect Sun --expect Sat --forbid "$japanese"
  tap Timeline
  shot "$name-en-day" 20 --expect 're:Now \d{1,2}:\d\d [AP]M' --forbid "$japanese"

  # WHY: 許可が足りないと起動した時に許可を頼む面が重なるので、「Later」で閉じてから撮る
  harness MISSED --es label wakeup >/dev/null
  appop USE_FULL_SCREEN_INTENT deny
  launch
  tap Later
  shot "$name-en-banners" 20 --expect "1 permission is missing. Alarms may not ring or stop" --expect Fix \
    --expect "1 alarm could not ring in the last 24 hours" --expect "See why" --forbid "$japanese"
  appop USE_FULL_SCREEN_INTENT allow
  set_locale ja-JP || exit 1
  reset_app
}

# ---------- #333 鳴らない理由 ----------

# invite_declined <題> <開始ms> <終了ms>  別の人が作り、自分が辞退した予定
invite_declined() {
  local id
  sh_ "content insert --uri 'content://com.android.calendar/events?caller_is_syncadapter=true&account_name=design&account_type=LOCAL' \
    --bind calendar_id:i:${CALENDAR_ID:-0} --bind title:s:$1 --bind dtstart:l:$2 --bind dtend:l:$3 \
    --bind eventTimezone:s:Asia/Tokyo --bind organizer:s:host@example.com --bind hasAttendeeData:i:1"
  id=$(sh_ content query --uri content://com.android.calendar/events --projection _id --where "\"calendar_id=${CALENDAR_ID:-0}\"" |
    sed -n 's/.*_id=\([0-9]*\).*/\1/p' | tail -1)
  # NOTE: 自分 (カレンダーの持ち主) の返事を入れると、provider が予定の selfAttendeeStatus を書き直す。2 は辞退
  sh_ "content insert --uri content://com.android.calendar/attendees --bind event_id:i:${id:-0} --bind attendeeEmail:s:design \
    --bind attendeeRelationship:i:1 --bind attendeeType:i:1 --bind attendeeStatus:i:2"
}

phase_333() {
  local mode
  reset_app
  grant_all
  new_calendar
  invite_declined 会議 "$D0_0900" "$D0_1000"
  new_calendar muted
  event 定例 "$D1_0900" "$D1_1000"
  harness CALENDAR_OFF --es id "$CALENDAR_ID" >/dev/null
  for mode in yes no; do
    night "$mode"
    launch
    shot "design333-emu-reasons-$(theme_name "$mode")" 30 --expect 会議 --expect 定例 \
      --expect 招待の返事で対象外 --expect カレンダーが鳴らさない設定 --forbid design --forbid muted
  done
}

# ---------- #338 予定の画面 ----------

# 板の見本の4件。何分前は、カレンダーごとの設定で決める
agenda_board_events() {
  new_calendar 仕事
  harness CALENDAR_MINUTES --es id "$CALENDAR_ID" --ei minutes 10 >/dev/null
  event 定例ミーティング "$D0_0900" "$D0_1000" 会議室A
  allday 出張 "$D1_ALLDAY" "$D1_ALLDAY_END"
  new_calendar プライベート -744523
  harness CALENDAR_MINUTES --es id "$CALENDAR_ID" --ei minutes 30 >/dev/null
  event 歯医者 "$((D0_0900 + 16200000))" "$((D0_0900 + 18000000))"
  new_calendar 趣味 -7941433
  event ジム "$((D0_0900 + 32400000))" "$((D0_0900 + 36000000))"
}

# agenda_shots <板の列> <shot の引数>...  開き直して、ダークとライトで撮る。AGENDA_TAPS を順に押してから撮る
AGENDA_TAPS=()
agenda_shots() {
  local col=$1 mode theme label
  shift
  for mode in yes no; do
    theme=$(theme_name "$mode")
    night "$mode"
    launch
    for label in ${AGENDA_TAPS[@]+"${AGENDA_TAPS[@]}"}; do tap "$label"; done
    shot "design338-emu-$col-$theme" 20 "$@"
  done
  AGENDA_TAPS=()
}

phase_338() {
  local missed="直近24時間に鳴らせなかったアラームが1件あります"
  reset_app
  grant_all
  agenda_shots home-3 --expect この先2週間の予定はありません --expect なし

  agenda_board_events
  # 予定の詳細で札を押すと、その場で保存して面が閉じる。次に開くと札が選ばれ「既定に戻す」が出る
  launch
  tap 10分前
  tap +5分前
  agenda_shots home-1 --expect "10分前 +1" --expect 30分前 --expect 歯医者 --expect ジム --expect 今日 --expect 次のアラーム \
    --expect 8:50 --forbid 既定に戻す --forbid "$missed"
  # NOTE: 題は上の「次のアラーム」にも出るので、行にしか無い札を押す
  AGENDA_TAPS=("10分前 +1")
  agenda_shots home-4 --expect 会議室A --expect 鳴らさない --expect 1時間前 --expect +5分前 --expect 既定に戻す
  AGENDA_TAPS=(3日)
  agenda_shots views-1 --expect 歯医者 --expect 出張 --expect 're:\d{1,2}\(.\)' --forbid 今日
  AGENDA_TAPS=(月)
  agenda_shots views-2 --expect 日 --expect 土 --expect "10分前 +1"
  AGENDA_TAPS=(時間軸)
  agenda_shots views-3 --expect 09:00 --expect 're:今 \d\d:\d\d' --expect 9:00〜10:00

  tap 一覧
  tap 歯医者
  tap 通知のみ
  AGENDA_TAPS=(歯医者)
  agenda_shots p142-1 --expect 通知のみ --expect 30分前 --expect 既定に戻す

  # WHY: 許可が足りないと起動した時に許可を頼む面が重なるので、「あとで」で閉じてから撮る
  harness MISSED --es label 起床 >/dev/null
  agenda_shots p153-3 --expect "$missed" --expect 原因を見る --expect 定例ミーティング --forbid 直す
  appop USE_FULL_SCREEN_INTENT deny
  AGENDA_TAPS=(あとで)
  agenda_shots home-2 --expect "$missed" --expect 許可が1つ足りません。鳴らない・止められないことがあります \
    --expect 直す --expect 原因を見る --expect 定例ミーティング
  appop USE_FULL_SCREEN_INTENT allow

  # 週番号は、週の違う2日が並ぶ予定で撮る
  reset_app
  grant_all
  new_calendar 仕事
  event 定例ミーティング "$D0_0900" "$D0_1000"
  event 定例 "$((D0_0900 + 604800000))" "$((D0_1000 + 604800000))"
  harness SHOW --ez weeks true --ez next true >/dev/null
  agenda_shots p151-2 --expect 次のアラーム --expect 定例 --expect 're:第\d+週'
  harness SHOW --ez weeks false --ez next false >/dev/null
  agenda_shots p151-3 --expect 定例 --forbid 次のアラーム --forbid 're:第\d+週'
  # 鳴る前に予約を消す
  reset_app
}

# ---------- #340 アラームの一覧と編集 ----------

# WHY: 端末の時計は 8:00 なので、8:30 が今日の曜日に当たっても鳴らないよう、休止日を今日にする
phase_340() {
  local mode theme today name=design340-emu-alarms
  reset_app
  grant_all
  today=$(sh_ date +%Y-%m-%d)
  harness ALARM --ei hour 7 --ei minute 0 --es label 起床 --es days 12345 >/dev/null
  harness ALARM --ei hour 8 --ei minute 30 --es label ゴミ出し --es days 25 --es skip "$today" >/dev/null
  harness ALARM --ei hour 22 --ei minute 30 --es label 薬 --ez enabled false >/dev/null
  for mode in yes no; do
    theme=$(theme_name "$mode")
    night "$mode"
    launch
    tap アラーム
    shot "$name-list-$theme" 20 --expect 're:次のアラーム .* 起床' --expect "毎週 月火水木金" --expect 're:次 (明日|\d+/\d+\(.\)) 7:00' \
      --expect "休止 1" --expect 're:次 (明日|\d+/\d+\(.\)) 8:30' --expect 22:30 --expect 1回のみ --expect アラーム追加
    tap 8:30
    shot "$name-edit-$theme" 20 --expect アラーム編集 --expect ゴミ出し --expect 曜日 --expect 毎月 --forbid タイマー
    # NOTE: 時計の形は板と違い縦に長い (#317) ので、下の面と保存は送ってから撮る
    scroll_to_end
    shot "$name-edit-bottom-$theme" 15 --expect 火 --expect 休止日 --expect 're:\d+/\d+' --expect 10分 \
      --expect ロック解除まで鳴らさない --expect 保存 --forbid タイマー
  done
  reset_app
}

# ---------- #342 タイマーとストップウォッチ ----------

# 動いている間は画面が変わり続けて uiautomator が中身を取れないので、押す場所は始める前に全部読む
stopwatch_two_laps() {
  local start lap
  wait_for リセット 15 || return 1
  start=$("${SHOT[@]}" center "$OUT/.wait.xml" 開始) && lap=$("${SHOT[@]}" center "$OUT/.wait.xml" ラップ) || return 1
  # shellcheck disable=SC2086
  {
    sh_ input tap $start
    sleep 2
    sh_ input tap $lap
    sleep 2
    sh_ input tap $lap
    sleep 1
    sh_ input tap $start
  } >/dev/null
  sleep 1
}

alarm_clock() {
  sh_ dumpsys alarm > "$OUT/.alarm.txt"
  "${SHOT[@]}" alarm-clock "$OUT/.alarm.txt"
}

# 分を回して選び、開始で予約され、キャンセルで消える事を見る。鳴る前に必ず消すので音は出ない
timer_reservation() {
  local name=design342-emu-reservation five start chip at minutes rc
  launch
  tap タイマー
  if ! wait_for "ゆで卵 5分" 15 || ! five=$("${SHOT[@]}" center "$OUT/.wait.xml" 5) ||
    ! start=$("${SHOT[@]}" center "$OUT/.wait.xml" 開始) || ! chip=$("${SHOT[@]}" center "$OUT/.wait.xml" "ゆで卵 5分"); then
    fail_shot "$name" "the timer tab did not open"
    return
  fi
  rc=0
  alarm_clock >/dev/null || rc=$?
  if [ "$rc" -ne 1 ]; then
    fail_shot "$name" "another alarm is already reserved, or the alarm dump is unreadable (rc $rc)"
    return
  fi
  sh_ input swipe "${five% *}" "${five#* }" "${five% *}" "$((${five#* } - 120))" 800 >/dev/null
  sleep 2
  # shellcheck disable=SC2086
  sh_ input tap $start >/dev/null
  sleep 2
  if ! at=$(alarm_clock); then
    grep -A8 "Next alarm clock information" "$OUT/.alarm.txt" > "$OUT/FAIL-$name.txt"
    fail_shot "$name" "no reservation after start"
  else
    minutes=$(((at - $(sh_ date +%s) * 1000 + 30000) / 60000))
    adb exec-out screencap -p > "$OUT/$name.png"
    # キャンセルは、止まっている時の札の行と同じ高さに幅いっぱいで出る
    sh_ input tap 540 "${chip#* }" >/dev/null
    sleep 2
    rc=0
    alarm_clock >/dev/null || rc=$?
    if [ "$minutes" -le 5 ] || [ "$minutes" -gt 90 ]; then
      record "$name" FAIL "reserved $minutes min ahead, expected 6-90 (the wheel was turned from 5)"
    elif [ "$rc" -ne 1 ]; then
      record "$name" FAIL "the reservation is still there after cancel, or the alarm dump is unreadable (rc $rc)"
    else
      record "$name" PASS "reserved $minutes min ahead by the wheel, gone after cancel"
    fi
  fi
}

phase_342() {
  local mode theme
  reset_app
  grant_all
  for mode in yes no; do
    theme=$(theme_name "$mode")
    night "$mode"
    launch
    tap タイマー
    shot "design342-emu-timer-$theme" 20 --expect "ゆで卵 5分" --expect 4 --expect 5 --expect 6 --timer-button
    tap ストップウォッチ
    if stopwatch_two_laps; then
      shot "design342-emu-stopwatch-$theme" 15 --expect 開始 --expect リセット \
        --expect 're:ラップ 2: \d+:\d\d\.\d\d' --expect 're:ラップ 1: \d+:\d\d\.\d\d' --forbid 停止
    else
      fail_shot "design342-emu-stopwatch-$theme" "the stopwatch did not open"
    fi
  done
  timer_reservation
  # 途中で失敗しても予約を残さない
  reset_app
}

# ---------- #350 許可を頼む画面 ----------

# 今出ている面をダークとライトで撮る。面の状態は作り直しをまたいで残る
ask_shots() {
  local col=$1 mode
  shift
  for mode in yes no; do
    night "$mode"
    shot "ask-$col-$(theme_name "$mode")" 20 "$@"
  done
  night yes
}

ask_fresh() {
  night yes
  reset_app
}

phase_350() {
  ask_fresh
  launch
  ask_shots col1 --expect 予定に合わせて、前もって鳴らすために --expect 許可する --expect あとで

  ask_fresh
  grant READ_CALENDAR
  launch
  ask_shots col2 --expect 鳴ったことを知らせるために --expect 許可する --expect あとで

  ask_fresh
  grant READ_CALENDAR
  grant POST_NOTIFICATIONS
  appop USE_FULL_SCREEN_INTENT deny
  launch
  ask_shots col4 --expect 鳴った時に、すぐ止められるように --expect 設定でオンにする --expect あとで

  # 列6: ボタンで設定を開き、最後の許可を入れて戻る
  tap 設定でオンにする
  appop USE_FULL_SCREEN_INTENT allow
  sh_ input keyevent KEYCODE_BACK >/dev/null
  sleep 3
  ask_shots col6 --expect これで、鳴ってすぐ止められる --expect 10秒後に鳴らしてみる --expect 閉じる
}

phase_350_api32() {
  ask_fresh
  grant READ_CALENDAR
  appop SCHEDULE_EXACT_ALARM deny
  launch
  ask_shots col3 --expect 時刻ちょうどに鳴らすために --expect 設定でオンにする --expect あとで

  # 列5: 設定を開いて、オンにせずに戻る
  tap 設定でオンにする
  sh_ input keyevent KEYCODE_BACK >/dev/null
  sleep 3
  ask_shots col5 --expect まだオフのまま --expect もう一度設定を開く --expect あとで
}

# ---------- #352 下タブ ----------

# tab_shot <name> <経路> <下タブの名前>
tab_shot() {
  local name=$1 route=$2 label=$3
  local args=(--expect 予定 --expect アラーム --expect タイマー --expect 設定 --expect "$(tab_marker "$route")")
  case "$route" in
    agenda) args+=(--expect 定例) ;;
    timer) args+=(--timer-button) ;;
  esac
  tap "$label"
  shot "$name" 15 "${args[@]}"
}

TABS=(agenda:予定 alarms:アラーム timer:タイマー settings:設定)

# そのタブにしか無い物
tab_marker() {
  case "$1" in
    agenda) echo 予定を検索 ;;
    alarms) echo アラーム追加 ;;
    timer) echo ストップウォッチ ;;
    settings) echo 鳴動の状態 ;;
  esac
}

# 端末のナビゲーションの方式 (3ボタン=0、ジェスチャー=2)。切り替わらないまま撮らないよう確かめる
check_nav() {
  local mode
  mode=$(sh_ settings get secure navigation_mode)
  [ "$mode" = "$1" ] && return 0
  reason="navigation_mode is $mode, expected $1"
  return 1
}
want_gesture() { check_nav 2; }
want_three_button() { check_nav 0; }

phase_352() {
  local mode t route label day from to i theme
  reset_app
  grant_all
  new_calendar
  for day in 0 1 2 3 4 5 6; do
    from="D${day}_0900" to="D${day}_1000"
    event 定例 "${!from}" "${!to}"
  done
  # WHY: 端末は8時台なので、7:30 は保存した直後に鳴り、鳴動の画面が下タブを隠す (60分以内の過去は今すぐ鳴る)
  for i in 0 2 3 4 5 6; do
    harness ALARM --ei hour $((6 + i)) --ei minute 30 --es label "朝$i" >/dev/null
  done
  sh_ cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural >/dev/null
  sleep 3
  PRECHECK=want_gesture
  for mode in yes no; do
    theme=$(theme_name "$mode")
    night "$mode"
    launch
    for t in "${TABS[@]}"; do
      route=${t%%:*} label=${t#*:}
      tab_shot "tab-$route-$theme" "$route" "$label"
    done
  done
  night yes
  launch
  for t in "${TABS[@]}"; do
    route=${t%%:*} label=${t#*:}
    tap "$label"
    # 別のタブの下端を撮らないよう、送る前にそのタブに居る事を確かめる
    if ! wait_for "$(tab_marker "$route")" 10; then
      fail_shot "tab-$route-bottom-dark" "the $route tab did not open"
    elif ! scroll_to_end; then
      fail_shot "tab-$route-bottom-dark" "scroll did not settle"
    elif [ "$route" = timer ]; then
      shot "tab-$route-bottom-dark" 15 --above-tab-bar --timer-button
    else
      shot "tab-$route-bottom-dark" 15 --above-tab-bar
    fi
  done
  three_button_shots
}

# 3ボタンの後ろの帯は、API 34 以下はアプリが色を渡し、35 以上は透明。両方の道をダークとライトで撮る
three_button_shots() {
  local mode t route label theme
  sh_ cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.threebutton >/dev/null
  sleep 5
  PRECHECK=want_three_button
  NOTE="three-button navigation"
  for mode in yes no; do
    theme=$(theme_name "$mode")
    night "$mode"
    launch
    for t in "${TABS[@]}"; do
      route=${t%%:*} label=${t#*:}
      tab_shot "tab-$route-3button-$theme" "$route" "$label"
    done
  done
  NOTE="" PRECHECK=""
  sh_ cmd overlay enable-exclusive --category com.android.internal.systemui.navbar.gestural >/dev/null
  sleep 5
}

phase_352_api32() {
  reset_app
  grant_all
  new_calendar
  event 定例 "$D0_0900" "$D0_1000"
  three_button_shots
}

# ---------- #354 トラブルシューティング ----------

# WHY: 要対応の行は、開いた後に全画面の通知の許可を外して「再チェック」で出す (先に外すと、起動した時に許可を頼む面が重なる)
phase_354() {
  local mode theme name=design354-emu-trouble
  reset_app
  grant_all
  for mode in yes no; do
    theme=$(theme_name "$mode")
    appop USE_FULL_SCREEN_INTENT allow
    night "$mode"
    launch
    tap 設定
    scroll_to トラブルシューティング
    tap トラブルシューティング
    shot "$name-1-top-$theme" 20 --expect 再チェック --expect カレンダー権限あり --expect 通知が有効です \
      --expect OK --expect 参考 --expect 設定を開く --forbid 要対応 --forbid タイマー
    appop USE_FULL_SCREEN_INTENT deny
    tap 再チェック
    scroll_to 全画面アラーム通知が許可されていません
    shot "$name-2-action-$theme" 15 --expect 全画面アラーム通知が許可されていません --expect 要対応 --expect 設定を開く \
      --expect おやすみモード中にアラーム可能
    scroll_to_end
    shot "$name-2-bottom-$theme" 15 --expect 再チェック --expect フルスクリーン通知を強制する --expect 記録を共有 --forbid タイマー
    appop USE_FULL_SCREEN_INTENT allow
    launch
    tap 設定
    scroll_to "権限の一覧を開く（全部許可・項目ごとに切替）"
    tap "権限の一覧を開く（全部許可・項目ごとに切替）"
    shot "design409-emu-permissions-$theme" 15 --expect 権限 --expect 正確なアラーム --forbid タイマー
    # WHY: 足りない許可がある時の画面。先に外すと起動した時に許可を頼む面が重なるので、設定を開いてから外す (#403)
    launch
    tap 設定
    appop USE_FULL_SCREEN_INTENT deny
    scroll_to "権限の一覧を開く（全部許可・項目ごとに切替）"
    tap "権限の一覧を開く（全部許可・項目ごとに切替）"
    shot "design403-emu-permissions-missing-$theme" 15 --expect 権限 --expect 未許可 --forbid タイマー
  done
  appop USE_FULL_SCREEN_INTENT allow
}

# ---------- #407 3日・月・時間軸・天気カード ----------

phase_407() {
  local mode theme failed="" forecast='re:東京・\d\d:\d\d の予報'
  reset_app
  grant_all
  new_calendar
  # 「東京」は地点検索がそのままでは0件なので、「東京都」で探し直す所 (#500) も通る
  event 定例 "$D0_0900" "$D0_1000" 東京
  allday 出張 "$D0_ALLDAY" "$D0_ALLDAY_END"
  harness WEATHER --es location 東京 >/dev/null
  for mode in yes no; do
    theme=$(theme_name "$mode")
    night "$mode"
    launch
    tap 3日
    # 曜日つきの日だけの見出しは3日表示にしか無い。「今日」と「~終了時刻」は一覧にしか無い
    shot "design407-emu-views-1-$theme" 20 --expect 定例 --expect 出張 --expect 're:\d{1,2}\(.\)' \
      --forbid 今日 --forbid 're:~\d{1,2}:\d\d'
    tap 月
    shot "design407-emu-views-2-$theme" 20 --expect 日 --expect 土
    tap 時間軸
    # 今日の時間軸は今の時刻の近くまで送られて開くので、終日の「出張」は上に隠れる
    shot "design407-emu-views-3-$theme" 20 --expect 定例 --expect 09:00
    open_weather_event "$forecast"
    shot "design407-emu-home-4-weather-$theme" 10 --expect 定例 --expect 東京 --expect "$forecast" || failed=yes
    NOTE=""
  done
  [ -z "$failed" ] || diagnose_weather
}

# open_weather_event <天気のカードに出る文字>  予定「定例」の詳細を開き、天気が出るまで待つ
open_weather_event() {
  local try=0 left deadline=$((SECONDS + 120))
  launch
  tap 定例
  # 天気は面を開いた時に1回だけ取りに行くので、出なければアプリを開き直して取り直す (4回まで、合わせて2分以内)
  until wait_for "$1" 15; do
    left=$((deadline - SECONDS))
    if [ "$try" -ge 4 ] || [ "$left" -le 25 ]; then
      NOTE="weather card did not load after $try retries (needs network)"
      return
    fi
    try=$((try + 1))
    launch
    tap 定例
  done
}

# 天気が出ない原因の切り分け。ログに書くだけで結果は変えない (天気は本物を取りに行く)
diagnose_weather() {
  local host
  for host in geocoding-api.open-meteo.com api.open-meteo.com; do
    # 0 か 124 (つながった後、相手が黙っていて timeout) なら届いている
    log "weather diagnosis: nc $host:443 rc=$(sh_ "timeout 8 nc -w 5 $host 443 </dev/null >/dev/null 2>&1; echo \$?")"
  done
}

# ---------- #408 日付の見出しと予定がない画面 ----------

phase_408() {
  local mode
  reset_app
  grant_all
  new_calendar
  allday 出張 "$D0_ALLDAY" "$D0_ALLDAY_END"
  allday 定例 "$D1_ALLDAY" "$D1_ALLDAY_END"
  for mode in yes no; do
    night "$mode"
    launch
    shot "design408-emu-home-1-headers-$(theme_name "$mode")" 30 --expect 今日 --expect 明日 --expect 出張 --expect 定例
  done
  sh_ content delete --uri content://com.android.calendar/events --where "\"calendar_id=${CALENDAR_ID:-0}\"" >/dev/null
  for mode in yes no; do
    night "$mode"
    launch
    shot "design408-emu-home-3-empty-$(theme_name "$mode")" 30 --expect この先2週間の予定はありません --forbid 出張
  done
}

# ---------- #416 音のファイルを続けて読めない時の知らせ ----------

# 音のファイルを選ぶ標準の画面を止める・戻す。止めている間は harness の DesignShotPicker が代わりに答える
system_picker() {
  local pkg
  for pkg in com.google.android.documentsui com.android.documentsui; do
    sh_ pm path "$pkg" | grep -q '^package:' || continue
    if [ "$1" = off ]; then
      sh_ pm disable-user --user 0 "$pkg" >/dev/null
    else
      sh_ pm enable --user 0 "$pkg" >/dev/null
    fi
  done
}

phase_416() {
  local mode theme picker banner="音声への継続アクセスを取得できませんでした。端末に保存したファイルを選び直してください。"
  reset_app
  grant_all
  system_picker off
  picker=$(sh_ "cmd package resolve-activity --brief -a android.intent.action.OPEN_DOCUMENT -c android.intent.category.DEFAULT -t '*/*'" | tail -1)
  for mode in yes no; do
    theme=$(theme_name "$mode")
    if [[ $picker != "$PKG/"*DesignShotPicker ]]; then
      fail_shot "design416-emu-sound-failed-$theme" "the picker is '$picker', not the harness"
      continue
    fi
    night "$mode"
    open_section 設定 音
    scroll_to "アラーム音: 標準"
    tap 選ぶ --below "アラーム音: 標準"
    shot "design416-emu-sound-failed-$theme" 15 --expect "$banner" --expect "アラーム音: 標準" --forbid 標準に戻す
    # 「標準に戻す」は音を選んである時だけ出るので、選んだ状態にしてから押し、知らせが消えるのを見る
    harness SOUND --es uri content://media/external/audio/media/1 >/dev/null
    tap 標準に戻す
    shot "design416-emu-sound-reset-$theme" 15 --expect "アラーム音: 標準" --forbid "$banner" --forbid 標準に戻す
  done
  system_picker on
}

# ---------- #337 鳴動画面と重ねて出す停止画面 ----------

wakefulness() { sh_ dumpsys power | sed -n 's/^ *mWakefulness=//p' | head -1; }

service_alive() { sh_ dumpsys activity services "$PKG" | grep -q "engine.AlarmService"; }

wait_fire() {
  local deadline=$((SECONDS + $1))
  until service_alive; do
    [ "$SECONDS" -lt "$deadline" ] || return 1
    sleep 1
  done
}

# 起動直後は音の一覧の登録が済んでおらず鳴らせないので、走査の完了を待つ (run_scenarios.sh と同じ印)
wait_media_scan() {
  local deadline=$((SECONDS + 90))
  until adb logcat -d 2>/dev/null | grep -qE 'Scanned internal due to REASON_MOUNTED, found [1-9][0-9]* items'; do
    [ "$SECONDS" -lt "$deadline" ] || { log "media scan not seen; continuing"; return 0; }
    sleep 5
  done
}

# 他アプリを前面にする。設定アプリは重ねた窓を隠すことがあるので、隠すなら次の候補にする
FG_PKG=""
open_other_app() {
  local pkg top
  for pkg in com.android.settings com.google.android.deskclock com.google.android.contacts \
    com.google.android.documentsui com.android.documentsui com.android.chrome; do
    sh_ pm path "$pkg" | grep -q '^package:' || continue
    sh_ pm grant "$pkg" android.permission.POST_NOTIFICATIONS >/dev/null
    if [ "$pkg" = com.android.settings ]; then
      sh_ am start -W -a android.settings.SETTINGS >/dev/null
    else
      sh_ monkey -p "$pkg" -c android.intent.category.LAUNCHER 1 >/dev/null
    fi
    sleep 5
    top=$(sh_ dumpsys activity activities | grep -m1 topResumedActivity)
    grep -q " $pkg/" <<< "$top" || continue
    sh_ dumpsys window windows > "$OUT/.fg.window.txt"
    if [ -z "$("${EMU[@]}" hiding-windows "$OUT/.fg.window.txt")" ]; then
      FG_PKG=$pkg
      return 0
    fi
    log "$pkg hides third-party overlays; trying the next app"
    sh_ input keyevent KEYCODE_HOME >/dev/null
  done
  FG_PKG=none
  return 1
}

# 2種類の窓のうち、画面に出ているのがねらいの方かを確かめる。重ねた窓はアプリの窓より常に上に出る
check_window() {
  local want=$1 overlays resumed=no top=none
  sh_ dumpsys window windows > "$OUT/.ring.window.txt"
  overlays=$("${EMU[@]}" overlay "$OUT/.ring.window.txt" "$PKG")
  sh_ dumpsys activity activities | grep -qE "(topResumedActivity|ResumedActivity).*engine\.RingingActivity" && resumed=yes
  if [ "${overlays:-0}" != 0 ]; then top=overlay; elif [ "$resumed" = yes ]; then top=activity; fi
  WINDOW_STATE="top=$top overlay_windows=$overlays ringing_activity_resumed=$resumed"
  if [ "$top" != "$want" ] || { [ "$want" = overlay ] && [ "$resumed" = yes ]; }; then
    reason="wrong window: wanted $want"
    return 1
  fi
}
want_activity() { check_window activity; }
want_overlay() { check_window overlay; }

# ring_shot <name> <activity|overlay> <locked|app> <test|event>
# overlay は全画面の通知の許可を外して鳴らす。ロック中はその時も、アプリが鳴動画面を直接開く (#432)
ring_shot() {
  local name=$1 ui=$2 where=$3 kind=$4 want=$2 awake id title=テスト鳴動 starts=まもなく開始 startsIn=0 lock=""
  if [ "$kind" = event ]; then title=定例 starts='re:\d+分後に開始' startsIn=10; fi
  unlock_screen
  # 開いた事のある画面が残ると、そこから鳴動画面が開いて重ねた窓が畳まれる
  sh_ am force-stop "$PKG" >/dev/null
  if [ "$ui" = activity ]; then
    appop USE_FULL_SCREEN_INTENT allow
  else
    appop USE_FULL_SCREEN_INTENT deny
  fi
  appop SYSTEM_ALERT_WINDOW allow
  NOTE=""
  if [ "$where" = app ]; then
    if ! open_other_app; then
      record "$name" FAIL "no other app could be brought to the front without hiding overlays"
      sh_ input keyevent KEYCODE_HOME >/dev/null
      return 1
    fi
    NOTE="other app: $FG_PKG"
  else
    want=activity
    NOTE="full_screen_intent=$([ "$ui" = activity ] && echo allow || echo deny)"
    sh_ locksettings set-pin "$PIN" | grep -q "Pin set to" || lock="set-pin failed"
  fi
  if ! id=$(harness SCHEDULE --ei seconds 25 --ei startsIn "$startsIn" --es label "$title"); then
    record "$name" FAIL "could not schedule the ring"
  else
    if [ "$where" = locked ]; then
      sh_ svc power stayon false >/dev/null
      sh_ input keyevent KEYCODE_SLEEP >/dev/null
      sleep 3
      awake=$(wakefulness)
      case "$awake" in Asleep | Dozing) ;; *) lock="the screen was not off before the ring ($awake)" ;; esac
    fi
    if ! wait_fire 100; then
      record "$name" FAIL "alarm service did not start"
    else
      sleep 5
      if [ "$where" = locked ]; then
        # 点けるのはアプリの仕事なので、ここでは点けずに確かめる (#432)
        awake=$awake-to-$(wakefulness)
        NOTE="$NOTE screen=$awake"
        [ "${awake##*-}" = Awake ] || lock="the ring did not turn the screen on ($awake)"
        sh_ dumpsys window | grep -q "isKeyguardShowing=true" || lock="keyguard not showing"
      elif [ "$ui" = activity ]; then
        # ロック解除中は全画面の通知が画面を開かないので、通知を押した時と同じ画面を開く (adb root)
        sh_ am start -n "$PKG/.engine.RingingActivity" --es instance_id "$id" >/dev/null
        sleep 3
      fi
      if [ -n "$lock" ]; then
        record "$name" FAIL "$lock"
      else
        PRECHECK="want_$want"
        shot "$name" 25 --expect "$SLIDE_DESC" --expect "$title" --expect "$starts" \
          --expect "re:スヌーズ \d+分" --expect "re:\d+月\d+日 \(.\)"
        if [ "$where" = app ]; then
          tap "スヌーズ時間を選ぶ"
          shot "$name-choose" 15 --expect "$SLIDE_DESC" --expect "$title" --expect "スヌーズ時間を選ぶ" --expect "+15分"
        fi
        PRECHECK=""
        sh_ dumpsys window windows | grep -E "Window #[0-9]+ .*$PKG|ty=APPLICATION_OVERLAY" > "$OUT/$name.window.txt"
      fi
    fi
    harness DISMISS --es id "$id" >/dev/null
    sleep 3
  fi
  service_alive && sh_ am force-stop "$PKG" >/dev/null
  if [ "$where" = locked ]; then
    sh_ input keyevent KEYCODE_WAKEUP >/dev/null
    sh_ locksettings clear --old "$PIN" >/dev/null
    sh_ svc power stayon true >/dev/null
  fi
  unlock_screen
  sh_ input keyevent KEYCODE_HOME >/dev/null
  NOTE=""
}

phase_337() {
  local ui
  night yes
  reset_app
  grant_all
  harness THEME --es id forest >/dev/null
  launch
  sh_ input keyevent KEYCODE_HOME >/dev/null
  wait_media_scan
  for ui in activity overlay; do ring_shot "ring337-test-locked-$ui" "$ui" locked test; done
  for ui in activity overlay; do ring_shot "ring337-test-app-$ui" "$ui" app test; done
  for ui in activity overlay; do ring_shot "ring337-event-locked-$ui" "$ui" locked event; done
}

# open_ringing <name> <題>  鳴らして鳴動画面を開く。撮った後に close_ringing で止める。開けなければ失敗を記録する
RING_ID=""
open_ringing() {
  RING_ID=""
  sh_ am force-stop "$PKG" >/dev/null
  sh_ input keyevent KEYCODE_HOME >/dev/null
  if ! RING_ID=$(harness SCHEDULE --ei seconds 20 --es label "$2"); then
    fail_shot "$1" "could not schedule the ring"
    return 1
  fi
  if ! wait_fire 100; then
    fail_shot "$1" "alarm service did not start"
    return 1
  fi
  sleep 5
  sh_ am start -n "$PKG/.engine.RingingActivity" --es instance_id "$RING_ID" >/dev/null
  PRECHECK=want_activity
}

close_ringing() {
  PRECHECK=""
  harness DISMISS --es id "$RING_ID" >/dev/null
  sleep 3
}

# ---------- #367 天気の言葉とタイマーの長さの日本語と英語 ----------

# weather_shots <言語> <天気の言葉> <降水> <タイマーのタブ> <ゆで卵の札> <紅茶の札>
weather_shots() {
  local lang=$1 word=$2 rain=$3 tab=$4 egg=$5 tea=$6 name=strings367-emu summary failed="" hour=() ring=() try started
  summary="re:$word -?\d+°/-?\d+°( $rain\d+%)?"
  # WHY: 画面は開いた時に1回だけ天気を取りに行く。出なければ開き直して取り直す (鳴る画面も同じ)
  # WHY: 天気のサーバーへ1〜2分つながらない事がある。3回続けて出なければ間を空けて待つ
  for try in 1 2 3 4 5; do
    [ "$try" -le 3 ] || sleep 20
    launch
    wait_for "re:$word" 15 && break
    log "$name-$lang-header: weather did not load (try $try)"
  done
  [ "$lang" = en ] && hour=(--expect 're:\d{1,2} [AP]M .*' --forbid 're:\d+時 .*')
  shot "$name-$lang-header" 40 --expect 定例 --expect "re:$word" ${hour[@]+"${hour[@]}"} || failed=yes
  open_weather_event "$summary"
  shot "$name-$lang-detail" 10 --expect 東京 --expect "$summary" || failed=yes
  NOTE=""
  launch
  tap "$tab"
  shot "$name-$lang-timer" 20 --expect "$egg" --expect "$tea"

  for try in 1 2 3; do
    [ "$try" = 1 ] || close_ringing
    started=""
    open_ringing "$name-$lang-ringing" weather || break
    started=yes
    wait_for "re:$word -?\d+°" 20 && break
    log "$name-$lang-ringing: weather did not load (try $try)"
  done
  if [ -n "$started" ]; then
    [ "$lang" = en ] && ring=(--expect "Slide to stop" --expect 're:Snooze \d+ min' --expect "Choose snooze time"
      --expect 're:(Sun|Mon|Tue|Wed|Thu|Fri|Sat), [A-Z][a-z]+ \d+' --expect 're:\d{1,2}:\d\d [AP]M'
      --forbid 're:(?s).*[ぁ-んァ-ヶ一-龠].*')
    shot "$name-$lang-ringing" 40 --expect weather --expect "re:$word -?\d+°" "${ring[@]}" || failed=yes
    PRECHECK=""
    if [ "$lang" = en ]; then
      sh_ input keyevent KEYCODE_HOME >/dev/null
      sh_ cmd statusbar expand-notifications >/dev/null
      shot "$name-$lang-notification" 20 --expect weather --expect "Tap “Stop” to stop it right here" --expect Stop
      sh_ cmd statusbar collapse >/dev/null
    fi
  fi
  close_ringing
  [ -z "$failed" ] || diagnose_weather
}

phase_367() {
  night no
  reset_app
  grant_all
  new_calendar
  event 定例 "$D0_0900" "$D0_1000" 東京
  harness WEATHER --es location 東京 >/dev/null
  launch
  wait_media_scan
  weather_shots ja '(快晴|晴れ|一部曇り|曇り|霧|霧雨|雨|にわか雨|着氷霧雨|着氷雨|雪|雪粒|にわか雪|雷雨|雹伴う雷雨)' 降水 タイマー "ゆで卵 5分" "紅茶 4分"
  set_locale en-US || return
  weather_shots en \
    '(Clear|Mostly clear|Partly cloudy|Overcast|Fog|Drizzle|Rain( showers)?|Freezing (drizzle|rain)|Snow( grains| showers)?|Thunderstorm( with hail)?)' \
    'Precip\. ' Timer "Boiled egg 5 min" "Tea 4 min"
  set_locale ja-JP || exit 1
  reset_app
}

# ---------- #293 日付と時刻の書式 (地域と12/24時間) ----------

# 日付と時刻は、地域と12/24時間の設定で並びが決まる。日本語の24時間は 338・340・288・337 で撮る。
# 書式を使う画面は英語の12時間で1回ずつ撮り、24時間は一覧と鳴動だけ撮る (言語の切り替えは端末の起動し直しなので増やさない)

# datetime_setup <12|24>
datetime_setup() {
  wait_media_scan
  sh_ settings put system time_12_24 "$1" >/dev/null
  reset_app
  grant_all
  new_calendar work
  event standup "$D1_0900" "$D1_1000"
  event gym "$((D0_0900 + 46800000))" "$((D0_0900 + 50400000))"
  harness ALARM --ei hour 6 --ei minute 5 --es label wakeup >/dev/null
  launch
}

# datetime_ringing <name> <shot の引数>...
datetime_ringing() {
  local name=$1
  shift
  if open_ringing "$name" wakeup; then
    shot "$name" 40 --expect wakeup --expect "Slide to stop" "$@"
  fi
  close_ringing
}

phase_293() {
  local week='(Sun|Mon|Tue|Wed|Thu|Fri|Sat)' japanese='re:(?s).*[ぁ-んァ-ヶ一-龠].*' name=datetime293-emu-en-us-12h
  night no
  if set_locale en-US; then
    datetime_setup 12
    shot "$name-agenda" 30 --expect "re:$week, [A-Z][a-z]+ \d+" --expect "re:$week, \d+/\d+" --expect "9:00 AM" \
      --expect "10:00 PM" --forbid "$japanese"
    tap Alarms
    shot "$name-alarms" 20 --expect "re:Next alarm $week, \d+/\d+ 6:05 AM wakeup" --expect "6:05 AM" \
      --expect "Next tomorrow 6:05 AM" --forbid "$japanese"
    tap "6:05 AM"
    shot "$name-alarm-edit" 20 --expect "Edit alarm" --expect wakeup --expect AM --expect PM --forbid "$japanese"
    launch
    tap Settings
    shot "$name-settings" 15 --expect "For an event at 9:00 AM" --expect "8:55 AM" --forbid "$japanese"
    open_section Settings "Notification alarms"
    scroll_to "+ Rule"
    tap "+ Rule"
    tap "Start All day"
    shot "$name-rule-clock" 15 --expect "All day" --expect OK --expect AM --expect PM --forbid "$japanese"
    datetime_ringing "$name-ringing" --expect "re:$week, [A-Z][a-z]+ \d+" --expect 're:\d{1,2}:\d\d [AP]M' --forbid "$japanese"
  fi
  name=datetime293-emu-en-gb-24h
  if set_locale en-GB; then
    datetime_setup 24
    shot "$name-agenda" 30 --expect "re:$week,? \d+ [A-Z][a-z]+" --expect "re:$week,? \d+/\d+" --expect 09:00 \
      --expect 22:00 --forbid "$japanese"
    datetime_ringing "$name-ringing" --expect "re:$week,? \d+ [A-Z][a-z]+" --expect 're:\d\d:\d\d' --forbid "$japanese"
  fi
  # WHY: 後の phase は端末の既定 (言語どおり) の書式で確かめる
  sh_ settings delete system time_12_24 >/dev/null
  set_locale ja-JP || exit 1
  reset_app
}

# ---------- #205・#206 アカウントごとのカレンダー ----------

# reserved_at <name> <時刻ms>  次に鳴る予約がその時刻になるのを待つ
reserved_at() {
  local at="" deadline=$((SECONDS + 30))
  while [ "$SECONDS" -lt "$deadline" ]; do
    at=$(alarm_clock)
    if [ "$at" = "$2" ]; then
      record "$1" PASS "reserved at $at"
      return 0
    fi
    sleep 2
  done
  fail_shot "$1" "reserved at '$at', expected $2"
  return 1
}

phase_205() {
  local name=accounts205-emu a=taro@example.com b=hanako@example.com mode now rang work family auto_rotate
  night no
  reset_app
  drop_account "$a"
  drop_account "$b"
  grant_all
  new_calendar private -7686920 "$a"
  new_calendar work -13408615 "$a"
  work=$CALENDAR_ID
  event 会議 "$D1_0900" "$D1_1000"
  new_calendar family -765666 "$b"
  family=$CALENDAR_ID
  event 送迎 "$D1_1000" "$((D1_1000 + 3600000))"
  for mode in yes no; do
    night "$mode"
    open_section 設定 カレンダー
    settings_pages "$name-$(theme_name "$mode")" "$a" --expect カレンダー
  done
  reserved_at "$name-before-stop" "$D1_0900"

  open_section 設定 カレンダー
  tap "$a"
  shot "$name-collapsed" 15 --expect "$a" --expect "$b" --expect family --forbid work --forbid private
  auto_rotate=$(sh_ settings get system accelerometer_rotation)
  sh_ settings put system accelerometer_rotation 0 >/dev/null
  sh_ settings put system user_rotation 1 >/dev/null
  sleep 4
  # WHY: 横向きは2つ目のアカウントが画面の下に隠れる。次のカードまで送り、間にカレンダーの行が無い事を見る
  sh_ input swipe 1110 900 1110 350 2500 >/dev/null
  shot "$name-collapsed-rotated" 15 --expect "$a" --expect 端末にアカウントを追加 --forbid work --forbid private
  sh_ input swipe 1110 350 1110 900 2500 >/dev/null
  sh_ settings put system user_rotation 0 >/dev/null
  sh_ settings put system accelerometer_rotation "$auto_rotate" >/dev/null
  sleep 4
  tap "$a"

  tap "$a の予定で鳴らす"
  shot "$name-stopped" 15 --expect "$a" --expect このアカウントは止めています --expect "$b"
  reserved_at "$name-stopped-reservation" "$D1_1000"
  tap "$a の予定で鳴らす"
  shot "$name-restored" 15 --expect "$a" --forbid このアカウントは止めています
  reserved_at "$name-restored-reservation" "$D1_0900"

  # 止めた側の予定を先に置く。最初に鳴るのが止めていない側なら、止めた側は鳴っていない
  wait_media_scan
  tap "$a の予定で鳴らす"
  now=$(sh_ date +%s)
  CALENDAR_ID=$work
  event 止めた側 "$(((now + 90) * 1000))" "$(((now + 3600) * 1000))"
  CALENDAR_ID=$family
  event 鳴る側 "$(((now + 130) * 1000))" "$(((now + 3600) * 1000))"
  launch
  tap 予定を取り込み直す
  reserved_at "$name-ring-reservation" "$(((now + 130) * 1000))"
  if wait_fire 180; then
    rang=$(($(sh_ date +%s) - now))
    record "$name-ring-at" "$([ "$rang" -ge 130 ] && echo PASS || echo FAIL)" "rang at +${rang}s"
    sleep 5
    shot "$name-ringing" 20 --expect 鳴る側 --forbid 止めた側
    harness DISMISS >/dev/null
    sleep 3
  else
    fail_shot "$name-ringing" "the other account did not ring"
  fi
  sh_ am force-stop "$PKG" >/dev/null
  drop_account "$a"
  drop_account "$b"
  reset_app
}

# ---------- #222 押した手応え ----------

# record_video <name> <押す所の関数>  画面を録画しながら関数を動かす。押した所には印が出る
record_video() {
  local name=$1 action=$2 pid
  sh_ screenrecord --time-limit 60 --bit-rate 8000000 /sdcard/rec.mp4 >/dev/null &
  pid=$!
  sleep 2
  "$action"
  # WHY: 途中で切ると動画の終わりが書かれず開けないので、終わりの合図を送って待つ
  sh_ pkill -INT screenrecord >/dev/null
  wait "$pid"
  sleep 1
  if adb pull /sdcard/rec.mp4 "$OUT/$name.mp4" >/dev/null 2>&1 && [ -s "$OUT/$name.mp4" ]; then
    record "$name" PASS "video"
  else
    record "$name" FAIL "the video was not saved"
  fi
  sh_ rm -f /sdcard/rec.mp4 >/dev/null
}

# 録画の間は画面の中身を読む暇が無いので、押す場所は先に読む
PRESS=""
find_press() {
  wait_for "$1" 20 && PRESS=$("${SHOT[@]}" center "$OUT/.wait.xml" "$1")
}

# WHY: input tap は押す時間が0なので、押した所の印が録画に写らない
press() { sh_ "input swipe $PRESS $PRESS 100" >/dev/null; }

sync_once() { press; sleep 7; }

# 予定を1つ足してから3回続けて押す
sync_after_change() {
  event 追加 "$D1_1000" "$((D1_1000 + 3600000))"
  sh_ "input tap $PRESS; input tap $PRESS; input tap $PRESS" >/dev/null
  sleep 9
}

switch_twice() { press; sleep 4; press; sleep 4; }

ring_test() {
  press
  shot feedback222-emu-test-ring 8 --expect 10秒後に鳴ります
  wait_fire 20 || fail_shot feedback222-emu-test-ring-fired "the test did not ring"
  sleep 3
  harness DISMISS >/dev/null
  sleep 3
}

phase_222() {
  local name=feedback222-emu
  night no
  reset_app
  grant_all
  new_calendar
  event 定例 "$D1_0900" "$D1_1000"
  wait_media_scan
  sh_ settings put system show_touches 1 >/dev/null
  launch
  if find_press 予定を取り込み直す; then
    record_video "$name-sync" sync_once
    record_video "$name-sync-three-taps" sync_after_change
  else
    fail_shot "$name-sync" "the button was not found"
  fi
  if find_press 定例で鳴らす; then
    record_video "$name-row-switch" switch_twice
  else
    fail_shot "$name-row-switch" "the switch was not found"
  fi
  tap 設定
  scroll_to "テストで鳴らす（10秒後）"
  if find_press "テストで鳴らす（10秒後）"; then
    record_video "$name-test-ring-video" ring_test
  else
    fail_shot "$name-test-ring" "the button was not found"
  fi
  sh_ settings put system show_touches 0 >/dev/null

  sh_ pm revoke "$PKG" android.permission.READ_CALENDAR >/dev/null
  sh_ pm revoke "$PKG" android.permission.WRITE_CALENDAR >/dev/null
  launch
  tap あとで
  tap 予定を取り込み直す
  shot "$name-no-permission" 9 --expect カレンダーの許可が無いので、予定を取り込めません。 --expect 直す
  sleep 10
  tap 予定を取り込み直す
  tap 直す
  shot "$name-no-permission-fix" 15 --expect 権限 --expect カレンダー --expect 未許可
  reset_app
}

# ---------- 本体 ----------

wait_boot || exit 1
adb root >/dev/null || { echo "adb root failed" >&2; exit 1; }
sleep 3
adb wait-for-device
sh_ wm size 1080x2220 >/dev/null
sh_ wm density 480 >/dev/null
sh_ settings put system screen_off_timeout 1800000 >/dev/null
sh_ cmd alarm set-timezone Asia/Tokyo >/dev/null
set_locale ja-JP || exit 1
# 360x740dp でない端末の画像を残さない。指定が効いていれば最後の行がその値になる
size=$(sh_ wm size | tail -1) density=$(sh_ wm density | tail -1)
if [ "${size##* }" != 1080x2220 ] || [ "${density##* }" != 480 ]; then
  echo "screen is not 360x740dp: $size / $density" >&2
  exit 1
fi

# 予定の時刻より前の朝にそろえる (時間軸は今の時刻の近くを開き、次のアラームは今日の予定になる)
sh_ settings put global auto_time 0 >/dev/null
eval "$("${SHOT[@]}" times "$(sh_ date +%s)")"
sh_ date "$CLOCK_0800" >/dev/null
log "device time: $(sh_ date)"
eval "$("${SHOT[@]}" times "$(sh_ date +%s)")"

adb install -r "$APK" || exit 1

for phase in "$@"; do
  if [ ${#ONLY[@]} -gt 0 ] && [[ " ${ONLY[*]} " != *" $phase "* ]]; then
    continue
  fi
  log "=== phase $phase"
  "phase_${phase//-/_}"
  PRECHECK="" NOTE=""
done

rm -f "$OUT"/.*.xml "$OUT"/.*.txt
echo "=== manifest"
cat "$OUT/manifest.tsv"
if [ ! -s "$OUT/manifest.tsv" ]; then
  # PHASES_ONLY でこの環境の分が無い時は、撮らないのが正しい
  [ ${#ONLY[@]} -gt 0 ] && exit 0
  log "no shot was taken"
  exit 1
fi
if grep -q $'\tFAIL\t' "$OUT/manifest.tsv"; then exit 1; fi
exit 0
