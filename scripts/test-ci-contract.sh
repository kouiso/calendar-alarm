#!/usr/bin/env bash
set -euo pipefail
if ! command -v task >/dev/null 2>&1; then
  {
    echo "test-ci-contract: task (go-task) が PATH にありません。契約テストは fixture の中で task ci / ci:fast / ci:ios を呼ぶので、実物が要ります。"
    echo "入れ方: macOS は brew install go-task、どの OS でも go install github.com/go-task/task/v3/cmd/task@latest、"
    echo "または https://taskfile.dev/installation/ の手順。詳しくは doc/ci-local.md。"
  } >&2
  exit 1
fi
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
fixture="$(mktemp -d)"
# 失敗した時に、どの行の期待が外れたかと、その直前に fixture へ書かれた出力を出す。
# 出力は fixture の中のファイルなので、EXIT で消す前に出さないと CI には "exit code 1" しか残らない (#381 のレビュー)
on_exit() {
  local rc=$?
  if [ "$rc" -ne 0 ]; then
    echo "test-ci-contract: FAILED (exit $rc) at line ${fail_line:-$LINENO}: ${fail_cmd:-unknown}" >&2
    echo "--- last task/ci.sh output ---" >&2
    tail -n 60 "$fixture/output" >&2 2>/dev/null || true
    echo "--- recorded commands ---" >&2
    cat "$fixture/commands" >&2 2>/dev/null || true
  fi
  rm -rf "$fixture"
}
# 「失敗するはずが成功した」側の確認 (if ...; then expected_failure; fi) は ERR を通らないので、呼び出し行をここで残す
expected_failure() { fail_line=${BASH_LINENO[0]}; fail_cmd='succeeded but was expected to fail'; exit 1; }
trap 'fail_line=$LINENO; fail_cmd=$BASH_COMMAND' ERR
trap on_exit EXIT
mkdir -p "$fixture/scripts/emulator" "$fixture/app under test" "$fixture/iosApp" "$fixture/bin"
cp "$root/scripts/ci.sh" "$fixture/scripts/ci.sh"
cp "$root/Taskfile.yml" "$fixture/Taskfile.yml"
cp "$root/scripts/emulator/evaluate.sh" "$fixture/scripts/emulator/evaluate.sh"
cp "$root/scripts/emulator/inject_harness.sh" "$fixture/scripts/emulator/inject_harness.sh"
cp -R "$root/scripts/emulator/harness" "$fixture/scripts/emulator/harness"
cp "$root/scripts/ios-logic-test.sh" "$root/scripts/ios-notify-ahead-test.sh" "$fixture/scripts/"
mkdir -p "$fixture/iosApp/logic-test"
: > "$fixture/iosApp/logic-test/notify-ahead-main.swift"
cat > "$fixture/gradlew" <<'GRADLE'
#!/usr/bin/env bash
printf '%s\n' "${0##*/} $*" >> "$COMMAND_LOG"
if [ "${GRADLE_FAIL:-false}" = true ]; then exit 42; fi
# R8 が動いた時だけ mapping.txt ができる (e2eMinified)。FAKE_NO_MAPPING=true は R8 が動かなかった状態を作る
case "$*" in
  *assembleE2eMinified*)
    if [ "${FAKE_NO_MAPPING:-false}" != true ]; then
      mkdir -p androidApp/build/outputs/mapping/e2eMinified
      echo 'a.B -> c.D:' > androidApp/build/outputs/mapping/e2eMinified/mapping.txt
    fi ;;
  *bundleRelease*)
    if [ "${FAKE_NO_MAPPING:-false}" != true ]; then
      mkdir -p androidApp/build/outputs/mapping/release
      echo 'a.B -> c.D:' > androidApp/build/outputs/mapping/release/mapping.txt
    fi ;;
