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

# 呼び出し側 (run_scenarios.sh の 2 か所) の並び: stop_state_retry → state_capture_failed →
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
ends_with_return='(^|;)[[:space:]]*return[[:space:]]*$'
mapfile -t L_RETRY < <(lines_of 'st=\$\(STATE_KEEP="[^"]*" stop_state_retry\)')
mapfile -t L_CAPFAIL < <(lines_of '^[[:space:]]*if state_capture_failed "\$st"; then')
mapfile -t L_INFRA < <(lines_of 'record "\$name" FAIL INFRA_ERROR "could not capture pre-stop')
mapfile -t L_PROBES < <(lines_of '^[[:space:]]*if ! probes_ringing "\$a" "\$s" "\$n"; then')
sites=${#L_RETRY[@]}
if [ "$sites" -ne 2 ] || [ "${#L_CAPFAIL[@]}" -ne "$sites" ] || [ "${#L_INFRA[@]}" -ne "$sites" ] || [ "${#L_PROBES[@]}" -ne "$sites" ]; then
  echo "FAIL 呼び出し側の数が揃わない: retry=${#L_RETRY[@]} capfail=${#L_CAPFAIL[@]} infra=${#L_INFRA[@]} probes=${#L_PROBES[@]} (want 各 2)" >&2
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

# NOTE: 呼び出しの行が消えると、違う API の端末で動いても気づけない。端末に入れる前に止める
sdk_line=$(grep -nE '^device_sdk_ok \|\| \{.*exit 1; \}$' "$SRC" | head -1 | cut -d: -f1)
install_line=$(grep -nE '^[^#]*adb +install ' "$SRC" | head -1 | cut -d: -f1)
if [ -n "$sdk_line" ] && [ -n "$install_line" ] && [ "$sdk_line" -lt "$install_line" ]; then
  echo "ok   device_sdk_ok: アプリを入れる前に呼び、違えば止まる"
else
  echo "FAIL device_sdk_ok: 呼び出しが無いか、adb install より後にある" >&2
  fail=1
fi

exit "$fail"
