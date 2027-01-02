#!/usr/bin/env bash
# stop_state_retry / state_capture_failed (run_scenarios.sh, #375) の採り直しループの単体テスト。
# run_scenarios.sh は実行すると adb に触るので、関数の定義だけを取り出し、
# adb・sleep・timeout・stop_state を差し替えて (エミュレータ無しで) 呼ぶ。
#   bash scripts/emulator/test_run_scenarios_retry.sh
set -uo pipefail

HERE=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
SRC="$HERE/run_scenarios.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

# 関数 1 つ分 (行頭の "name() {" から、行頭の "}" まで) を取り出す
extract() {
  awk -v n="$1" '$0 == n "() {" { p = 1 } p { print } p && $0 == "}" { exit }' "$SRC"
}
for fn in stop_state_retry state_capture_failed media_scan_complete device_sdk_ok; do
  extract "$fn" > "$work/$fn.sh"
  if [ ! -s "$work/$fn.sh" ]; then echo "FAIL: $fn が $SRC に見つからない" >&2; exit 1; fi
  # shellcheck disable=SC1090
  . "$work/$fn.sh"
done

CHECK=(python3 "$HERE/emu_check.py")
adb() { :; }
# device_sdk_ok の確かめ用。端末の SDK を返すふりをする (空なら読めない場合)
sh_() { echo "${FAKE_SDK:-}"; }
sleep() { :; }
timeout() { :; }
log() { :; }
# stop_state の代わり: $SEQ (空白区切りでなく '|' 区切り) を 1 回ごとに 1 つ返し、呼ばれた回数を数える。
# 使い切ったら最後の値を返し続ける。$(...) の中 (サブシェル) で呼ばれるので回数はファイルで持つ
stop_state() {
  local n
  n=$(cat "$work/count" 2>/dev/null || echo 0)
  n=$((n + 1))
  echo "$n" > "$work/count"
  local IFS='|' vals
  read -ra vals <<<"$SEQ"
  local i=$((n - 1))
  [ "$i" -lt "${#vals[@]}" ] || i=$((${#vals[@]} - 1))
  echo "${vals[$i]}"
}

fail=0
check() { # name seq expected_result expected_captures
  local name=$1 got n
  SEQ=$2
  echo 0 > "$work/count"
  got=$(stop_state_retry)
  n=$(cat "$work/count")
  if [ "$got" = "$3" ] && [ "$n" = "$4" ]; then
    echo "ok   $name (result='$got' captures=$n)"
  else
    echo "FAIL $name: result='$got' captures=$n (want '$3' / $4)" >&2
    fail=1
  fi
}

check "err,err,ok → 3 回目で採れる" "err err err|err err err|1 1 1" "1 1 1" 3
check "ずっと err → 初回+採り直し3回で諦める" "err err err" "err err err" 4
check "0 1 1 は採り直さない (鳴っていないものを通さない)" "0 1 1" "0 1 1" 1
check "初回から採れる値はそのまま" "1 1 1" "1 1 1" 1

# state_capture_failed: err なら 0 (採取失敗)、採れた値なら 1
if state_capture_failed "err err err"; then echo "ok   state_capture_failed err"; else echo "FAIL state_capture_failed err" >&2; fail=1; fi
if state_capture_failed "0 1 1"; then echo "FAIL state_capture_failed 0 1 1" >&2; fail=1; else echo "ok   state_capture_failed 0 1 1"; fi

# 呼び出し側 (run_scenarios.sh の 3 か所) の並び: stop_state_retry → state_capture_failed →
# FAIL INFRA_ERROR → probes_ringing。採取失敗を probes_ringing より先に INFRA_ERROR にしないと、
# 採れなかっただけの回が PROBE_PRECONDITION (鳴っていない) に化ける。行番号は grep で拾うので、行が動いても追従する。
# 行頭 (空白の後) が # の行は数えない。コメントにして殺した行を「ある」と読まないため
lines_of() { grep -nE "$1" "$SRC" | grep -vE '^[0-9]+:[[:space:]]*#' | cut -d: -f1; }
# INFRA_ERROR の枝が return で抜けることも留める。return が無いと、採取失敗を記録したあと
# probes_ringing へ落ちて、同じ回に PROBE_PRECONDITION をもう 1 件記録する。
# 見るのは「if state_capture_failed の行の次から最初の fi まで」の、コメントでない最後の行。
# 出力は "fi の行番号<TAB>その行"。枝の中に if を入れ子にしたら、ここも直すこと
branch_last_cmd() {
  awk -v from="$1" '
    NR <= from { next }
    /^[ \t]*#/ { next }
    /^[ \t]*fi[ \t]*$/ { print NR "\t" last; exit }
    { last = $0 }
  ' "$SRC"
}
ends_with_return='(^|;)[[:space:]]*return( 1)?[[:space:]]*$'
mapfile -t L_RETRY < <(lines_of 'st=\$\(STATE_KEEP="[^"]*" stop_state_retry\)')
mapfile -t L_CAPFAIL < <(lines_of '^[[:space:]]*if state_capture_failed "\$st"; then')
mapfile -t L_INFRA < <(lines_of 'record "\$name" FAIL INFRA_ERROR "could not capture pre-stop')
mapfile -t L_PROBES < <(lines_of '^[[:space:]]*if ! probes_ringing "\$a" "\$s" "\$n"; then')
sites=${#L_RETRY[@]}
if [ "$sites" -ne 3 ] || [ "${#L_CAPFAIL[@]}" -ne "$sites" ] || [ "${#L_INFRA[@]}" -ne "$sites" ] || [ "${#L_PROBES[@]}" -ne "$sites" ]; then
  echo "FAIL 呼び出し側の数が揃わない: retry=${#L_RETRY[@]} capfail=${#L_CAPFAIL[@]} infra=${#L_INFRA[@]} probes=${#L_PROBES[@]} (want 各 3)" >&2
  fail=1
else
  for i in $(seq 0 $((sites - 1))); do
    r=${L_RETRY[$i]} c=${L_CAPFAIL[$i]} f=${L_INFRA[$i]} p=${L_PROBES[$i]}
    next=${L_RETRY[$((i + 1))]:-999999}
    if [ "$r" -lt "$c" ] && [ "$c" -lt "$f" ] && [ "$f" -lt "$p" ] && [ "$p" -lt "$next" ]; then
      echo "ok   呼び出し側 $((i + 1)) の順序 (L$r retry < L$c state_capture_failed < L$f INFRA_ERROR < L$p probes_ringing)"
    else
      echo "FAIL 呼び出し側 $((i + 1)) の順序: retry=L$r capfail=L$c infra=L$f probes=L$p (want 昇順、次の呼び出し L$next より前)" >&2
      fail=1
    fi
    e='' last=''
    IFS=$'\t' read -r e last < <(branch_last_cmd "$c")
    if [ -n "$e" ] && [ "$f" -lt "$e" ] && [ "$e" -lt "$p" ] && [[ "$last" =~ $ends_with_return ]]; then
      echo "ok   呼び出し側 $((i + 1)) の INFRA_ERROR の枝は return で抜ける (L$c if 〜 L$e fi)"
    else
      echo "FAIL 呼び出し側 $((i + 1)) の INFRA_ERROR の枝が return で抜けない: if=L$c infra=L$f fi=L${e:-?} probes=L$p 最後の行='$last'" >&2
      fail=1
    fi
  done
fi


# media_scan_complete は 0件の走査完了を採用しない。起動直後に先に出る
# found 0 items の行で通すと、system 音の登録前に最初の鳴動を予約してしまう
scan_fixture() {
  cat > "$work/scan-logcat.txt"
}
check_scan() { # name fixture expected_rc expected_fragment
  local name=$1 fixture=$2 want_rc=$3 want=$4 got rc
  scan_fixture <<<"$fixture" >/dev/null
  adb() { cat "$work/scan-logcat.txt"; }
  if got=$(media_scan_complete); then
    rc=0
  else
    rc=$?
  fi
  if [ "$rc" = "$want_rc" ] && [[ "$got" == *"$want"* ]]; then
    echo "ok   $name"
  else
    echo "FAIL $name: rc=$rc got='$got' (want rc=$want_rc fragment='$want')" >&2
    fail=1
  fi
}
check_scan "found 0 items だけなら未完" '12-18 19:09:01.292 I MediaProvider: Scanned internal due to REASON_MOUNTED, found 0 items in 8ms' 1 ''
check_scan "0件の後の227件を採用する" '12-18 19:09:01.292 I MediaProvider: Scanned internal due to REASON_MOUNTED, found 0 items in 8ms
12-18 19:09:25.423 I MediaProvider: Scanned internal due to REASON_MOUNTED, found 227 items in 24120ms' 0 'found 227 items'

# メディア走査待ちは最初のシナリオの前にあること。後ろにあると unlocked が
# MediaScanner の完了と競合し、音だけ 0 の PROBE_PRECONDITION になる
l_wait=$(grep -nE '^if wait_media_scan; then$' "$SRC" | cut -d: -f1)
l_loop=$(grep -nE '^[[:space:]]*for sc in "\$\{SCENARIOS\[@\]\}"; do$' "$SRC" | head -1 | cut -d: -f1)
if [ -n "$l_wait" ] && [ -n "$l_loop" ] && [ "$l_wait" -lt "$l_loop" ]; then
  echo "ok   wait_media_scan はシナリオループより前 (L$l_wait < L$l_loop)"
else
  echo "FAIL wait_media_scan がシナリオループより前に無い: wait=L${l_wait:-?} loop=L${l_loop:-?}" >&2
  fail=1
fi

# device_sdk_ok: CI が「その API で確かめた」と言えるのはこの確かめを通った時だけ (#395)
check_sdk() { # name expect fake_sdk want_rc
  local name=$1 want_rc=$4 rc
  EXPECT_DEVICE_SDK=$2 FAKE_SDK=$3 device_sdk_ok >/dev/null 2>&1
  rc=$?
  if [ "$rc" = "$want_rc" ]; then
    echo "ok   $name"
  else
    echo "FAIL $name: rc=$rc (want $want_rc)" >&2
    fail=1
  fi
}
check_sdk "device_sdk_ok: 期待が空なら何でも通す" "" 35 0
check_sdk "device_sdk_ok: 期待と同じなら通す" 36 36 0
check_sdk "device_sdk_ok: 期待と違えば止める" 36 35 1
check_sdk "device_sdk_ok: 端末から読めなければ止める" 36 "" 1

# NOTE: 行の並びだけを見ると、呼び出しを if false で囲んでも通る。device_sdk_ok の定義から
# adb install の行までを取り出し、adb を差し替えて実際に流す
awk '$0 == "device_sdk_ok() {" { p = 1 } p { print } p && /^[^#]*adb +install / { exit }' "$SRC" > "$work/sdk-gate.sh"
check_gate() { # name fake_sdk want_rc want_installs
  local rc installs
  : > "$work/installs"
  (
    adb() { [ "$1" != install ] || echo install >> "$work/installs"; }
    OUT=$work APK=app.apk EXPECT_DEVICE_SDK=36 FAKE_SDK=$2
    # shellcheck disable=SC1091
    . "$work/sdk-gate.sh"
  ) >/dev/null 2>&1
  rc=$?
  installs=$(wc -l < "$work/installs" | tr -d ' ')
  if [ "$rc" = "$3" ] && [ "$installs" = "$4" ]; then
    echo "ok   $1"
  else
    echo "FAIL $1: rc=$rc installs=$installs (want $3 / $4)" >&2
    fail=1
  fi
}
check_gate "端末の API が期待と違えば、アプリを入れずに終了コード 1 で止まる" 35 1 0
check_gate "端末の API が期待と同じなら、アプリを入れる" 36 0 1

# ---------- snooze / reboot (#356) ----------
# NOTE: 時計と端末を差し替えて、シナリオを最初から最後まで流す。時計は sleep でだけ進む
SCENARIO_FNS=(schedule harness_dismiss harness_snooze boot_id wait_boot wait_user_unlocked wait_fire wait_stopped record
  probes_ringing cleanup_ring confirm_ringing apply_device_setup boot_rearm_check pull_audit_db scenario_snooze scenario_reboot
  post_notification repost_ring_and_stop confirm_silent scenario_repost
  add_event delete_event scenario_event_delete)
for fn in "${SCENARIO_FNS[@]}"; do
  extract "$fn" > "$work/$fn.sh"
  # NOTE: 1 行で書いた関数は extract が拾えない
  [ "$fn" != boot_id ] && [ "$fn" != probes_ringing ] || grep "^$fn() {.*}\$" "$SRC" > "$work/$fn.sh"
  if [ ! -s "$work/$fn.sh" ]; then echo "FAIL: $fn が $SRC に見つからない" >&2; exit 1; fi
done

grep -E '^(REBOOT_LATE_S|REBOOT_MARGIN_S|SNOOZE_LATE_MS)=' "$SRC" > "$work/limits.sh"

# NOTE: 端末の時計は 1000 秒から始まり、再起動を頼むのは約 1012 秒、起動するのはその 10 秒後。再起動の後の記録を 1100 秒に、
# 落ちる直前の再同期を 1015 秒に置く
python3 - "$work" <<'PY'
import sqlite3, sys
rearm, resync = ("BOOT_REARM", "reason=boot armed=1"), ("RESYNC", "via=boot")
for name, rows in {
    "first": [rearm, resync], "after_resync": [resync, rearm], "missing": [], "zero": [("BOOT_REARM", "reason=boot armed=0"), resync],
}.items():
    con = sqlite3.connect(f"{sys.argv[1]}/audit.{name}.db")
    con.execute("CREATE TABLE audit_log (id INTEGER PRIMARY KEY AUTOINCREMENT, atMillis INTEGER, action TEXT, detail TEXT)")
    con.execute("INSERT INTO audit_log (atMillis, action, detail) VALUES (900000, 'BOOT_REARM', 'reason=old armed=1')")
    con.execute("INSERT INTO audit_log (atMillis, action, detail) VALUES (1015000, 'RESYNC', 'via=before_reboot')")
    con.executemany("INSERT INTO audit_log (atMillis, action, detail) VALUES (1100000, ?, ?)", rows)
    con.commit()
# repost の合格の形 (落とした出し直し 1 行、内容が変わって鳴らした 2 行)。500 秒の行は通しより前の物で、数えない
con = sqlite3.connect(f"{sys.argv[1]}/audit.repost.db")
con.execute("CREATE TABLE audit_log (id INTEGER PRIMARY KEY AUTOINCREMENT, atMillis INTEGER, action TEXT, detail TEXT)")
con.executemany("INSERT INTO audit_log (atMillis, action, detail) VALUES (?, ?, 'x')",
                [(500000, "NF_REPOST_SKIP"), (9100000, "NF_REPOST_SKIP"), (9100000, "NF_NEW_CONTENT"), (9100000, "NF_NEW_CONTENT")])
con.commit()
PY

fake_now() { echo "$(<"$work/clock")"; }
fake_set() { echo "$2" > "$work/dev.$1"; }
fake_get() { echo "$(<"$work/dev.$1")"; }
# NOTE: 「何秒後」を時刻に直す。空 (鳴らない) は空のまま
fake_after() { if [ -n "$2" ]; then fake_set "$1" $(($(fake_now) + $2)); else fake_set "$1" ""; fi; }
fake_ringing() { local at; at=$(fake_get ring_at); [ -n "$at" ] && [ "$(fake_now)" -ge "$at" ]; }
fake_adb() {
  local now; now=$(fake_now)
  case "$*" in
    *"cmd notification post"*)
      local n all="$*" tag
      n=$(($(fake_get posts) + 1))
      fake_set posts "$n"
      tag=${all#*-t CATEST }
      tag=${tag%% *}
      echo "${tag//\'/}" >> "$work/tags"
      [ "${POST_FAILS:-}" != "$n" ] || return 1
      [[ " ${RINGS-1 3 4} " != *" $n "* ]] || fake_after ring_at 1 ;;
    *emu.RULE*) echo 'Broadcast completed: result=1' ;;
    "shell date +%s") echo "$now" ;;
    *emu.SCHEDULE*)
      fake_after ring_at "${FIRST_RING-$(sed 's/.*--ei seconds \([0-9]*\).*/\1/' <<<"$*")}"
      echo 'Broadcast completed: result=1, data="tm:1"' ;;
    *emu.SNOOZE*)
      if [ -n "${SNOOZE_REFUSED:-}" ]; then echo 'Broadcast completed: result=2, data="IllegalStateException: x"'; return; fi
      echo 'Broadcast completed: result=1'
      [ -n "${SNOOZE_IGNORED:-}" ] || fake_after ring_at "${REFIRE_AFTER-60}" ;;
    *emu.EVENT_ADD*)
      if [ -n "${ADD_FAILS:-}" ]; then echo 'Broadcast completed: result=2, data="SecurityException: x"'; return; fi
      fake_set event 1
      fake_after ring_at "${FIRST_RING-60}"
      echo 'Broadcast completed: result=1, data="7"' ;;
    *emu.EVENT_DELETE*)
      if [ -n "${DELETE_FAILS:-}" ]; then echo 'Broadcast completed: result=2, data="deleted=0"'; return; fi
      echo 'Broadcast completed: result=1, data="deleted=1"'
      [ -n "${DELETE_IGNORED:-}" ] || fake_after ring_at "${RING_AFTER_DELETE-}" ;;
    *emu.DISMISS*)
      if [ -z "${STOP_IGNORED:-}" ]; then
        fake_set ring_at ""
        # 予定の鳴動だけ、止めた後に鳴り直す
        [ "$(fake_get event)" != 1 ] || fake_after ring_at "${RERING_AFTER-120}"
      fi ;;
    reboot)
      [ -n "${REBOOT_IGNORED:-}" ] || { fake_after boot_done "${BOOT_SECS:-40}"; fake_after boot_at 10; }
      [ -z "${RING_AFTER_REBOOT+x}" ] || fake_after ring_at "$RING_AFTER_REBOOT" ;;
    *boot_id*) if [ -z "$(fake_get boot_done)" ]; then echo old; else echo new; fi ;;
    *sys.boot_completed*) if [ -z "$(fake_get boot_done)" ] || [ "$now" -ge "$(fake_get boot_done)" ]; then echo 1; fi ;;
    *"appops set"*) echo appops >> "$work/setup" ;;
    *get-started-user-state*) echo "${USER_STATE_AFTER:-RUNNING_UNLOCKED}" ;;
    "shell echo "*"date +%s"*"/proc/uptime"*)
      echo "$([ -n "${CLOCK_UNREADABLE:-}" ] || echo "$now") $([ -n "${UPTIME_UNREADABLE:-}" ] || echo "$((now - $(fake_get boot_at))).25 9.00")" ;;
    *"run-as jp.calendaralarm.app id"*) echo "${RUN_AS:-uid=10190(u0_a190) gid=10190(u0_a190)}" ;;
    *"cat '/data/user_de/0/jp.calendaralarm.app/databases/calendar-alarm.db' 2>/dev/null")
      [ -n "${OLD_DB_PLACE:-}" ] || cat "$work/audit.${AUDIT:-first}.db" 2>/dev/null ;;
    *"cat 'databases/calendar-alarm.db' 2>/dev/null")
      [ -z "${OLD_DB_PLACE:-}" ] || cat "$work/audit.${AUDIT:-first}.db" 2>/dev/null ;;
  esac
}
check_scenario() { # scenario want_result want_code want_detail [VAR=値 ...]
  local sc=$1 want=$2 code=$3 detail=$4 got
  shift 4
  echo "${START_AT:-1000}" > "$work/clock"
  : > "$work/dev.ring_at"; : > "$work/dev.boot_done"; echo 0 > "$work/dev.boot_at"; : > "$work/results.tsv"; : > "$work/setup"
  echo 0 > "$work/dev.posts"; echo 0 > "$work/dev.event"; : > "$work/tags"
  rm -rf "$work/reboot.db" "$work/repost.db"
  (
    for v in "$@"; do declare "$v"; done
    # shellcheck disable=SC1091
    . "$work/limits.sh"
    for f in "${SCENARIO_FNS[@]}"; do
      # shellcheck disable=SC1090
      . "$work/$f.sh"
    done
    OUT=$work PKG=jp.calendaralarm.app HARNESS=h
    date() { if [ "$1" = +%s ]; then fake_now; else echo "$(fake_now)000"; fi; }
    now_ms() { date +%s%3N; }
    sleep() { local s=${1%%.*}; [ "$s" -gt 0 ] || s=1; echo $(($(fake_now) + s)) > "$work/clock"; }
    timeout() { shift; "$@"; }
    adb() { fake_adb "$@"; }
    sh_() { fake_adb shell "$@"; }
    # NOTE: BLIND_POST の回の後は、鳴動サービスを見る adb だけが失敗したふりをする
    service_alive() { [ "${BLIND_POST:-}" != "$(fake_get posts)" ] && fake_ringing; }
    stop_state() {
      if [ -n "${BLIND_STATE:-}" ] && [ "${BLIND_POST:-}" = "$(fake_get posts)" ]; then echo "$BLIND_STATE"
      elif fake_ringing; then echo "${RING_STATE:-1 1 1}"; else echo "0 0 0"; fi
    }
    unlock_screen() { :; }; capture() { :; }; start_recording() { :; }; stop_recording() { :; }
    "scenario_$sc"
  ) >/dev/null 2>"$work/scenario.err"
  got=$(cat "$work/results.tsv")
  if [ "$(wc -l < "$work/results.tsv" | tr -d ' ')" = 1 ] && [[ "$got" == "$sc"$'\t'"$want"$'\t'"$code"$'\t'*"$detail"* ]]; then
    echo "ok   $sc → $want $code${*:+ ($*)}"
  else
    echo "FAIL $sc ($*): got='$got' (want $want $code '$detail')" >&2
    cat "$work/scenario.err" >&2
    fail=1
  fi
}
check_scenario snooze PASS OK "refired 60s after snooze"
check_scenario snooze FAIL NO_FIRE "" FIRST_RING=
check_scenario snooze FAIL PROBE_PRECONDITION "0 1 1" "RING_STATE=0 1 1"
check_scenario snooze FAIL INFRA_ERROR "err err err" "RING_STATE=err err err"
check_scenario snooze FAIL SNOOZE_SEND_FAILED "" SNOOZE_REFUSED=1
check_scenario snooze FAIL SNOOZE_NOT_STOPPED "" SNOOZE_IGNORED=1
check_scenario snooze FAIL SNOOZE_NO_REFIRE "" REFIRE_AFTER=
check_scenario snooze FAIL SNOOZE_EARLY "" REFIRE_AFTER=30
check_scenario snooze PASS OK "refired 85s after snooze" REFIRE_AFTER=85
check_scenario snooze FAIL SNOOZE_LATE "limit 90000ms" REFIRE_AFTER=100
check_scenario snooze FAIL NOT_STOPPED "" STOP_IGNORED=1