esac
GRADLE
chmod +x "$fixture/gradlew"
# 組む側のアプリ。操作口の置き場は namespace から決まるので、実物と同じ行を1つ置く
fixture_app() { # dir namespace
  mkdir -p "$1/androidApp"
  printf 'android {\n    namespace = "%s"\n}\n' "$2" > "$1/androidApp/build.gradle.kts"
  cp "$fixture/gradlew" "$1/gradlew"
}
fixture_app "$fixture/app under test" jp.calendaralarm.app
cat > "$fixture/scripts/emulator/run_scenarios.sh" <<'DEVICE'
#!/usr/bin/env bash
printf '%s\n' "run-scenarios $*" >> "$COMMAND_LOG"
if [ -n "${DEVICE_REPORT:-}" ]; then mkdir -p "$2"; cp "$DEVICE_REPORT" "$2/results.tsv"; fi
exit "${DEVICE_RC:-0}"
DEVICE
for tool in xcodegen xcodebuild; do cp "$fixture/gradlew" "$fixture/bin/$tool"; done
export PATH="$fixture/bin:$PATH" COMMAND_LOG="$fixture/commands"
(cd "$fixture"; task ci) > "$fixture/output" 2>&1
expected='gradlew :shared:jvmTest :shared:testDebugUnitTest :androidApp:testDebugUnitTest :androidApp:assembleDebug --stacktrace --no-parallel'
test "$(cat "$COMMAND_LOG")" = "$expected"
: > "$COMMAND_LOG"
(cd "$fixture"; task ci:fast) > "$fixture/output" 2>&1
test "$(cat "$COMMAND_LOG")" = 'gradlew :shared:jvmTest :shared:testDebugUnitTest :androidApp:testDebugUnitTest --stacktrace --no-parallel'
 : > "$COMMAND_LOG"
(cd "$fixture"; task ci:ios) > "$fixture/output" 2>&1
printf '%s\n' 'xcodegen generate' 'xcodebuild -project CalendarAlarm.xcodeproj -target iosApp -sdk iphonesimulator -configuration Debug build' > "$fixture/ios-expected"
diff -u "$fixture/ios-expected" "$COMMAND_LOG"
# NOTE: XCTest の入口 (#310)。xcrun は一覧を返す偽物にする
cat > "$fixture/bin/xcrun" <<'XCRUN'
#!/usr/bin/env bash
printf '%s\n' "xcrun $*" >> "$COMMAND_LOG"
cat "$SIMCTL_LIST"
XCRUN
chmod +x "$fixture/bin/xcrun"
export SIMCTL_LIST="$fixture/simctl-list"
xctest='xcodebuild test -project CalendarAlarm.xcodeproj -scheme iosApp -destination'
: > "$COMMAND_LOG"
(cd "$fixture"; IOS_TEST_DESTINATION='platform=iOS Simulator,name=Fixture Phone' task ci:ios:test) > "$fixture/output" 2>&1
printf '%s\n' 'xcodegen generate' "$xctest platform=iOS Simulator,name=Fixture Phone" > "$fixture/ios-expected"
diff -u "$fixture/ios-expected" "$COMMAND_LOG"
# NOTE: 行き先が無ければ一覧の最後の iPhone を使う
cat > "$SIMCTL_LIST" <<'LIST'
== Devices ==
-- iOS 18.5 --
    iPhone 16 (11111111-1111-1111-1111-111111111111) (Shutdown)
    iPad Air (33333333-3333-3333-3333-333333333333) (Shutdown)
-- iOS 26.1 --
    iPhone 17 (22222222-2222-2222-2222-222222222222) (Shutdown)
    iPad Pro (44444444-4444-4444-4444-444444444444) (Shutdown)
