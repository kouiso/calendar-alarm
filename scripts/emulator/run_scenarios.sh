#!/usr/bin/env bash
# アラーム停止 E2E (エミュレータ)。emulator_verify.yml から呼ばれる。
#
#   run_scenarios.sh <apk> <out_dir> <scenario>...
#     unlocked : ロック解除 + 他アプリ (設定) 前面で鳴動 → 発火12秒後に停止UIがあるか → 「停止」で
#                音 (USAGE_ALARM)・鳴動サービス・鳴動通知が3秒以内に消えるか
#     race     : 鳴動サービス起動を検知した直後に停止 (鳴り始めの一瞬の停止) → 10秒間ゾンビ鳴動が無いか
#     locked   : PIN ロック + 画面OFF で鳴動 → 鳴動画面とオーバーレイが重なっていないか → 停止できるか
#     locked_screen_on : 同上をロック画面点灯中に鳴動させる
#     snooze   : 鳴動中に 1 分のスヌーズ → 3秒以内に止まるか → 約 1 分後にもう一度鳴って停止できるか
#     reboot   : 予約してから端末を再起動 → ロック解除の後、時刻どおり鳴って停止できるか
#     repost   : 同じキーの通知を 4 回出す → 1・3・4 回目 (内容が変わった) は鳴り、2 回目 (同じ内容) は鳴らないか (#384)
#     event_delete : 予定の鳴動を止める → 約 2 分後に鳴り直す (#483) → 鳴っている間に予定を消すと自分で止まり、その後は鳴らないか (#567)
#
# 結果: <out_dir>/results.tsv (scenario<TAB>PASS|FAIL<TAB>理由コード<TAB>詳細), summary.md, 採取物一式。
# 1 つでも FAIL なら exit 1。
set -uo pipefail