check_scenario reboot PASS OK "BOOT_REARM armed=1 before the first RESYNC"
check_scenario reboot PASS OK "fired 0s after due"
if [ "$(wc -l < "$work/setup" | tr -d ' ')" = 3 ]; then
  echo "ok   reboot: 再起動の後に端末の設定を当て直す"
else
  echo "FAIL reboot: 再起動の後に端末の設定を当て直していない" >&2
  fail=1
fi
check_scenario reboot FAIL NO_FIRE_AFTER_REBOOT "" RING_AFTER_REBOOT=
check_scenario reboot FAIL FIRED_EARLY "" RING_AFTER_REBOOT=100
check_scenario reboot FAIL PROBE_PRECONDITION "0 1 1" "RING_STATE=0 1 1"
check_scenario reboot FAIL NOT_STOPPED "" STOP_IGNORED=1
check_scenario reboot FAIL INFRA_ERROR REBOOT_TIMEOUT BOOT_SECS=9999
check_scenario reboot FAIL INFRA_ERROR REBOOT_TIMEOUT REBOOT_IGNORED=1
check_scenario reboot FAIL INFRA_ERROR BOOT_TOO_SLOW BOOT_SECS=235
check_scenario reboot FAIL INFRA_ERROR BOOT_TOO_SLOW BOOT_SECS=210
# NOTE: 予定は 1240 秒、再起動は 1012 秒。鳴る時刻は再起動からの秒数で指す
check_scenario reboot PASS OK "fired 17s after due" RING_AFTER_REBOOT=245
check_scenario reboot FAIL FIRED_LATE "limit 20s" RING_AFTER_REBOOT=255
check_scenario reboot FAIL INFRA_ERROR "USER_LOCKED" USER_STATE_AFTER=RUNNING_LOCKED
check_scenario reboot FAIL INFRA_ERROR DEVICE_CLOCK_UNREADABLE CLOCK_UNREADABLE=1
check_scenario reboot FAIL INFRA_ERROR DEVICE_CLOCK_UNREADABLE UPTIME_UNREADABLE=1
check_scenario reboot FAIL REARM_NOT_PROVEN "RESYNC came before" AUDIT=after_resync
check_scenario reboot FAIL REARM_NOT_PROVEN "no BOOT_REARM" AUDIT=missing
check_scenario reboot FAIL REARM_NOT_PROVEN "RESYNC came before" AUDIT=zero
check_scenario reboot PASS OK "BOOT_REARM NOT CHECKED" "RUN_AS=run-as: package not debuggable: jp.calendaralarm.app"
check_scenario reboot FAIL INFRA_ERROR "run-as failed: error: closed" "RUN_AS=error: closed"
check_scenario reboot FAIL INFRA_ERROR "audit DB export failed" AUDIT=no_such_file
check_scenario reboot PASS OK "BOOT_REARM armed=1 before the first RESYNC" OLD_DB_PLACE=1

