#!/usr/bin/env bash
# NOTE: アプリの外で止めたアラームの判定 (OffAppStopPlan.swift。OS・画面に依存しない) を Mac 上で実行して確かめる。
# WHY: XCTest (iosAppTests) は simulator が要る。simulator 無しで数秒で回すため、swiftc で必要なファイルだけを束ねて走らせる。入口は bash scripts/ci.sh ios-logic。
set -euo pipefail
root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
# 同じ checkout で同時に走っても実行ファイルを奪い合わないよう、実行ごとの一時ディレクトリを使う。
out="$(mktemp -d "${TMPDIR:-/tmp}/ios-logic-test.XXXXXX")"
trap 'rm -rf "$out"' EXIT
swiftc -O -o "$out/run" \
  "$root/iosApp/iosApp/OffAppStopPlan.swift" \
  "$root/iosApp/logic-test/off-app-stop/main.swift"
"$out/run"