APK=${1:?apk}
OUT=${2:?out dir}
shift 2
SCENARIOS=("$@")
[ ${#SCENARIOS[@]} -gt 0 ] || SCENARIOS=(unlocked race locked locked_screen_on snooze reboot)

HERE=$(cd "$(dirname "$0")" && pwd)
CHECK=(python3 "$HERE/emu_check.py")
PKG=jp.calendaralarm.app
HARNESS="$PKG/.emu.EmuHarnessReceiver"
# WHY: 端末の言語で文言が変わる。陰性対照の古いアプリは英語の端末でも日本語のまま出すので、両方を探す (#292)
STOP_TEXT="停止|Stop"             # 通知の停止アクション (ヘッズアップ)
screen_dpi() { adb shell wm density 2>/dev/null | grep -oE '[0-9]+' | tail -1; }
SLIDE_DESC="スライドして停止|Slide to stop"  # 鳴動画面/オーバーレイの停止スライダー (タップでは止まらずドラッグで止める)
SNOOZE_CHOOSE="スヌーズ時間を選ぶ|Choose snooze time"
NOTIF_ID=1
PIN=1111
# WHY: 予定から鳴動の検出までには、予約の放送が届くまでの数秒と、起動直後の重い端末での採取 1 回分が乗る。
# それより長く遅れたら、張り直しでなく後の再同期が今すぐ鳴らした疑いがある
REBOOT_LATE_S=20
# WHY: 差は鳴動の検出で測る。1 分の予約に、鳴動の開始と採取の遅れの分として 30 秒を足す
SNOOZE_LATE_MS=90000
# WHY: BOOT_COMPLETED は起動完了の印より遅れてアプリへ届く。残りが短いと、その遅れをアプリの遅れと取り違える
REBOOT_MARGIN_S=30

mkdir -p "$OUT"
: > "$OUT/results.tsv"

log() { echo "[$(date -u +%H:%M:%S)] $*" | tee -a "$OUT/run.log" >&2; }
sh_() { adb shell "$@" | tr -d '\r'; }
now_ms() { date +%s%3N; }

# ---------- 採取 ----------

# 自アプリの表示名 (全ロケール)。他アプリの応答なしダイアログと見分けるのに使う。読めなければ空で、何も閉じない
APP_DIR="${APK%%/androidApp/build/*}"
APP_LABELS=()
while IFS= read -r label; do
  [ -n "$label" ] && APP_LABELS+=("$label")
done < <(sed -n 's|.*name="app_name"[^>]*>\([^<]*\)</string>.*|\1|p' "$APP_DIR"/androidApp/src/main/res/values*/strings.xml 2>/dev/null)

[ ${#APP_LABELS[@]} -gt 0 ] || echo "WARN: app labels not found under $APP_DIR; other apps' ANR dialogs will not be dismissed" >&2

ui_dump() {
  local dst=$1 _ dismissed=0 xy
  for _ in 1 2 3 4 5; do
    adb shell rm -f /sdcard/ui.xml >/dev/null 2>&1
    # --windows は全窓 (オーバーレイ・SystemUI を含む) を出す。非対応版なら単一窓で取り直す
    if sh_ uiautomator dump --windows /sdcard/ui.xml 2>&1 | grep -q "dumped to" ||
       sh_ uiautomator dump /sdcard/ui.xml 2>&1 | grep -q "dumped to"; then
      if adb pull /sdcard/ui.xml "$dst" >/dev/null 2>&1; then
        # 他アプリの「応答なし」ダイアログが停止UIを隠していたら閉じて取り直す (最大3回)
        if xy=$("${CHECK[@]}" anr-wait "$dst" "${APP_LABELS[@]}"); then
          if [ "$dismissed" -ge 3 ]; then
            # 閉じても出続けるなら、停止UIが無いのか画面が隠れているのか区別できない。UI_DUMP_FAILED に回す
            log "another app's ANR dialog keeps coming back: $dst"
            rm -f "$dst"
            return 1
          fi
          log "dismissing another app's ANR dialog at $xy: $dst"
          sh_ input tap $xy >/dev/null 2>&1
          dismissed=$((dismissed + 1))
          sleep 2
          continue
        fi
        return 0
      fi
    fi
    sleep 1
  done
  # 空の階層で代用すると「停止UIが無い」と区別できず、陰性対照が誤って成功するため残さない
  log "uiautomator dump failed: $dst"
  rm -f "$dst"
  return 1
}

# capture 後に UI ダンプが取れていなければ UI_DUMP_FAILED で落とす (STOP_UI_MISSING と区別する)
ui_dump_ok() { [ -s "$1" ]; }

capture() {
  local p=$1
  sh_ dumpsys window windows > "$p.window.txt" 2>&1
  sh_ dumpsys activity activities > "$p.activities.txt" 2>&1
  sh_ dumpsys activity services "$PKG" > "$p.services.txt" 2>&1
  sh_ dumpsys notification --noredact > "$p.notification.txt" 2>&1
  sh_ dumpsys audio > "$p.audio.txt" 2>&1
  sh_ dumpsys media_session > "$p.media_session.txt" 2>&1
  ui_dump "$p.ui.xml"
  adb exec-out screencap -p > "$p.png" 2>/dev/null
}

start_recording() {
  local name=$1
  adb shell rm -f "/sdcard/rec_$name.mp4" >/dev/null 2>&1
  adb shell screenrecord --time-limit 175 --bit-rate 4000000 "/sdcard/rec_$name.mp4" >/dev/null 2>&1 &
  REC_PID=$!
}

stop_recording() {
  local name=$1
  adb shell pkill -INT screenrecord >/dev/null 2>&1
  wait "$REC_PID" 2>/dev/null
  sleep 2
  adb pull "/sdcard/rec_$name.mp4" "$OUT/$name.mp4" >/dev/null 2>&1 || log "recording pull failed: $name"
}

# ---------- 状態 ----------

service_alive() { sh_ dumpsys activity services "$PKG" | grep -q "engine.AlarmService"; }

# 1 回の adb 往復で 音・サービス・通知 を同時に見る。"<alarm_players> <service> <notif>" を出す。
# 採取に失敗したら "err err err" を出す (欠損を「全部 0 = 停止済み」と読ませない)
stop_state() {
  local tmp ok=1 f
  tmp=$(mktemp -d)
  adb shell "dumpsys audio > /data/local/tmp/s_audio.txt && dumpsys activity services $PKG > /data/local/tmp/s_svc.txt && dumpsys notification --noredact > /data/local/tmp/s_notif.txt" >/dev/null 2>&1 || ok=0
  adb pull /data/local/tmp/s_audio.txt "$tmp/audio" >/dev/null 2>&1 || ok=0
  adb pull /data/local/tmp/s_svc.txt "$tmp/svc" >/dev/null 2>&1 || ok=0
  adb pull /data/local/tmp/s_notif.txt "$tmp/notif" >/dev/null 2>&1 || ok=0
  for f in audio svc notif; do [ -s "$tmp/$f" ] || ok=0; done
  if [ "$ok" != 1 ]; then
    rm -rf "$tmp"
    echo "err err err"
    return
  fi
  local a s n
  a=$("${CHECK[@]}" alarm-players "$tmp/audio" "$APP_UID")
  if grep -q "engine.AlarmService" "$tmp/svc"; then s=1; else s=0; fi
  n=$("${CHECK[@]}" notif "$tmp/notif" "$PKG" "$NOTIF_ID")
  if [ -n "${STATE_KEEP:-}" ]; then
    cp "$tmp/audio" "$STATE_KEEP.audio.txt"
    cp "$tmp/svc" "$STATE_KEEP.services.txt"
    cp "$tmp/notif" "$STATE_KEEP.notification.txt"
  fi
  rm -rf "$tmp"
  echo "$a $s $n"
}

ringing_resumed() { grep -Eq "(topResumedActivity|ResumedActivity).*engine\.RingingActivity" "$1"; }

# エミュレータ起動直後は MediaScanner が system 音を登録する前で、
# settings/system/alarm_alert を開くと ENOENT になることがある。
# 音だけ 0 のまま鳴ると、起動直後の競合をアプリの PROBE_PRECONDITION と誤認する。
# 0件の走査完了は初期化の途中なので採用せず、音源が登録された完了だけを待つ。
media_scan_complete() {
  adb logcat -d -v threadtime 2>/dev/null |
    grep -m1 -E 'Scanned internal due to REASON_MOUNTED, found [1-9][0-9]* items'
}

wait_media_scan() {
  local deadline line
  deadline=$(( $(date +%s) + 90 ))
  while [ "$(date +%s)" -lt "$deadline" ]; do
    if line=$(media_scan_complete); then
      echo "$line" > "$OUT/media-scan.txt"
      log "media scan complete: $line"
      return 0
    fi
    sleep 5
  done
  log "media scan did not complete within 90s"
  return 1
}

top_activity() { grep -Em1 "topResumedActivity|mResumedActivity" "$1" | sed 's/^ *//'; }

# ---------- 操作 ----------

schedule() {
  local secs=$1 label=$2 out
  out=$(sh_ am broadcast --include-stopped-packages -n "$HARNESS" \
    -a $PKG.emu.SCHEDULE --ei seconds "$secs" --es label "$label")
  log "schedule: $out"
  echo "$out" | sed -n 's/.*result=1, data="\([^"]*\)".*/\1/p'
}

harness_dismiss() {
  sh_ am broadcast --include-stopped-packages -n "$HARNESS" \
    -a $PKG.emu.DISMISS ${1:+--es id "$1"} >/dev/null
}

# NOTE: $1 = id、$2 = 分。鳴動サービスへ届けられなければ 1
harness_snooze() {
  local out
  out=$(sh_ am broadcast --include-stopped-packages -n "$HARNESS" \
    -a $PKG.emu.SNOOZE --es id "$1" --ei minutes "$2")
  log "snooze: $out"
  grep -q 'result=1\b' <<<"$out"
}

boot_id() { timeout 10 adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d '\r'; }

# NOTE: $1 = 秒。BOOT_ID_BEFORE と違う起動が終わるまで待つ。時間切れは 1
wait_boot() {
  local deadline=$(( $(date +%s) + $1 )) id
  while [ "$(date +%s)" -lt "$deadline" ]; do
    timeout $(( deadline - $(date +%s) + 1 )) adb wait-for-device >/dev/null 2>&1
    # NOTE: adb reboot の直後は落ちる前の端末がまだ答え、sys.boot_completed も 1 のまま。
    # 起動ごとに変わる boot_id も見ないと、再起動していないのに終わったと読む
    id=$(boot_id)
    if [ -n "$id" ] && [ "$id" != "$BOOT_ID_BEFORE" ] &&
      [ "$(timeout 10 adb shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; then
      return 0
    fi
    sleep 2
  done
  return 1
}

# NOTE: $1 = 秒。利用者のロックが解けるまで待つ。解けなければ最後の状態を USER_STATE に入れて 1
wait_user_unlocked() {
  local deadline=$(( $(date +%s) + $1 ))
  while :; do
    USER_STATE=$(timeout 10 adb shell am get-started-user-state 0 2>&1 | tr -d '\r')
    [ "$USER_STATE" = RUNNING_UNLOCKED ] && return 0
    [ "$(date +%s)" -lt "$deadline" ] || return 1
    sleep 2
  done
}

wait_fire() {
  local deadline=$(( $(date +%s) + $1 ))
  while [ "$(date +%s)" -lt "$deadline" ]; do
    service_alive && return 0
    sleep 0.5
  done
  return 1
}

unlock_screen() {
  adb shell input keyevent KEYCODE_WAKEUP
  sleep 1
  adb shell wm dismiss-keyguard >/dev/null 2>&1
  sleep 1
  adb shell input keyevent KEYCODE_MENU >/dev/null 2>&1
}

# 「YouTube 視聴中」の代替となる他アプリ候補 (エミュレータ画像に YouTube は無いことが多い)。
# 設定アプリは不可: HIDE_NON_SYSTEM_OVERLAY_WINDOWS で他アプリのオーバーレイを強制的に隠すため、
# YouTube と違う条件になる。候補は前面化でき、かつオーバーレイを隠さないものだけ採用する
FG_CANDIDATES=(
  com.google.android.youtube
  com.android.chrome
  com.google.android.apps.photos
  com.google.android.deskclock com.android.deskclock
  com.google.android.contacts com.android.contacts
  com.google.android.dialer com.android.dialer
  com.google.android.documentsui com.android.documentsui
)
FG_PKG=

launch_foreground_app() {
  local log=$1 pkg hiding
  for pkg in ${FG_PKG:-} "${FG_CANDIDATES[@]}"; do
    sh_ pm path "$pkg" | grep -q '^package:' || continue
    # 初回起動の通知許可ダイアログ (権限コントローラはオーバーレイを隠す) を出さない
    sh_ pm grant "$pkg" android.permission.POST_NOTIFICATIONS >/dev/null 2>&1
    sh_ monkey -p "$pkg" -c android.intent.category.LAUNCHER 1 >> "$log" 2>&1
    sleep 6
    sh_ dumpsys activity activities > "$log.activities.txt"
    if ! grep -Em1 "topResumedActivity" "$log.activities.txt" | grep -q " $pkg/"; then
      echo "$pkg: not resumed ($(top_activity "$log.activities.txt"))" >> "$log"
      continue
    fi
    sh_ dumpsys window windows > "$log.window.txt"
    hiding=$("${CHECK[@]}" hiding-windows "$log.window.txt")
    if [ -n "$hiding" ]; then
      echo "$pkg: on-screen window hides non-system overlays; skipped: $hiding" >> "$log"
      adb shell input keyevent KEYCODE_BACK
      adb shell input keyevent KEYCODE_HOME
      continue
    fi
    FG_PKG=$pkg
    echo "foreground=$pkg" >> "$log"
    adb exec-out screencap -p > "$log.png" 2>/dev/null
    log "foreground app: $pkg"
    return 0
  done
  log "no usable foreground app"
  return 1
}

# 自分のオーバーレイ窓が他の窓の HIDE_NON_SYSTEM_OVERLAY_WINDOWS で強制的に隠されているか
overlay_force_hidden() {
  awk -v pkg="$PKG" '
    /^ *Window #[0-9]+ Window\{/ { mine = ($0 ~ (" u0 " pkg "}:")) }
    mine && /mForceHideNonSystemOverlayWindow=true/ { found = 1 }
    END { exit !found }' "$1"
}

# 停止後 3 秒以内に 音/サービス/通知 が全て消えるか。消えたら経過 ms を STOPPED_AFTER_MS に入れる。
# 経過は採取完了時刻で測る (採取が遅いと開始時刻基準では期限超過を見逃すため、上限側で判定する)
wait_stopped() {
  local t0=$1 limit_ms=$2 st a s n done_at
  STOPPED_AFTER_MS=
  LAST_STATE=
  while :; do
    st=$(stop_state)
    done_at=$(now_ms)
    LAST_STATE=$st
    read -r a s n <<<"$st"
    if [ "$a" = 0 ] && [ "$s" = 0 ] && [ "$n" = 0 ]; then
      STOPPED_AFTER_MS=$(( done_at - t0 ))
      [ "$STOPPED_AFTER_MS" -le "$limit_ms" ] && return 0
      return 1
    fi
    [ $(( done_at - t0 )) -gt "$limit_ms" ] && return 1
    sleep 0.2
  done
}

record() {
  printf '%s\t%s\t%s\t%s\n' "$1" "$2" "$3" "$4" >> "$OUT/results.tsv"
  log "RESULT $1: $2 $3 $4"
}

# 停止前に 音/サービス/通知 の全検出器が鳴動を捉えていること。
# 捉えていない検出器があると停止後の「0 0 0」が素通りで成立してしまう
probes_ringing() { [ "$1" -ge 1 ] 2>/dev/null && [ "$2" -ge 1 ] 2>/dev/null && [ "$3" -ge 1 ] 2>/dev/null; }

# 停止後の採取物 <prefix> に鳴動画面やオーバーレイが残っていれば内容を出して成功する
stop_ui_left() {
  local p=$1 left=
  # 採取に失敗した空ファイルを「何も残っていない」と読まない
  if [ ! -s "$p.activities.txt" ] || [ ! -s "$p.window.txt" ]; then
    echo "after-stop dumpsys capture failed"; return 0
  fi
  ringing_resumed "$p.activities.txt" && left="RingingActivity resumed;"
  [ "$("${CHECK[@]}" overlay "$p.window.txt" "$PKG")" != 0 ] && left="$left overlay window;"
  [ -n "$left" ] && { echo "$left"; return 0; }
  return 1
}

cleanup_ring() {
  # 失敗時でも後続シナリオへ鳴動を持ち越さない
  if service_alive; then
    harness_dismiss "${1:-}"
    sleep 3
  fi
}

# シナリオ開始前に前のシナリオの鳴動・通知が残っていないこと。
# 残った鳴動通知は次の鳴動の投稿を「更新」にして FSI を出させず、次のシナリオの結果を歪める
# 状態を採れなかっただけ (adb の一時切断など) の時は残りとみなさず、adb の再接続を待って採り直す (#193)。
# 採り直しても採れなければ DIRTY_START ではなく INFRA_ERROR として別に記録し、そのシナリオは飛ばす (結果は FAIL のまま)
ensure_clean_start() {
  local sc=$1 st kind i
  st=$(stop_state)
  # shellcheck disable=SC2086
  kind=$("${CHECK[@]}" start-state $st)
  for i in 1 2 3; do
    [ "$kind" = unknown ] || break
    log "start state capture failed before $sc (try $i): $st; waiting for adb"
    timeout 60 adb wait-for-device >/dev/null 2>&1 || true
    sleep 5
    st=$(stop_state)
    # shellcheck disable=SC2086
    kind=$("${CHECK[@]}" start-state $st)
  done
  case "$kind" in
    clean) return 0 ;;
    dirty)
      record "$sc" FAIL DIRTY_START "leftover from previous scenario (players service notif)=$st; force-stopped before running"
      adb shell am force-stop "$PKG"
      sleep 2
      return 0
      ;;
    *)
      # adb が使えないままシナリオを回しても、端末と関係ない失敗が積み上がるだけなので飛ばす
      record "$sc" FAIL INFRA_ERROR "could not capture start state after 3 retries (players service notif)=$st; scenario skipped"
      return 1
      ;;
  esac
}

# 止める前の確認用。stop_state が採れなかった (err を含む) 時は adb を待って採り直す (#375)。
# 採れた値 ("0 1 1" など) は採り直さずそのまま返す (鳴っていないものを採り直しで通さない)。
# 採り直しても採れなければ "err ..." のまま返すので、呼び出し側が INFRA_ERROR にする。STATE_KEEP は stop_state に渡る
stop_state_retry() {
  local st kind i
  st=$(stop_state)
  # shellcheck disable=SC2086
  kind=$("${CHECK[@]}" start-state $st)
  for i in 1 2 3; do
    [ "$kind" = unknown ] || break
    log "pre-stop state capture failed (try $i): $st; waiting for adb"
    timeout 60 adb wait-for-device >/dev/null 2>&1 || true
    sleep 5
    st=$(stop_state)
    # shellcheck disable=SC2086
    kind=$("${CHECK[@]}" start-state $st)
  done
  echo "$st"
}

# stop_state_retry の結果が採取失敗なら成功 (0) を返す。採れた値なら 1
state_capture_failed() {
  local kind
  # shellcheck disable=SC2086
  kind=$("${CHECK[@]}" start-state $1)
  [ "$kind" = unknown ]
}

# ---------- シナリオ ----------

scenario_unlocked() {
  local name=unlocked p="$OUT/unlocked" id t_fire t_tap xy st a s n hun ov
  unlock_screen
  start_recording "$name"
  id=$(schedule 45 EmuStopUnlocked)
  [ -n "$id" ] || { stop_recording "$name"; record "$name" FAIL SCHEDULE_FAILED "harness broadcast failed"; return; }
  if ! launch_foreground_app "$p.foreground.txt"; then
    wait_fire 120; cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL NO_FOREGROUND_APP "no foreground app that keeps third-party overlays visible"; return
  fi
  if ! wait_fire 120; then
    stop_recording "$name"; record "$name" FAIL NO_FIRE "AlarmService did not start within 120s ($id)"; return
  fi
  t_fire=$(now_ms)
  log "$name: fired ($id); waiting 12s for heads-up to settle"
  sleep 12
  capture "$p.t12"
  st=$(STATE_KEEP="$p.t12.pre" stop_state_retry)
  read -r a s n <<<"$st"
  ov=$("${CHECK[@]}" overlay "$p.t12.window.txt" "$PKG")
  if "${CHECK[@]}" stop-node "$p.t12.ui.xml" com.android.systemui "$STOP_TEXT" >/dev/null; then hun=yes; else hun=no; fi
  {
    echo "instance=$id"
    echo "fired_at_ms=$t_fire"
    echo "captured_after_fire_ms=$(( $(now_ms) - t_fire ))"
    echo "foreground=$(top_activity "$p.t12.activities.txt")"
    echo "overlay_windows=$ov"
    echo "ringing_activity_resumed=$(ringing_resumed "$p.t12.activities.txt" && echo yes || echo no)"
    echo "systemui_headsup_stop_visible=$hun"
    echo "overlay_force_hidden=$(overlay_force_hidden "$p.t12.window.txt" && echo yes || echo no)"
    echo "overlay_hiding_windows=$("${CHECK[@]}" hiding-windows "$p.t12.window.txt" | tr '\n' ' ')"
    echo "pre_stop alarm_players=$a service=$s notification=$n"
  } > "$p.facts.txt"
  cat "$p.facts.txt" >&2
  # 鳴動が続いていることを停止UIの判定より先に確かめる。鳴動が途中で死んだだけの
  # 「停止UI無し」を陰性対照の STOP_UI_MISSING として成立させないため
  if state_capture_failed "$st"; then
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL INFRA_ERROR "could not capture pre-stop state after 3 retries (players service notif)=$st"; return
  fi
  if ! probes_ringing "$a" "$s" "$n"; then
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL PROBE_PRECONDITION "before stop (players service notif)=$st; every probe must see the ring before stop"; return
  fi
  if overlay_force_hidden "$p.t12.window.txt"; then
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL OVERLAY_FORCE_HIDDEN "overlay window exists but another window hides non-system overlays (invalid foreground app)"
    return
  fi
  if ! ui_dump_ok "$p.t12.ui.xml"; then
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL UI_DUMP_FAILED "uiautomator dump failed 12s after fire; stop UI presence unknown"
    return
  fi
  if ! xy=$("${CHECK[@]}" slide-swipe "$p.t12.ui.xml" "$PKG" "$SLIDE_DESC" "$(screen_dpi)"); then
    cleanup_ring "$id"
    stop_recording "$name"
    record "$name" FAIL STOP_UI_MISSING "no $PKG '$SLIDE_DESC' node on screen 12s after fire (overlay_windows=$ov, headsup_stop=$hun)"
    return
  fi
  # shellcheck disable=SC2086
  adb shell input swipe $xy 400
  t_tap=$(now_ms)
  log "$name: swiped $SLIDE_DESC $xy"
  if wait_stopped "$t_tap" 3000; then
    sleep 2
    capture "$p.after"
    stop_recording "$name"
    if left=$(stop_ui_left "$p.after"); then
      record "$name" FAIL UI_REMAINS "stopped ${STOPPED_AFTER_MS}ms after tap but stop UI remains: $left"
      return
    fi
    record "$name" PASS OK "stop UI at +12s; stopped ${STOPPED_AFTER_MS}ms after tap (audio/service/notification); stop UI gone"
  else
    capture "$p.after"
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL NOT_STOPPED "state after tap (players service notif)=${LAST_STATE} after ${STOPPED_AFTER_MS:-?}ms"
  fi
}

scenario_race() {
  local name=race p="$OUT/race" id out t_dismiss i st a s n bad=
  unlock_screen
  start_recording "$name"
  id=$(schedule 45 EmuStopRace)
  [ -n "$id" ] || { stop_recording "$name"; record "$name" FAIL SCHEDULE_FAILED "harness broadcast failed"; return; }
  launch_foreground_app "$p.foreground.txt" || log "$name: no foreground app (continuing; stop path does not depend on it)"
  # 端末内ループで鳴動サービスの出現を検知し、直ちに通知「停止」と同じ放送を送る
  out=$(sh_ "end=\$((\$(date +%s)+120)); while [ \$(date +%s) -lt \$end ]; do if dumpsys activity services $PKG | grep -q engine.AlarmService; then am broadcast --include-stopped-packages -n $HARNESS -a $PKG.emu.DISMISS --es id $id >/dev/null; echo DISMISSED; exit 0; fi; done; echo TIMEOUT")
  t_dismiss=$(now_ms)
  log "$name: $out"
  if [ "$out" != DISMISSED ]; then
    stop_recording "$name"; record "$name" FAIL NO_FIRE "AlarmService did not start within 120s ($id)"; return
  fi
  # 3 秒以内に止まり、その後 10 秒間 音・サービス・通知・オーバーレイが復活しないこと
  if ! wait_stopped "$t_dismiss" 3000; then
    capture "$p.after"; cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL NOT_STOPPED "state after early stop=${LAST_STATE}"
    return
  fi
  local stopped_ms=$STOPPED_AFTER_MS wov
  for i in $(seq 1 10); do
    sleep 1
    st=$(stop_state)
    # オーバーレイも毎秒見る (途中で出て消えた復活を終点の採取だけでは見逃す)
    sh_ dumpsys window windows > "$p.watch.window.txt" 2>&1
    if [ -s "$p.watch.window.txt" ]; then wov=$("${CHECK[@]}" overlay "$p.watch.window.txt" "$PKG"); else wov=err; fi
    echo "t+${i}s players/service/notif=$st overlay=$wov" >> "$p.watch.txt"
    read -r a s n <<<"$st"
    if [ "$a" != 0 ] || [ "$s" != 0 ] || [ "$n" != 0 ] || [ "$wov" != 0 ]; then bad="t+${i}s $st overlay=$wov"; break; fi
  done
  capture "$p.after"
  local ov
  ov=$("${CHECK[@]}" overlay "$p.after.window.txt" "$PKG")
  stop_recording "$name"
  if [ -n "$bad" ]; then
    cleanup_ring "$id"
    record "$name" FAIL ZOMBIE "alarm or stop UI came back after early stop (players service notif overlay): $bad"
  elif [ "$ov" != 0 ]; then
    record "$name" FAIL ZOMBIE_OVERLAY "overlay still on screen after early stop"
  else
    record "$name" PASS OK "early stop stopped in ${stopped_ms}ms; no audio/service/notification/overlay for 10s"
  fi
}

scenario_locked() { locked_case locked off; }
scenario_locked_screen_on() { locked_case locked_screen_on on; }

# PIN ロック中に鳴動。screen=off は消灯中 (机に置いた端末)、on はロック画面が点灯中
locked_case() {
  local name=$1 screen=$2 p="$OUT/$1" id t_tap xy ov rr st a s n
  unlock_screen
  sh_ locksettings set-pin "$PIN" > "$p.locksettings.txt" 2>&1
  # PIN が設定できないとロック無しで流れて PASS してしまい、PIN 入力画面の退行を検出できない
  if ! grep -q "Pin set to" "$p.locksettings.txt"; then
    record "$name" FAIL LOCK_SETUP_FAILED "locksettings set-pin failed: $(tr '\n' ' ' < "$p.locksettings.txt")"
    locked_restore "$name"; return
  fi
  adb shell svc power stayon false
  start_recording "$name"
  id=$(schedule 45 "EmuStop_$name")
  [ -n "$id" ] || { stop_recording "$name"; record "$name" FAIL SCHEDULE_FAILED "harness broadcast failed"; locked_restore "$name"; return; }
  adb shell input keyevent KEYCODE_SLEEP
  sleep 3
  if [ "$screen" = on ]; then
    adb shell input keyevent KEYCODE_WAKEUP
    adb shell svc power stayon true
    sleep 2
  fi
  sh_ dumpsys window | grep -Ei "keyguard|showing_lockscreen|mDreaming" > "$p.keyguard_before.txt" 2>&1
  if ! grep -q "isKeyguardShowing=true" "$p.keyguard_before.txt"; then
    wait_fire 120; cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL LOCK_NOT_ACTIVE "keyguard not showing before fire (see $name.keyguard_before.txt)"
    locked_restore "$name"; return
  fi
  if ! wait_fire 120; then
    stop_recording "$name"; record "$name" FAIL NO_FIRE "AlarmService did not start within 120s ($id)"
    locked_restore "$name"; return
  fi
  log "$name: fired ($id); waiting 12s"
  sleep 12
  capture "$p.t12"
  st=$(STATE_KEEP="$p.t12.pre" stop_state_retry)
  read -r a s n <<<"$st"
  ov=$("${CHECK[@]}" overlay "$p.t12.window.txt" "$PKG")
  if ringing_resumed "$p.t12.activities.txt"; then rr=yes; else rr=no; fi
  {
    echo "instance=$id"
    echo "screen_before_fire=$screen"
    echo "top=$(top_activity "$p.t12.activities.txt")"
    echo "ringing_activity_resumed=$rr"
    echo "overlay_windows=$ov"
    echo "pre_stop alarm_players=$a service=$s notification=$n"
  } > "$p.facts.txt"
  cat "$p.facts.txt" >&2
  if [ "$rr" = yes ] && [ "$ov" != 0 ]; then
    xy=$("${CHECK[@]}" slide-swipe "$p.t12.ui.xml" "$PKG" "$SLIDE_DESC" "$(screen_dpi)") || xy=
    [ -n "$xy" ] && adb shell input swipe $xy 400
    sleep 3; cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL STACKED_UI "RingingActivity resumed AND overlay window on screen at the same time"
    locked_restore "$name"; return
  fi
  if ! ui_dump_ok "$p.t12.ui.xml"; then
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL UI_DUMP_FAILED "uiautomator dump failed 12s after fire while locked"
    locked_restore "$name"; return
  fi
  if ! xy=$("${CHECK[@]}" slide-swipe "$p.t12.ui.xml" "$PKG" "$SLIDE_DESC" "$(screen_dpi)"); then
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL STOP_UI_MISSING "no $PKG '$SLIDE_DESC' node while locked (ringing_activity=$rr overlay=$ov)"
    locked_restore "$name"; return
  fi
  if state_capture_failed "$st"; then
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL INFRA_ERROR "could not capture pre-stop state after 3 retries (players service notif)=$st"
    locked_restore "$name"; return
  fi
  if ! probes_ringing "$a" "$s" "$n"; then
    cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL PROBE_PRECONDITION "before stop (players service notif)=$st; every probe must see the ring before stop"
    locked_restore "$name"; return
  fi
  # shellcheck disable=SC2086
  adb shell input swipe $xy 400
  t_tap=$(now_ms)
  if wait_stopped "$t_tap" 3000; then
    sleep 2; capture "$p.after"; stop_recording "$name"
    sh_ dumpsys window | grep -Ei "keyguard|showing_lockscreen|mDreaming" > "$p.keyguard_after.txt" 2>&1
    if left=$(stop_ui_left "$p.after"); then
      record "$name" FAIL UI_REMAINS "stopped ${STOPPED_AFTER_MS}ms after tap but stop UI remains: $left"
    elif ! grep -q "isKeyguardShowing=true" "$p.keyguard_after.txt"; then
      # 停止でロックが外れてはいけない (鳴動画面はキーガード解除を要求しない)
      record "$name" FAIL UNLOCKED_BY_STOP "keyguard not showing after stop (see $name.keyguard_after.txt)"
    else
      record "$name" PASS OK "single stop UI (ringing_activity=$rr overlay=$ov); stopped ${STOPPED_AFTER_MS}ms after tap; keyguard kept"
    fi
  else
    capture "$p.after"; cleanup_ring "$id"; stop_recording "$name"
    record "$name" FAIL NOT_STOPPED "state after tap=${LAST_STATE}"
  fi
  locked_restore "$name"
}

locked_restore() {
  adb shell input keyevent KEYCODE_WAKEUP
  sh_ locksettings clear --old "$PIN" >> "$OUT/$1.locksettings.txt" 2>&1
  adb shell svc power stayon true
  unlock_screen
}

# NOTE: 鳴り始めから 3 秒待ち、3 つの検出器が全部鳴動を見ている事を確かめる。見ていなければ結果を記録して 1 を返す
confirm_ringing() {
  local name=$1 p=$2 st a s n
  sleep 3
  st=$(STATE_KEEP="$p.pre" stop_state_retry)
  read -r a s n <<<"$st"
  if state_capture_failed "$st"; then
    record "$name" FAIL INFRA_ERROR "could not capture pre-stop state after 3 retries (players service notif)=$st"; return 1
  fi
  if ! probes_ringing "$a" "$s" "$n"; then
    record "$name" FAIL PROBE_PRECONDITION "ringing (players service notif)=$st; every probe must see the ring"; return 1
  fi
}

scenario_snooze() {
  local name=snooze p="$OUT/snooze" id t_snooze t_refire t_stop gap xy
  unlock_screen
  start_recording "$name"
  id=$(schedule 45 EmuSnooze)
  [ -n "$id" ] || { stop_recording "$name"; record "$name" FAIL SCHEDULE_FAILED "harness broadcast failed"; return; }
  if ! wait_fire 120; then
    stop_recording "$name"; record "$name" FAIL NO_FIRE "AlarmService did not start within 120s ($id)"; return
  fi
  if ! confirm_ringing "$name" "$p.first"; then
    cleanup_ring; stop_recording "$name"; return
  fi
  if ! harness_snooze "$id" 1; then
    cleanup_ring; stop_recording "$name"
    record "$name" FAIL SNOOZE_SEND_FAILED "harness could not send snooze to AlarmService ($id)"; return
  fi
  t_snooze=$(now_ms)
  if ! wait_stopped "$t_snooze" 3000; then
    capture "$p.after_snooze"; cleanup_ring; stop_recording "$name"
    record "$name" FAIL SNOOZE_NOT_STOPPED "state after snooze (players service notif)=${LAST_STATE}"; return
  fi
  if ! wait_fire 150; then
    capture "$p.no_refire"; stop_recording "$name"
    record "$name" FAIL SNOOZE_NO_REFIRE "did not ring again within 150s after a 1-minute snooze ($id)"; return
  fi
  t_refire=$(now_ms)
  gap=$(( t_refire - t_snooze ))
  if [ "$gap" -lt 55000 ]; then
    capture "$p.early"; cleanup_ring; stop_recording "$name"
    record "$name" FAIL SNOOZE_EARLY "rang again ${gap}ms after a 1-minute snooze"; return
  fi
  if [ "$gap" -gt "$SNOOZE_LATE_MS" ]; then
    capture "$p.late"; cleanup_ring; stop_recording "$name"
    record "$name" FAIL SNOOZE_LATE "rang again ${gap}ms after a 1-minute snooze (limit ${SNOOZE_LATE_MS}ms)"; return
  fi
  if ! confirm_ringing "$name" "$p.refire"; then
    cleanup_ring; stop_recording "$name"; return
  fi
  # NOTE: 「スヌーズ時間を選ぶ」を開いた形の絵だけを残す (#346)。合否には使わない
  if ui_dump "$p.refire.ui.xml" && xy=$("${CHECK[@]}" stop-node "$p.refire.ui.xml" "$PKG" "$SNOOZE_CHOOSE"); then
    sh_ input tap $xy >/dev/null 2>&1
    sleep 1
    adb exec-out screencap -p > "$p.choices.png" 2>/dev/null
  fi
  # NOTE: 鳴り直しはスヌーズで作られた別の id なので、id を付けずに今の鳴動を止める
  harness_dismiss
  t_stop=$(now_ms)
  if ! wait_stopped "$t_stop" 3000; then
    capture "$p.after"; cleanup_ring; stop_recording "$name"
    record "$name" FAIL NOT_STOPPED "state after stop=${LAST_STATE}"; return
  fi
  stop_recording "$name"
  record "$name" PASS OK "refired $(( gap / 1000 ))s after snooze; stopped ${STOPPED_AFTER_MS}ms"
}

# NOTE: 予約してから再起動し、ロックを解除した後に時刻どおり鳴るか。ロック解除の前に鳴るかは見ない (#236)
scenario_reboot() {
  local name=reboot p="$OUT/reboot" id t_due t_fire t_stop since uptime rearm
  unlock_screen
  t_due=$(( $(date +%s) + 240 ))
  id=$(schedule 240 EmuReboot)
  [ -n "$id" ] || { record "$name" FAIL SCHEDULE_FAILED "harness broadcast failed"; return; }
  # NOTE: 「アプリを起動した」印は端末に遅れて (約10秒) 書かれる。書かれる前に再起動すると、
  # 入れた直後や強制停止の後のアプリへ BOOT_COMPLETED が届かず、アプリの不具合に見える
  sleep 12
  # NOTE: logcat は再起動で消えるので、それまでのシナリオの分をここで残す
  sh_ logcat -d -v threadtime > "$OUT/logcat.before_reboot.txt" 2>&1
  BOOT_ID_BEFORE=$(boot_id)
  if [ -z "$BOOT_ID_BEFORE" ]; then
    harness_dismiss "$id"
    record "$name" FAIL INFRA_ERROR "BOOT_ID_UNREADABLE: cannot tell a finished reboot from the old boot"; return
  fi
  timeout 30 adb reboot
  if ! wait_boot 240; then
    record "$name" FAIL INFRA_ERROR "REBOOT_TIMEOUT: device did not boot within 240s"; return
  fi
  # NOTE: 再起動の前に時刻を採ると、落ちる直前の再同期の記録が混ざる。今の時刻から起動後の秒数を引いて起動した時刻を出す。
  # 2回に分けて読むと、間の遅れの分だけ起動した時刻が早まり、また混ざる
  read -r since uptime _ < <(sh_ "echo \$(date +%s) \$(cat /proc/uptime)")
  uptime=${uptime%%.*}
  if ! [[ "$since" =~ ^[0-9]+$ && "$uptime" =~ ^[0-9]+$ ]]; then
    harness_dismiss "$id"
    record "$name" FAIL INFRA_ERROR "DEVICE_CLOCK_UNREADABLE: cannot tell audit rows written after the reboot"; return
  fi
  since=$(( since - uptime ))
  apply_device_setup
  unlock_screen
  # NOTE: PIN が残っていると BOOT_COMPLETED がアプリへ届かず、アプリの不具合に見える
  if ! wait_user_unlocked 30; then
    capture "$p.user_locked"
    record "$name" FAIL INFRA_ERROR "USER_LOCKED: user 0 is not unlocked after reboot (state=$USER_STATE); BOOT_COMPLETED is not delivered"; return
  fi
  if [ $(( t_due - $(date +%s) )) -lt "$REBOOT_MARGIN_S" ]; then
    capture "$p.too_slow"; cleanup_ring "$id"
    record "$name" FAIL INFRA_ERROR "BOOT_TOO_SLOW: device was ready less than ${REBOOT_MARGIN_S}s before due"; return
  fi
  if ! wait_fire $(( t_due - $(date +%s) + 60 )); then
    capture "$p.no_fire"
    record "$name" FAIL NO_FIRE_AFTER_REBOOT "AlarmService did not start within 60s after due ($id)"; return
  fi
  t_fire=$(date +%s)
  if [ $(( t_due - t_fire )) -ge 5 ]; then
    capture "$p.early"; cleanup_ring "$id"
    record "$name" FAIL FIRED_EARLY "fired $(( t_due - t_fire ))s before due"; return
  fi
  if [ $(( t_fire - t_due )) -gt "$REBOOT_LATE_S" ]; then
    capture "$p.late"; cleanup_ring "$id"
    record "$name" FAIL FIRED_LATE "fired $(( t_fire - t_due ))s after due (limit ${REBOOT_LATE_S}s)"; return
  fi
  if ! confirm_ringing "$name" "$p.fire"; then
    cleanup_ring "$id"; return
  fi
  capture "$p.fire"
  harness_dismiss "$id"
  t_stop=$(now_ms)
  if ! wait_stopped "$t_stop" 3000; then
    capture "$p.after"; cleanup_ring "$id"
    record "$name" FAIL NOT_STOPPED "state after stop=${LAST_STATE}"; return
  fi
  # NOTE: 時刻どおり鳴っても、予約を戻したのが後から走った再同期なら張り直しの証拠にならない
  rearm=$(boot_rearm_check "$(( since * 1000 ))")
  case $? in
    0) ;;
    1) record "$name" FAIL REARM_NOT_PROVEN "fired on time but not proven to be re-armed at boot: $rearm"; return ;;
    2) log "WARN $name: $rearm" ;;
    *) record "$name" FAIL INFRA_ERROR "could not read the audit log: $rearm"; return ;;
  esac
  record "$name" PASS OK "fired $(( t_fire - t_due ))s after due following reboot; stopped ${STOPPED_AFTER_MS}ms; $rearm"
}