# ---------- repost (#384) ----------
check_scenario repost PASS OK "NF_REPOST_SKIP=1 NF_NEW_CONTENT=2" AUDIT=repost
tags=$(sort -u "$work/tags" | tr '\n' ' ')
START_AT=2000 check_scenario repost PASS OK "NF_REPOST_SKIP=1" AUDIT=repost
tags2=$(sort -u "$work/tags" | tr '\n' ' ')
# NOTE: 1 回の通しは同じ札 (同じ通知キー)、通しごとには別の札。同じ札だと前の通しの印が残って結果が狂う
if [ "$(wc -w <<<"$tags")" = 1 ] && [ "$(wc -w <<<"$tags2")" = 1 ] && [ "$tags" != "$tags2" ]; then
  echo "ok   repost: 札は通しの中で同じ、通しごとに別 ($tags/ $tags2)"
else
  echo "FAIL repost: 札が通しごとに変わらない: '$tags' '$tags2'" >&2
  fail=1
fi
check_scenario repost PASS OK "audit NOT CHECKED" "RUN_AS=run-as: package not debuggable: jp.calendaralarm.app"
check_scenario repost FAIL REPOSTED "post 2" AUDIT=repost "RINGS=1 2 3 4"
check_scenario repost FAIL NO_FIRE "post 3" AUDIT=repost "RINGS=1 4"
check_scenario repost FAIL AUDIT "NF_REPOST_SKIP=0" AUDIT=first
# 投稿そのものの失敗は「鳴らなかった」と数えない。記録を読めない R8 後の APK でも落ちる
for n in 1 2 3 4; do
  check_scenario repost FAIL INFRA_ERROR "post $n failed" POST_FAILS=$n "RUN_AS=run-as: package not debuggable: jp.calendaralarm.app"
