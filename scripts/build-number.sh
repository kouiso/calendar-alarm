#!/usr/bin/env bash
# Android の versionCode を出す。1970 年からの分の数。
#
# WHY: Google Play も端末も、前より大きい番号しか受け付けない。github.run_number は workflow ごとに別の
# 通し番号で、失敗した job の再実行でも増えない。時刻ならどの経路でも必ず増え、番号の置き場も要らない。
# 分にするのは Play の上限（2100000000）に収めるため。
set -euo pipefail
echo $(($(date +%s) / 60))