# NOTE: $1 = 端末が起動した時刻 (ミリ秒)。理由を 1 行で出す。
# 張り直しの証拠あり 0 / 無し 1 / debuggable でない APK なので見られない 2 / 読めるはずなのに読めない 3
boot_rearm_check() {
  local who="" out="" rc=3 _
  for _ in 1 2 3; do
    who=$(adb shell run-as "$PKG" id 2>&1 | tr -d '\r')
    case "$who" in
      *uid=*)
        pull_audit_db "$OUT/reboot.db"
        if [ -s "$OUT/reboot.db/calendar-alarm.db" ]; then
          out=$("${CHECK[@]}" boot-rearm "$OUT/reboot.db/calendar-alarm.db" "$1")
          rc=$?
          [ "$rc" != 0 ] || break
        else
          out="audit DB export failed"
          rc=3
        fi ;;
      *"not debuggable"*)
        echo "BOOT_REARM NOT CHECKED (APK is not debuggable, run-as refused)"; return 2 ;;
      *)
        out="run-as failed: $(tr '\n' ' ' <<<"$who")"
        rc=3 ;;
    esac
    # NOTE: アプリが書いている間に写すと欠けた DB になりうるので、証拠が無い時も写し直して確かめる
    sleep 2
  done
  echo "$out"
  return "$rc"
}

