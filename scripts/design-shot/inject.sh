#!/usr/bin/env bash
# 画面撮影の操作口 (DesignShotReceiver) を androidApp/src/debug へ差し込む。CI のビルド直前にだけ実行し、コミットはしない。
set -euo pipefail

APP_DIR=${1:?usage: inject.sh <app checkout dir>}
HERE=$(cd "$(dirname "$0")" && pwd)
DEBUG_DIR="$APP_DIR/androidApp/src/debug"

if [ -e "$DEBUG_DIR/AndroidManifest.xml" ]; then
  echo "debug manifest already exists in $DEBUG_DIR; refusing to overwrite" >&2
  exit 1
fi
mkdir -p "$DEBUG_DIR/java/com/calendaralarm/designshot"
cp "$HERE/harness/AndroidManifest.xml" "$DEBUG_DIR/AndroidManifest.xml"
cp "$HERE/harness/DesignShotReceiver.kt" "$DEBUG_DIR/java/com/calendaralarm/designshot/DesignShotReceiver.kt"
echo "harness injected into $DEBUG_DIR"
