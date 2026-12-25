#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
fixture="$(mktemp -d)"
trap 'rm -rf "$fixture"' EXIT
mkdir -p "$fixture/bin" "$fixture/caller dir"

# WHY: 偽の道具は、決めた引数で呼ばれた時だけ答える。引数を間違えた監査が通らないようにする
cat > "$fixture/bin/aapt2" <<'FAKE'
#!/usr/bin/env bash
if [ "${FAKE_AAPT2_RC:-0}" != 0 ]; then exit "$FAKE_AAPT2_RC"; fi
case "$*" in
  "dump badging $APK") cat "$FAKE/badging" ;;
  "dump xmltree $APK --file AndroidManifest.xml") cat "$FAKE/xmltree" ;;
  "dump permissions $APK") cat "$FAKE/permissions" ;;
  *) echo "unexpected aapt2 $*" >&2; exit 64 ;;
esac
FAKE
cat > "$fixture/bin/zipalign" <<'FAKE'
#!/usr/bin/env bash
if [ "$*" != "-c -P 16 -v 4 $APK" ]; then echo "unexpected zipalign $*" >&2; exit 64; fi
cat "$FAKE/zipalign"
exit "${FAKE_ZIPALIGN_RC:-0}"
FAKE
cat > "$fixture/bin/unzip" <<'FAKE'
#!/usr/bin/env bash
if [ "$*" != "-p $APK classes*.dex" ]; then echo "unexpected unzip $*" >&2; exit 64; fi
cat "$FAKE/dex"
exit "${FAKE_UNZIP_RC:-0}"
FAKE
chmod +x "$fixture/bin/"*
export PATH="$fixture/bin:$PATH" FAKE="$fixture" APK="$fixture/caller dir/app.apk"
export AAPT2="$fixture/bin/aapt2" ZIPALIGN="$fixture/bin/zipalign"
mapping="$fixture/caller dir/mapping.txt"
printf 'fixture-only\n' > "$APK"

reset() {
  unset FAKE_AAPT2_RC FAKE_ZIPALIGN_RC FAKE_UNZIP_RC
  printf '%s\n' "package: name='com.calendaralarm' versionCode='1'" "targetSdkVersion:'36'" > "$fixture/badging"
  printf '%s\n' 'E: manifest' '  A: package="com.calendaralarm"' > "$fixture/xmltree"
  {
    echo 'package: com.calendaralarm'
    sed "s/.*/uses-permission: name='&'/" "$root/scripts/release-audit/expected-permissions.txt"
    # NOTE: アプリが自分で定義する権限の行。求める権限ではないので数えない
    echo 'permission: com.calendaralarm.DEFINED_HERE'
  } > "$fixture/permissions"
  printf 'dex\n035\0classes\n' > "$fixture/dex"
  printf 'Verification succesful\n' > "$fixture/zipalign"
  echo 'a.B -> c.D:' > "$mapping"
}
count=0
fail() { echo "test-release-audit: FAILED: $1" >&2; cat "$fixture/output" >&2; exit 1; }
# 引数: 題、期待する終了コード、落ちるはずの検査（無ければ空）
audit() {
  local title="$1" want="$2" failed="$3" rc=0
  bash "$root/scripts/release-audit.sh" "$APK" "$mapping" > "$fixture/output" 2>&1 || rc=$?
  [ "$rc" = "$want" ] || fail "$title: exit $rc, expected $want"
  if [ "$want" = 2 ]; then
    if grep -qE '^(PASS|FAIL) ' "$fixture/output"; then fail "$title: ran checks without the tools"; fi
  else
    [ "$(sed -n 's/^FAIL \([^:]*\): .*/\1/p' "$fixture/output" | paste -sd' ' -)" = "$failed" ] || fail "$title: unexpected FAIL lines"
    [ "$(grep -cE '^(PASS|FAIL) ' "$fixture/output")" = 7 ] || fail "$title: not every check reported"
  fi
  count=$((count + 1))
  echo "ok $title"
}

reset
audit 'complete APK' 0 ''

reset; echo 'application-debuggable' >> "$fixture/badging"
audit 'debuggable' 1 'not-debuggable'

reset; sed -i.bak "s/'36'/'35'/" "$fixture/badging"
audit 'old target SDK' 1 'target-sdk'

reset; echo '  A: name="com.calendaralarm.emu.EmuHarnessReceiver"' >> "$fixture/xmltree"
audit 'test harness' 1 'no-test-harness'

reset; printf 'x\0sk-or-v1-audit-probe\0y\n' >> "$fixture/dex"
audit 'embedded AI key' 1 'no-embedded-ai-key'
if grep -q 'audit-probe' "$fixture/output"; then fail 'the key itself was printed'; fi

reset; : > "$mapping"
audit 'empty mapping' 1 'r8-ran'

reset; rm "$mapping"
audit 'missing mapping' 1 'r8-ran'

reset; export FAKE_ZIPALIGN_RC=1; echo ' 4096 lib/arm64-v8a/libx.so (BAD - 4096)' > "$fixture/zipalign"
audit 'not 16 KB aligned' 1 'page-size-16k'
grep -q 'libx.so' "$fixture/output" || fail 'the misaligned library was not named'

reset; echo "uses-permission: name='android.permission.CAMERA'" >> "$fixture/permissions"
audit 'extra permission' 1 'permissions-match'
grep -q 'CAMERA' "$fixture/output" || fail 'the extra permission was not named'

reset; sed -i.bak '/INTERNET/d' "$fixture/permissions"
audit 'missing permission' 1 'permissions-match'

# WHY: 道具が読めなかった APK を「何も見つからない」と数えて通すのが、この監査で一番危ない壊れ方
reset; export FAKE_AAPT2_RC=1
audit 'aapt2 cannot read the APK' 1 'not-debuggable target-sdk no-test-harness permissions-match'

reset; export FAKE_UNZIP_RC=9; : > "$fixture/dex"
audit 'dex cannot be read' 1 'no-embedded-ai-key'

reset; AAPT2=/nonexistent audit 'aapt2 is missing' 2 ''
grep -q 'aapt2 not found' "$fixture/output" || fail 'aapt2 not found was not reported'

reset; ZIPALIGN=/nonexistent audit 'zipalign is missing' 2 ''
grep -q 'zipalign not found' "$fixture/output" || fail 'zipalign not found was not reported'

reset; rc=0
bash "$root/scripts/release-audit.sh" "$APK" > "$fixture/output" 2>&1 || rc=$?
if [ "$rc" != 2 ] || ! grep -qi usage "$fixture/output"; then fail 'one argument must print usage and exit 2'; fi
count=$((count + 1)); echo 'ok usage'

rc=0; bash "$root/scripts/release-audit.sh" "$fixture/none.apk" "$mapping" > "$fixture/output" 2>&1 || rc=$?
[ "$rc" = 2 ] || fail 'a missing APK must exit 2'
count=$((count + 1)); echo 'ok missing APK'

(cd "$fixture/caller dir"; bash "$root/scripts/ci.sh" release-audit app.apk mapping.txt) > "$fixture/output" 2>&1 || fail 'ci.sh release-audit with relative paths'
[ "$(grep -c '^PASS ' "$fixture/output")" = 7 ] || fail 'ci.sh release-audit did not run every check'
count=$((count + 1)); echo 'ok ci.sh release-audit'

echo "OK release audit: $count cases"