# NOTE: DB は端末保護領域にある (#266)。移す前の版 (陰性対照) は通常の領域にあるので、無ければそちらを読む。
# 本体と WAL を別の置き場から取ると壊れた DB になるので、置き場ごとにまとめて取る。
# adb exec-out は端末の側のエラー文を標準出力に混ぜるので、無いファイルのエラー文は端末の側で捨てる
pull_audit_db() {
  local d=$1 dir f
  mkdir -p "$d"
  for dir in "/data/user_de/0/$PKG/databases" databases; do
    for f in calendar-alarm.db calendar-alarm.db-wal calendar-alarm.db-shm; do
      adb exec-out "run-as $PKG cat '$dir/$f' 2>/dev/null" > "$d/$f" 2>/dev/null
      [ -s "$d/$f" ] || rm -f "$d/$f"
    done
    [ ! -s "$d/calendar-alarm.db" ] || return 0
  done
}

export_audit() {
  local d="$OUT/db"
  pull_audit_db "$d"
  if [ -s "$d/calendar-alarm.db" ]; then
    "${CHECK[@]}" audit "$d/calendar-alarm.db" > "$OUT/audit_log.tsv" 2>&1 || true
  else
    echo "audit DB export failed" > "$OUT/audit_log.tsv"
  fi
}