LIST
: > "$COMMAND_LOG"
(cd "$fixture"; unset IOS_TEST_DESTINATION; bash scripts/ci.sh ios-test) > "$fixture/output" 2>&1
printf '%s\n' 'xcrun simctl list devices available' 'xcodegen generate' "$xctest platform=iOS Simulator,id=22222222-2222-2222-2222-222222222222" > "$fixture/ios-expected"
diff -u "$fixture/ios-expected" "$COMMAND_LOG"
printf '%s\n' '-- iOS 26.1 --' '    iPad Pro (44444444-4444-4444-4444-444444444444) (Shutdown)' > "$SIMCTL_LIST"
: > "$COMMAND_LOG"
if (cd "$fixture"; unset IOS_TEST_DESTINATION; bash scripts/ci.sh ios-test) > "$fixture/output" 2>&1; then expected_failure; fi
grep -q 'No available iPhone simulator' "$fixture/output"
test "$(cat "$COMMAND_LOG")" = 'xcrun simctl list devices available'
: > "$COMMAND_LOG"
if (cd "$fixture"; GRADLE_FAIL=true IOS_TEST_DESTINATION=x bash scripts/ci.sh ios-test) > "$fixture/output" 2>&1; then expected_failure; fi
# NOTE: swiftc の試験の入口 (#311)。偽の swiftc は、呼ばれた事を記録するだけの実行ファイルを -o に置く
cat > "$fixture/bin/swiftc" <<'SWIFTC'
#!/usr/bin/env bash
printf '%s\n' "swiftc $*" >> "$COMMAND_LOG"
out=''
while [ $# -gt 0 ]; do
  if [ "$1" = -o ]; then out="$2"; fi
  shift
done
printf '%s\n' '#!/usr/bin/env bash' \
  'printf "%s\n" "run ${0##*/} TZ=${TZ:-none} args=$*" >> "$COMMAND_LOG"' \
  'if [ "${LOGIC_FAIL_NAME:-}" = "${0##*/}" ]; then exit 1; fi' > "$out"
chmod +x "$out"
SWIFTC
chmod +x "$fixture/bin/swiftc"
: > "$COMMAND_LOG"
(cd "$fixture"; env -u TZ bash scripts/ci.sh ios-logic) > "$fixture/output" 2>&1
test "$(grep -c '^swiftc ' "$COMMAND_LOG")" = 3
grep '^swiftc ' "$COMMAND_LOG" | sed -n 1p | grep -q 'ring-history.swift'
grep '^swiftc ' "$COMMAND_LOG" | sed -n 2p | grep -q 'OffAppStopPlan.swift'
grep '^swiftc ' "$COMMAND_LOG" | sed -n 3p | grep -q 'Models.swift'
cat > "$fixture/logic-expected" <<'LOGIC'
run ring-history-test TZ=none args=
run run TZ=none args=
run notify-ahead-test TZ=America/Los_Angeles args=
run notify-ahead-test TZ=America/Los_Angeles args=-AppleLocale ja_JP@calendar=japanese -AppleCalendar japanese
run notify-ahead-test TZ=Asia/Tokyo args=
run notify-ahead-test TZ=Asia/Tokyo args=-AppleLocale ja_JP@calendar=japanese -AppleCalendar japanese
LOGIC
grep '^run ' "$COMMAND_LOG" > "$fixture/logic-actual"
diff -u "$fixture/logic-expected" "$fixture/logic-actual"
: > "$COMMAND_LOG"
if (cd "$fixture"; LOGIC_FAIL_NAME=notify-ahead-test bash scripts/ci.sh ios-logic) > "$fixture/output" 2>&1; then expected_failure; fi
: > "$COMMAND_LOG"
if (cd "$fixture"; LOGIC_FAIL_NAME=run bash scripts/ci.sh ios-logic) > "$fixture/output" 2>&1; then expected_failure; fi
if grep -q 'run notify-ahead-test' "$COMMAND_LOG"; then expected_failure; fi
# release の配布物の入口 (#453): bundleRelease と assembleRelease を両方呼び、版の引数は渡した時だけ付く
: > "$COMMAND_LOG"
rm -rf "$fixture/androidApp/build"
(cd "$fixture"; bash scripts/ci.sh android-release) > "$fixture/output" 2>&1
test "$(cat "$COMMAND_LOG")" = 'gradlew :androidApp:bundleRelease :androidApp:assembleRelease --stacktrace'
: > "$COMMAND_LOG"
rm -rf "$fixture/androidApp/build"
(cd "$fixture"; VERSION_CODE=10007 VERSION_NAME=1.0.0 bash scripts/ci.sh android-release) > "$fixture/output" 2>&1
test "$(cat "$COMMAND_LOG")" = 'gradlew :androidApp:bundleRelease :androidApp:assembleRelease -PversionCode=10007 -PversionName=1.0.0 --stacktrace'
# mapping.txt が無ければ R8 は動いていないので失敗する
rm -rf "$fixture/androidApp/build"
if (cd "$fixture"; FAKE_NO_MAPPING=true bash scripts/ci.sh android-release) > "$fixture/output" 2>&1; then expected_failure; fi
grep -q 'R8 did not run' "$fixture/output"
if (cd "$fixture"; GRADLE_FAIL=true bash scripts/ci.sh all) > "$fixture/output" 2>&1; then expected_failure; fi
: > "$COMMAND_LOG"
(cd "$fixture"; bash scripts/ci.sh emulator-build "$fixture/app under test") > "$fixture/output" 2>&1
test -f "$fixture/app under test/androidApp/src/debug/AndroidManifest.xml"
test -f "$fixture/app under test/androidApp/src/debug/java/jp/calendaralarm/app/emu/EmuHarnessReceiver.kt"
test "$(cat "$COMMAND_LOG")" = 'gradlew :androidApp:assembleDebug --stacktrace'
: > "$COMMAND_LOG"
if (cd "$fixture"; bash scripts/ci.sh emulator-build "$fixture/app under test") > "$fixture/output" 2>&1; then expected_failure; fi
test ! -s "$COMMAND_LOG"
# R8 後の停止 E2E 用 variant (#220): E2E_MINIFIED=true は e2eMinified をビルドし、harness も同じ variant に入れる。debug には入れない
min_app="$fixture/minified app"
fixture_app "$min_app" jp.calendaralarm.app
: > "$COMMAND_LOG"
(cd "$fixture"; E2E_MINIFIED=true bash scripts/ci.sh emulator-build "$min_app") > "$fixture/output" 2>&1
test -f "$min_app/androidApp/src/e2eMinified/AndroidManifest.xml"
test ! -e "$min_app/androidApp/src/debug"
test "$(cat "$COMMAND_LOG")" = 'gradlew :androidApp:assembleE2eMinified --stacktrace'
# mapping.txt が無い (R8 が動いていない) なら門を落とす
rm -rf "$min_app/androidApp"
fixture_app "$min_app" jp.calendaralarm.app
: > "$COMMAND_LOG"
if (cd "$fixture"; FAKE_NO_MAPPING=true E2E_MINIFIED=true bash scripts/ci.sh emulator-build "$min_app") > "$fixture/output" 2>&1; then expected_failure; fi
grep -q 'R8 did not run' "$fixture/output"
mkdir -p "$fixture/results"
printf 'fixture-only\n' > "$fixture/app.apk"
export SCENARIOS='unlocked race locked locked_screen_on snooze reboot'
(cd "$fixture"; bash scripts/ci.sh emulator-run app.apk results)
test "$(tail -1 "$COMMAND_LOG")" = "run-scenarios $fixture/app.apk $fixture/results unlocked race locked locked_screen_on snooze reboot"
# NOTE: 指定が無い時の並びも同じ。既定だけ短いと、手元の緑がスヌーズと再起動を見ていない緑になる
: > "$COMMAND_LOG"
(cd "$fixture"; unset SCENARIOS; bash scripts/ci.sh emulator-run app.apk results)
test "$(tail -1 "$COMMAND_LOG")" = "run-scenarios $fixture/app.apk $fixture/results unlocked race locked locked_screen_on snooze reboot"
: > "$COMMAND_LOG"
if (cd "$fixture"; SCENARIOS=$'unlocked\ninvalid' bash scripts/ci.sh emulator-run app.apk results) > "$fixture/output" 2>&1; then expected_failure; fi
test ! -s "$COMMAND_LOG"
for scenario in unlocked race locked locked_screen_on snooze reboot; do printf '%s\tPASS\tOK\n' "$scenario"; done > "$fixture/results/results.tsv"
(cd "$fixture"; SCENARIO_OUTCOME=success bash scripts/ci.sh emulator-evaluate results pass fix) > "$fixture/output" 2>&1
if (cd "$fixture"; SCENARIO_OUTCOME=failure bash scripts/ci.sh emulator-evaluate results pass fix) > "$fixture/output" 2>&1; then expected_failure; fi
printf 'unlocked\tPASS\tOK\n' > "$fixture/results/results.tsv"
if (cd "$fixture"; SCENARIO_OUTCOME=success bash scripts/ci.sh emulator-evaluate results pass fix) > "$fixture/output" 2>&1; then expected_failure; fi
printf 'unlocked\tFAIL\tSTOP_UI_MISSING\n' > "$fixture/results/results.tsv"
(cd "$fixture"; SCENARIOS=unlocked SCENARIO_OUTCOME=failure bash scripts/ci.sh emulator-evaluate results stop-ui-missing control) > "$fixture/output" 2>&1
if (cd "$fixture"; SCENARIOS=unlocked bash scripts/ci.sh emulator-run missing.apk results) > "$fixture/output" 2>&1; then expected_failure; fi
if (cd "$fixture"; SCENARIOS=unlocked SCENARIO_OUTCOME=failure bash scripts/ci.sh emulator-evaluate results stop-ui-missing control) > "$fixture/output" 2>&1; then expected_failure; fi
printf 'unlocked\tFAIL\tOTHER_ERROR\n' > "$fixture/results/results.tsv"
if (cd "$fixture"; SCENARIOS=unlocked SCENARIO_OUTCOME=failure bash scripts/ci.sh emulator-evaluate results stop-ui-missing control) > "$fixture/output" 2>&1; then expected_failure; fi
if (cd "$fixture"; bash scripts/ci.sh unknown) > "$fixture/output" 2>&1; then expected_failure; fi
for scenario in unlocked race locked locked_screen_on snooze reboot; do printf '%s\tPASS\tOK\n' "$scenario"; done > "$fixture/device-report.tsv"
export CI_EMULATOR_APK="$fixture/app.apk" CI_EMULATOR_OUT="$fixture/results" DEVICE_REPORT="$fixture/device-report.tsv"
(cd "$fixture"; task ci:emulator) > "$fixture/output" 2>&1
if (cd "$fixture"; DEVICE_RC=42 task ci:emulator) > "$fixture/output" 2>&1; then expected_failure; fi
printf 'unlocked\tFAIL\tSTOP_UI_MISSING\n' > "$fixture/device-report.tsv"
(cd "$fixture"; SCENARIOS=unlocked EXPECT=stop-ui-missing DEVICE_RC=42 task ci:emulator) > "$fixture/output" 2>&1
unset DEVICE_REPORT
mkdir -p "$fixture/verifier/scripts"
cp "$fixture/scripts/ci.sh" "$fixture/verifier/scripts/ci.sh"
cp -R "$fixture/scripts/emulator" "$fixture/verifier/scripts/emulator"
# 陰性対照の古いコミットは namespace が違う。操作口もそちらに合わせて入る
fixture_app "$fixture/cloud app" com.calendaralarm
(cd "$fixture"; bash verifier/scripts/ci.sh emulator-build 'cloud app') > "$fixture/output" 2>&1
grep -q '"com.calendaralarm.emu.EmuHarnessReceiver"' "$fixture/cloud app/androidApp/src/debug/AndroidManifest.xml"
grep -q '^package com.calendaralarm.emu$' "$fixture/cloud app/androidApp/src/debug/java/com/calendaralarm/emu/EmuHarnessReceiver.kt"
echo 'OK actual Task profiles, one Gradle invocation, harness overwrite rejection, scenario arguments and real evaluator safety, ios-test destination, ios-logic order'
