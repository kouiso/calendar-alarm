#!/usr/bin/env bash
# 旧版 → 新版 → 旧版 → 新版の上書きで、予約と DB が残るかを1回だけ確かめる (#266)
set -uo pipefail
OLD=$1; NEW=$2; OUT=$3; mkdir -p "$OUT"
PKG=com.calendaralarm; H="$PKG/.emu.EmuHarnessReceiver"; DE=/data/user_de/0/$PKG; CE=/data/user/0/$PKG
note() { echo "$1=$2" | tee -a "$OUT/result.txt"; }
sh_() { timeout 60 adb shell "$@" | tr -d '\r'; }
schedule() { sh_ am broadcast --include-stopped-packages -n $H -a com.calendaralarm.emu.SCHEDULE --ei seconds "$1" --es label "$2" | sed -n 's/.*result=1, data="\([^"]*\)".*/\1/p'; }
launch() { sh_ am start -W -n $PKG/.MainActivity > "$OUT/$1.start.txt"; sleep 15; note "$1.pid" "$(sh_ pidof $PKG)"; adb exec-out screencap -p > "$OUT/$1.png"; }
look() {
  local n=$1 d f area; shift
  sh_ run-as $PKG ls -la $DE/databases $DE/no_backup $CE/databases $CE/no_backup > "$OUT/$n.ls.txt" 2>&1
  for area in de ce; do
    d="$OUT/$n.$area"; mkdir -p "$d"
    [ $area = de ] && f=$DE || f=$CE
    for x in calendar-alarm.db calendar-alarm.db-wal calendar-alarm.db-shm; do
      adb exec-out "run-as $PKG cat $f/databases/$x 2>/dev/null" > "$d/$x"; [ -s "$d/$x" ] || rm -f "$d/$x"
    done
    note "$n.$area" "$(python3 - "$d/calendar-alarm.db" "$@" <<'P'
import os,sqlite3,sys
p=sys.argv[1]
if not os.path.exists(p): print("none"); raise SystemExit
c=sqlite3.connect(p); q=lambda s,*a:c.execute(s,a).fetchone()[0]
print("integrity",q("pragma integrity_check"),"rows",q("select count(*) from scheduled_instances"),"audit",q("select count(*) from audit_log"),*(f"id{i}:{q('select count(*) from scheduled_instances where id=?',v)}" for i,v in enumerate(sys.argv[2:],1)))
P
)"
  done
  note "$n.kept" "$(sh_ run-as $PKG ls $CE/no_backup/old-database 2>/dev/null | tr '\n' ' ')"
  note "$n.marker" "$(sh_ run-as $PKG ls $DE/no_backup | grep -c storage-de-v1)"
}
adb install -r "$OLD" || exit 1
sh_ pm grant $PKG android.permission.POST_NOTIFICATIONS; sh_ appops set $PKG USE_FULL_SCREEN_INTENT allow
launch 1old; T0=$(date +%s); A=$(schedule 480 Move1); B=$(schedule 3600 Move2); note ids "$A $B"; sleep 5; look 1old "$A" "$B"
adb install -r "$NEW" || exit 1; launch 2new; look 2new "$A" "$B"
WAIT=$(( T0 + 490 - $(date +%s) )); [ $WAIT -gt 0 ] && sleep $WAIT
note ring_after_upgrade "$(sh_ dumpsys activity services $PKG | grep -c engine.AlarmService)"
adb exec-out screencap -p > "$OUT/ring.png"
sh_ am broadcast -n $H -a com.calendaralarm.emu.DISMISS --es id "$A"; sleep 5
note ring_after_dismiss "$(sh_ dumpsys activity services $PKG | grep -c engine.AlarmService)"
adb install -r -d "$OLD" || exit 1; launch 3old; C=$(schedule 3000 Between); note id_between "$C"; sleep 5; look 3old "$B" "$C"
adb install -r "$NEW" || exit 1; launch 4new; look 4new "$B" "$C"
sh_ logcat -b crash -d > "$OUT/crash.txt"; note crash_lines_of_app "$(grep -c "Process: $PKG" "$OUT/crash.txt")"
sh_ logcat -d -s DeviceStorage AndroidRuntime > "$OUT/logcat.txt"; tail -20 "$OUT/logcat.txt"
exit 0
