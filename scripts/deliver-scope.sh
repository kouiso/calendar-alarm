#!/usr/bin/env bash
# 配布する OS を決め、platforms=<android ios> の形で出す。
# 使い方: deliver-scope.sh <手で選んだ OS（空なら変更から決める）> <前の commit> <今の commit>
#
# WHY: shared/ と Gradle の変更は両方に入るが、画面だけの変更は片方にしか入らない。
# 変わっていない側まで組むと、同じ中身の版がもう1つ届き、macOS も無駄に使う。
set -euo pipefail

requested=${1:-}
before=${2:-}
after=${3:-HEAD}

case "$requested" in
  android | ios) echo "platforms=$requested"; exit 0 ;;
  both) echo "platforms=android ios"; exit 0 ;;
  "") ;;
  *) echo "platform が不正: $requested" >&2; exit 1 ;;
esac

# 前の commit が辿れない時（最初の push など）は、配り漏らすより両方配る
if ! git cat-file -e "$before^{commit}" 2>/dev/null; then
  echo "platforms=android ios"
  exit 0
fi

android=false
ios=false
while IFS= read -r -d '' file; do
  case "$file" in
    androidApp/src/main/* | androidApp/build.gradle.kts | androidApp/proguard-rules.pro) android=true ;;
    iosApp/logic-test/* | iosApp/unit-test/*) ;;
    iosApp/* | fastlane/Fastfile) ios=true ;;
    shared/src/commonMain/* | shared/build.gradle.kts | build.gradle.kts | settings.gradle.kts | gradle.properties | gradle/* | .github/workflows/deliver.yml)
      android=true
      ios=true
      ;;
  esac
# 名前の変更は消した側も見る。-z は日本語の名前を引用符で囲ませないため
done < <(git diff --name-only --no-renames -z "$before" "$after")

platforms=""
if "$android"; then platforms="android"; fi
if "$ios"; then platforms="${platforms:+$platforms }ios"; fi
echo "platforms=$platforms"
