#!/usr/bin/env bash
# 再起動の後、ロックを解除する前に鳴るかを1回だけ記録する (#265)
set -uo pipefail
APK=$2; OUT=$3; HERE=$(cd "$(dirname "$0")" && pwd)
PKG=com.calendaralarm; H="$PKG/.emu.EmuHarnessReceiver"
mkdir -p "$OUT"
note() { echo "$1=$2" | tee -a "$OUT/result.txt"; }
sh_() { timeout 60 adb shell "$@" | tr -d '\r'; }
fires() { sh_ dumpsys alarm > "$1"; grep -c com.calendaralarm.action.FIRE "$1"; }

adb install -r "$APK" || exit 1
note fingerprint "$(sh_ getprop ro.build.fingerprint)"
note crypto_type "$(sh_ getprop ro.crypto.type)"
sh_ pm grant $PKG android.permission.POST_NOTIFICATIONS
sh_ appops set $PKG USE_FULL_SCREEN_INTENT allow
sh_ am start -n $PKG/.MainActivity
sleep 15
note set_pin "$(sh_ locksettings set-pin 1111)"
ID=$(sh_ am broadcast --include-stopped-packages -n $H -a com.calendaralarm.emu.SCHEDULE --ei seconds 480 --es label LockedBoot | sed -n 's/.*result=1, data="\([^"]*\)".*/\1/p')
T0=$(date +%s); note scheduled_id "$ID"
ID2=$(sh_ am broadcast --include-stopped-packages -n $H -a com.calendaralarm.emu.SCHEDULE --ei seconds 7200 --es label Later | sed -n 's/.*result=1, data="\([^"]*\)".*/\1/p'); note later_id "$ID2"
[ -n "$ID" ] || exit 1
sleep 12
note before_reboot_fire_lines "$(fires "$OUT/before.alarm.txt")"
BOOT=$(sh_ cat /proc/sys/kernel/random/boot_id)
timeout 30 adb reboot
for _ in $(seq 150); do
  NOW=$(timeout 10 adb shell cat /proc/sys/kernel/random/boot_id 2>/dev/null | tr -d '\r')
  [ -n "$NOW" ] && [ "$NOW" != "$BOOT" ] && [ "$(sh_ getprop sys.boot_completed)" = 1 ] && break
  sleep 2
done
note rebooted "$([ -n "$NOW" ] && [ "$NOW" != "$BOOT" ] && echo yes || echo no)"
note seconds_to_due_after_boot $(( T0 + 480 - $(date +%s) ))
sleep 20
note user_state_after_reboot "$(sh_ am get-started-user-state 0)"
note after_reboot_fire_lines "$(fires "$OUT/after.alarm.txt")"
WAIT=$(( T0 + 510 - $(date +%s) )); [ $WAIT -gt 0 ] && sleep $WAIT
note seconds_after_due $(( $(date +%s) - T0 - 480 ))
note user_state_at_due "$(sh_ am get-started-user-state 0)"
sh_ dumpsys audio > "$OUT/due.audio.txt"
sh_ dumpsys activity services $PKG > "$OUT/due.services.txt"
sh_ dumpsys notification > "$OUT/due.notification.txt"
adb exec-out screencap -p > "$OUT/due.png"
APP_UID=$(sh_ pm list packages -U $PKG | sed -n 's/.*uid:\([0-9]*\).*/\1/p' | head -1)
note app_uid "$APP_UID"
note alarm_players_at_due "$(python3 "$HERE/emu_check.py" alarm-players "$OUT/due.audio.txt" "$APP_UID" 2>&1)"
note alarm_service_lines_at_due "$(grep -c engine.AlarmService "$OUT/due.services.txt")"
sh_ input keyevent KEYCODE_WAKEUP; sleep 1; sh_ wm dismiss-keyguard; sleep 2
sh_ input text 1111; sh_ input keyevent KEYCODE_ENTER
sleep 60
note user_state_after_unlock "$(sh_ am get-started-user-state 0)"
sh_ dumpsys activity services $PKG > "$OUT/unlocked.services.txt"
note alarm_service_lines_after_unlock "$(grep -c engine.AlarmService "$OUT/unlocked.services.txt")"
adb exec-out screencap -p > "$OUT/unlocked.png"
note fire_lines_after_unlock "$(fires "$OUT/unlocked.alarm.txt")"
note ring_snapshot_file "$(sh_ run-as $PKG ls /data/user_de/0/$PKG/shared_prefs | grep -c ring_settings.xml)"
sh_ logcat -b crash -d > "$OUT/crash.txt"; note crash_lines_of_app "$(grep -c "Process: $PKG" "$OUT/crash.txt")"
sh_ dumpsys activity exit-info $PKG > "$OUT/exit.txt"
sh_ am broadcast -n $H -a com.calendaralarm.emu.DISMISS --es id "$ID"
sh_ locksettings clear --old 1111
exit 0