# NOTE: 最初と、再起動の後の 2 回当てる (stayon などが再起動で戻っても同じ条件で判定するため)
apply_device_setup() {
  sh_ appops set "$PKG" SYSTEM_ALERT_WINDOW allow
  sh_ appops set "$PKG" USE_FULL_SCREEN_INTENT allow
  sh_ appops set "$PKG" SCHEDULE_EXACT_ALARM allow >/dev/null 2>&1
  sh_ settings put system screen_off_timeout 1800000
  adb shell svc power stayon true
  sh_ settings put global heads_up_notifications_enabled 1
}

# 端末の API が期待と違えば止める (EXPECT_DEVICE_SDK が空なら確かめない)。
# CI が「API 36 で確かめた」と言えるのは、ここを通った時だけ (#395)
device_sdk_ok() {
  local want=${EXPECT_DEVICE_SDK:-} got
  got=$(sh_ getprop ro.build.version.sdk)
  log "device sdk=$got (expected: ${want:-any})"
  [ -z "$want" ] || [ "$got" = "$want" ]
}

# NOTE: $1 = 何回目の投稿か、$2 = 札 (同じ札で出すと同じ通知キーになる)、$3 = 本文。
# 投稿できなかった回を「鳴らなかった」と数えないよう、失敗は結果を記録して 1 を返す
post_notification() {
  local out rc=0
  out=$(sh_ "cmd notification post -t CATEST '$2' '$3'") || rc=$?
  log "repost: post $1 '$3' (exit $rc): $(tr '\n' ' ' <<<"$out")"
  [ "$rc" = 0 ] || { record repost FAIL INFRA_ERROR "post $1 failed (exit $rc)"; return 1; }
}