done
# 鳴動を見る adb が失敗した間を「鳴らなかった」と数えない
check_scenario repost FAIL INFRA_ERROR "err err err" BLIND_POST=2 "BLIND_STATE=err err err" "RUN_AS=run-as: package not debuggable: jp.calendaralarm.app"
check_scenario repost FAIL REPOSTED "1 1 1" BLIND_POST=2 "RINGS=1 2 3 4" "RUN_AS=run-as: package not debuggable: jp.calendaralarm.app"

# ---------- event_delete (#567) ----------
check_scenario event_delete PASS OK "silent for 150s"
check_scenario event_delete FAIL SCHEDULE_FAILED "" ADD_FAILS=1
check_scenario event_delete FAIL NO_FIRE "" FIRST_RING=
check_scenario event_delete FAIL PROBE_PRECONDITION "0 1 1" "RING_STATE=0 1 1"
check_scenario event_delete FAIL NOT_STOPPED "" STOP_IGNORED=1
# 鳴り直しが付かない・早すぎる物を「消したら鳴らない」の合格にしない
check_scenario event_delete FAIL RERING_MISSING "" RERING_AFTER=
check_scenario event_delete FAIL RERING_EARLY "" RERING_AFTER=30
check_scenario event_delete FAIL EVENT_DELETE_FAILED "" DELETE_FAILS=1
check_scenario event_delete FAIL RINGS_AFTER_DELETE "1 1 1" DELETE_IGNORED=1
check_scenario event_delete FAIL RERING_AFTER_DELETE "" RING_AFTER_DELETE=120

