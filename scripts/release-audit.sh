#!/usr/bin/env bash
# release の配布物の検査 (#220)。使い方と検査の一覧は doc/ci-local.md の「release の配布物」
# WHY: 当たった鍵の値はログに出さない。公開の CI のログから読めてしまうため、件数だけを出す
set -euo pipefail
if [ $# -ne 2 ]; then echo 'usage: release-audit.sh <release APK> <mapping.txt>' >&2; exit 2; fi
apk="$1"
mapping="$2"
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [ ! -f "$apk" ]; then echo "APK does not exist: $apk" >&2; exit 2; fi

find_tool() {
  local path="$2"
  if [ -z "$path" ] && [ -n "${ANDROID_HOME:-}" ]; then
    path="$(find "$ANDROID_HOME/build-tools" -mindepth 2 -maxdepth 2 -name "$1" 2>/dev/null | sort -V | tail -1)"
  fi
  if [ -z "$path" ] || [ ! -x "$path" ]; then echo "$1 not found" >&2; return 1; fi
  printf '%s\n' "$path"
}
aapt2="$(find_tool aapt2 "${AAPT2:-}")" || exit 2
zipalign="$(find_tool zipalign "${ZIPALIGN:-}")" || exit 2
command -v python3 >/dev/null || { echo 'python3 not found' >&2; exit 2; }

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
failures=0
pass() { echo "PASS $1"; }
fail() { echo "FAIL $1: $2"; failures=$((failures + 1)); }
# WHY: 読めなかった出力を「見つからない」と数えて通さないため、道具の失敗と空の出力を分けて持つ
read_apk() {
  local out="$work/$1"
  shift
  "$@" > "$out" && [ -s "$out" ]
}

badging=true
read_apk badging "$aapt2" dump badging "$apk" || badging=false
if ! $badging; then fail not-debuggable 'aapt2 could not read the APK'
elif grep -q '^application-debuggable' "$work/badging"; then fail not-debuggable 'the APK is debuggable'
else pass not-debuggable; fi

want_sdk="$(sed -n 's/^targetSdk *= *"\([0-9]*\)".*/\1/p' "$root/gradle/libs.versions.toml")"
got_sdk="$(sed -n "s/^targetSdkVersion:'\([^']*\)'.*/\1/p" "$work/badging")"
if [ -n "$want_sdk" ] && [ "$got_sdk" = "$want_sdk" ]; then pass target-sdk
else fail target-sdk "APK has '$got_sdk', gradle/libs.versions.toml has '$want_sdk'"; fi

if ! read_apk xmltree "$aapt2" dump xmltree "$apk" --file AndroidManifest.xml; then fail no-test-harness 'aapt2 could not read the manifest'
elif grep -qF 'com.calendaralarm.emu' "$work/xmltree"; then fail no-test-harness 'the emulator harness is in the manifest'
else pass no-test-harness; fi

# NOTE: 鍵の頭の文字の出典は https://openrouter.ai/docs/api/reference/authentication（sk-or-v1- で始まる）
# WHY: dex だけを見ると、リソースや assets に入った鍵を見逃す
if ! read_apk contents unzip -p "$apk"; then fail no-embedded-ai-key 'could not read the APK contents'
else
  hits="$(grep -a -c 'sk-or-' "$work/contents" || true)"
  if [ "$hits" = 0 ]; then pass no-embedded-ai-key; else fail no-embedded-ai-key "$hits line(s) look like an OpenRouter key"; fi
fi

# WHY: 前のビルドの mapping.txt が残っていても空ではないので、R8 が dex に残す番号と同じかを見る
map_id="$(sed -n '/^#/!q; s/^# pg_map_id: \([0-9a-f]\{1,\}\)$/\1/p' "$mapping" 2>/dev/null || true)"
if [ -z "$map_id" ]; then fail r8-ran 'mapping.txt is missing or has no pg_map_id'
elif ! read_apk dex unzip -p "$apk" 'classes*.dex'; then fail r8-ran 'could not read the dex files'
elif grep -a -q "\"pg-map-id\":\"$map_id\"" "$work/dex"; then pass r8-ran
else fail r8-ran 'mapping.txt is not from the build of this APK'; fi

zip_aligned=true
elf_aligned=true
"$zipalign" -c -P 16 -v 4 "$apk" > "$work/zipalign" 2>&1 || zip_aligned=false
python3 "$root/scripts/release-audit/elf-align.py" "$apk" > "$work/elf" 2>&1 || elf_aligned=false
if $zip_aligned && $elf_aligned; then pass page-size-16k
else
  fail page-size-16k "zip aligned: $zip_aligned, .so aligned: $elf_aligned"
  if ! $zip_aligned; then grep -F 'BAD' "$work/zipalign" || tail -n 5 "$work/zipalign"; fi
  if ! $elf_aligned; then tail -n 20 "$work/elf"; fi
fi

expected="$root/scripts/release-audit/expected-permissions.txt"
if ! read_apk permissions "$aapt2" dump permissions "$apk"; then fail permissions-match 'aapt2 could not read the permissions'
else
  sed -n "s/^uses-permission[^:]*: name='\([^']*\)'.*/\1/p" "$work/permissions" | LC_ALL=C sort -u > "$work/actual-permissions"
  if diff -u "$expected" "$work/actual-permissions" > "$work/permission-diff"; then pass permissions-match
  else
    fail permissions-match 'the requested permissions changed (- expected, + APK)'
    grep -E '^[-+][^-+]' "$work/permission-diff"
  fi
fi

if [ "$failures" -gt 0 ]; then exit 1; fi