# NOTE: $1 = 何回目の投稿か。鳴動を 3 つの検出器で確かめてから止める。失敗は結果を記録して 1 を返す
repost_ring_and_stop() {
  if ! wait_fire 15; then
    capture "$OUT/repost.ring$1.no_fire"
    record repost FAIL NO_FIRE "post $1 did not ring within 15s"; return 1
  fi
  if ! confirm_ringing repost "$OUT/repost.ring$1"; then
    cleanup_ring; return 1
  fi
  harness_dismiss
  if ! wait_stopped "$(now_ms)" 3000; then
    cleanup_ring
    record repost FAIL NOT_STOPPED "post $1: state after stop (players service notif)=${LAST_STATE}"; return 1
  fi
  log "repost: post $1 rang and stopped"
}

# 鳴らないはずの 2 回目の後。wait_fire は adb が失敗した時も「出ていない」と返すので、
# 状態を採れて何も無い時だけ「鳴らなかった」と読む。それ以外は結果を記録して 1 を返す
confirm_silent() {
  local st
  st=$(stop_state_retry)
  # shellcheck disable=SC2086
  case "$("${CHECK[@]}" start-state $st)" in
    clean) return 0 ;;
    unknown) record repost FAIL INFRA_ERROR "could not capture state after post 2 (players service notif)=$st" ;;
    *) cleanup_ring; record repost FAIL REPOSTED "post 2 (same content) rang (players service notif)=$st" ;;
  esac
  return 1
}