# ---------- pull_audit_db (#266) ----------
# NOTE: 偽の端末のファイルを置いて、取り出しが本体と WAL を同じ置き場から取るかを見る。
# 本物の adb exec-out と同じく、端末の側のエラー文は標準出力に混ざり、終了コードは 0 になる
check_pull() { # 説明 want [端末のファイル ...]
  local name=$1 want=$2 got f
  shift 2
  rm -rf "$work/device" "$work/pulled"
  mkdir -p "$work/device/data/user_de/0/jp.calendaralarm.app/databases" "$work/device/databases" "$work/pulled"
  for f in "$@"; do echo "$f" > "$work/device/$f"; done
  # NOTE: 前の取り出しの残りも混ざらない
  echo stale > "$work/pulled/calendar-alarm.db-shm"
  (
    # shellcheck disable=SC1091
    . "$work/pull_audit_db.sh"
    PKG=jp.calendaralarm.app
    adb() {
      shift
      local cmd="$*"
      cmd=${cmd/#run-as jp.calendaralarm.app /}
      cmd=$(sed "s#'/data/#'data/#" <<<"$cmd")
      ( cd "$work/device" && sh -c "$cmd" 2>&1; true )
    }
    pull_audit_db "$work/pulled"
  )
  got=$(cd "$work/pulled" && for f in *; do [ ! -e "$f" ] || echo "$f=$(cat "$f")"; done | tr '\n' ' ')
  if [ "$got" = "$want" ]; then
    echo "ok   $name"
  else
    echo "FAIL $name: got='$got' (want '$want')" >&2
    fail=1
  fi
}
DE=data/user_de/0/jp.calendaralarm.app/databases/calendar-alarm.db
CE=databases/calendar-alarm.db
check_pull "DB は端末保護領域から取り、通常の領域に残った WAL を混ぜない" \
  "calendar-alarm.db=$DE " "$DE" "$CE" "$CE-wal"
check_pull "端末保護領域の WAL も取る" \
  "calendar-alarm.db=$DE calendar-alarm.db-wal=$DE-wal " "$DE" "$DE-wal"
check_pull "DB を移す前の版 (陰性対照) は通常の領域から取る" \
  "calendar-alarm.db=$CE calendar-alarm.db-shm=$CE-shm calendar-alarm.db-wal=$CE-wal " "$CE" "$CE-wal" "$CE-shm"
check_pull "どちらにも無ければ何も残さない" ""

exit "$fail"