# 止めて 10 分以内の同じ通知キーの投稿が、内容が変わった時だけ鳴るか (#384)。
# 2 回目は 60 秒の間隔を過ぎてから出す (間隔の中だと、10 分の窓の判定まで届かない)。4 回目は間隔の中で出す
scenario_repost() {
  local name=repost since who tag tsv="$OUT/repost_audit.tsv" skip new _
  local rang="posts 1,3,4 rang and post 2 did not"
  unlock_screen
  sh_ cmd notification allow_listener "$PKG/$PKG.engine.NotificationAlarmService"
  if ! sh_ am broadcast --include-stopped-packages -n "$HARNESS" -a $PKG.emu.RULE | grep -q 'result=1\b'; then
    record "$name" FAIL RULE_FAILED "harness could not save the notification rule"; return
  fi
  sleep 5
  since=$(( $(sh_ date +%s) * 1000 ))
  # NOTE: 通しごとに札を変える。同じ端末で 10 分以内に流し直すと、前の通しの印が残って 1 回目の結果が狂う
  tag="ca384-$(now_ms)"
  # NOTE: screenrecord は 175 秒で切れるので、2 本に分ける
  start_recording "$name"
  post_notification 1 "$tag" 'code 111111' || { stop_recording "$name"; return; }
  repost_ring_and_stop 1 || { stop_recording "$name"; return; }
  sleep 70
  post_notification 2 "$tag" 'code 111111' || { stop_recording "$name"; return; }
  if wait_fire 15; then
    cleanup_ring; stop_recording "$name"
    record "$name" FAIL REPOSTED "post 2 (same content) rang"; return
  fi
  confirm_silent || { stop_recording "$name"; return; }
  stop_recording "$name"
  start_recording "${name}2"
  sleep 55
  post_notification 3 "$tag" 'code 222222' || { stop_recording "${name}2"; return; }
  repost_ring_and_stop 3 || { stop_recording "${name}2"; return; }
  sleep 20
  post_notification 4 "$tag" 'code 333333' || { stop_recording "${name}2"; return; }
  repost_ring_and_stop 4 || { stop_recording "${name}2"; return; }
  stop_recording "${name}2"
  # NOTE: R8 後の APK は debuggable でなく記録を読めない。鳴った・鳴らないは上で確かめ済み
  who=$(adb shell run-as "$PKG" id 2>&1 | tr -d '\r')
  case "$who" in
    *uid=*) ;;
    *"not debuggable"*)
      record "$name" PASS OK "$rang; audit NOT CHECKED (APK is not debuggable, run-as refused)"; return ;;
    *)
      record "$name" FAIL INFRA_ERROR "run-as failed: $(tr '\n' ' ' <<<"$who")"; return ;;
  esac
  # NOTE: アプリが書いている間に写すと欠けた DB になりうるので、合わない時は写し直す
  for _ in 1 2 3; do
    : > "$tsv"
    pull_audit_db "$OUT/repost.db"
    [ ! -s "$OUT/repost.db/calendar-alarm.db" ] || "${CHECK[@]}" audit "$OUT/repost.db/calendar-alarm.db" "$since" > "$tsv" 2>&1
    skip=$(grep -c $'\tNF_REPOST_SKIP\t' "$tsv")
    new=$(grep -c $'\tNF_NEW_CONTENT\t' "$tsv")
    [ "$skip" != 1 ] || [ "$new" != 2 ] || break
    sleep 2
  done
  if [ ! -s "$OUT/repost.db/calendar-alarm.db" ]; then
    record "$name" FAIL INFRA_ERROR "audit DB export failed"
  elif [ "$skip" = 1 ] && [ "$new" = 2 ]; then
    record "$name" PASS OK "$rang; NF_REPOST_SKIP=1 NF_NEW_CONTENT=2"
  else
    record "$name" FAIL AUDIT "NF_REPOST_SKIP=$skip NF_NEW_CONTENT=$new (expected 1 and 2)"
  fi
}

# NOTE: $1 = 何秒後に始まるか。作った予定の id を出す
add_event() {
  local out
  out=$(sh_ am broadcast --include-stopped-packages -n "$HARNESS" \
    -a $PKG.emu.EVENT_ADD --ei seconds "$1" --es label EmuEventDelete)
  log "event add: $out"
  echo "$out" | sed -n 's/.*result=1, data="\([0-9]*\)".*/\1/p'
}

# NOTE: $1 = 予定の id。消せなければ 1
delete_event() {
  local out
  out=$(sh_ am broadcast --include-stopped-packages -n "$HARNESS" -a $PKG.emu.EVENT_DELETE --es id "$1")
  log "event delete: $out"
  grep -q 'result=1\b' <<<"$out"
}

# 止めた後の鳴り直し (#483) が消していない予定では今までどおり付き、予定を消すと鳴動が止まって二度と鳴らないか (#567)。
# 鳴り直しを先に見るのは、鳴り直しが元から付かない状態を「消したら鳴らない」と読み違えないため
scenario_event_delete() {
  local name=event_delete p="$OUT/event_delete" id t_stop t_delete gap st kind
  unlock_screen
  start_recording "$name"
  id=$(add_event 60)
  [ -n "$id" ] || { stop_recording "$name"; record "$name" FAIL SCHEDULE_FAILED "harness could not add the calendar event"; return; }
  if ! wait_fire 150; then
    capture "$p.no_fire"; stop_recording "$name"
    record "$name" FAIL NO_FIRE "the event alarm did not ring within 150s ($id)"; return
  fi
  if ! confirm_ringing "$name" "$p.first"; then cleanup_ring; stop_recording "$name"; return; fi
  harness_dismiss
  t_stop=$(now_ms)
  if ! wait_stopped "$t_stop" 3000; then
    cleanup_ring; stop_recording "$name"
    record "$name" FAIL NOT_STOPPED "state after stop (players service notif)=${LAST_STATE}"; return
  fi
  stop_recording "$name"
  # NOTE: screenrecord は 175 秒で切れるので、鳴り直しの手前から撮り直す
  sleep 80
  start_recording "${name}2"
  if ! wait_fire 100; then
    capture "$p.no_rering"; stop_recording "${name}2"
    record "$name" FAIL RERING_MISSING "the alarm of a live event did not ring again within 180s after stop ($id)"; return
  fi
  gap=$(( $(now_ms) - t_stop ))
  if [ "$gap" -lt 110000 ]; then
    cleanup_ring; stop_recording "${name}2"
    record "$name" FAIL RERING_EARLY "rang again ${gap}ms after stop"; return
  fi
  if ! confirm_ringing "$name" "$p.rering"; then cleanup_ring; stop_recording "${name}2"; return; fi
  if ! delete_event "$id"; then
    cleanup_ring; stop_recording "${name}2"
    record "$name" FAIL EVENT_DELETE_FAILED "harness could not delete the calendar event ($id)"; return
  fi
  t_delete=$(now_ms)
  # NOTE: 止めるのは変更の知らせを受けた再同期なので、停止ボタンの 3 秒より長く待つ
  if ! wait_stopped "$t_delete" 30000; then
    capture "$p.after_delete"; cleanup_ring; stop_recording "${name}2"
    record "$name" FAIL RINGS_AFTER_DELETE "still ringing 30s after the event was deleted (players service notif)=${LAST_STATE}"; return
  fi
  stop_recording "${name}2"
  if wait_fire 150; then
    capture "$p.rang_again"; cleanup_ring
    record "$name" FAIL RERING_AFTER_DELETE "rang again after the event was deleted ($id)"; return
  fi
  st=$(stop_state_retry)
  # shellcheck disable=SC2086
  kind=$("${CHECK[@]}" start-state $st)
  case "$kind" in
    clean) record "$name" PASS OK "rang again $(( gap / 1000 ))s after stop; stopped ${STOPPED_AFTER_MS}ms after delete; silent for 150s" ;;
    unknown) record "$name" FAIL INFRA_ERROR "could not capture state after delete (players service notif)=$st" ;;
    *) cleanup_ring; record "$name" FAIL RERING_AFTER_DELETE "rang again after delete (players service notif)=$st" ;;
  esac
}

# ---------- 本体 ----------

log "booted: $(sh_ getprop ro.build.fingerprint)"
device_sdk_ok || { log "device sdk mismatch"; exit 1; }
adb install -r -g "$APK" > "$OUT/install.txt" 2>&1 || { cat "$OUT/install.txt"; exit 1; }
# 陰性対照の古い APK は ID が違う。入った方の ID に合わせる
if ! sh_ pm path "$PKG" | grep -q '^package:'; then
  PKG=com.calendaralarm
  HARNESS="$PKG/.emu.EmuHarnessReceiver"
fi
log "package=$PKG"
APP_UID=$(sh_ pm list packages -U "$PKG" | sed -n "s/^package:$PKG uid:\([0-9]*\).*/\1/p" | head -1)
log "app uid=$APP_UID"
# uid が取れないと音の検出器が常に 0 を返し、停止の判定が素通りになる
[ -n "$APP_UID" ] || { log "could not resolve app uid; audio probe would be blind"; exit 1; }
sh_ pm grant "$PKG" android.permission.POST_NOTIFICATIONS
apply_device_setup
{
  echo "--- appops"; sh_ appops get "$PKG"
  echo "--- permissions"; sh_ dumpsys package "$PKG" | grep -E "granted=|USE_FULL_SCREEN_INTENT|SYSTEM_ALERT_WINDOW"
} > "$OUT/permissions.txt" 2>&1
sh_ pm list packages > "$OUT/packages.txt" 2>&1

if wait_media_scan; then
  for sc in "${SCENARIOS[@]}"; do
    log "=== scenario: $sc ==="
    ensure_clean_start "$sc" || continue
    "scenario_$sc"
  done
else
  for sc in "${SCENARIOS[@]}"; do
    record "$sc" FAIL INFRA_ERROR "media scan did not complete within 90s; scenario skipped"
  done
fi

export_audit
sh_ logcat -d -v threadtime > "$OUT/logcat.txt" 2>&1

{
  echo "## alarm stop E2E (emulator)"
  echo
  echo "- device: $(sh_ getprop ro.build.fingerprint)"
  echo "- sdk: $(sh_ getprop ro.build.version.sdk)"
  echo "- apk: $APK"
  echo
  echo "| scenario | result | code | detail |"
  echo "|---|---|---|---|"
  awk -F'\t' '{printf "| %s | %s | %s | %s |\n", $1, $2, $3, $4}' "$OUT/results.tsv"
} > "$OUT/summary.md"
cat "$OUT/summary.md"

if grep -q $'\tFAIL\t' "$OUT/results.tsv"; then exit 1; fi
exit 0
