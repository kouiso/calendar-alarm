#!/usr/bin/env python3
"""#231 の確認: 設定を変えてすぐホームへ戻り、OS に入った予約 (dumpsys alarm) を前後で記録する。
予定は 3 時間後なので鳴らない。使い方: default_resync_231.py <apk> <strings.xml> <out>"""
import datetime
import json
import os
import re
import sqlite3
import subprocess
import sys
import time
import xml.etree.ElementTree as ET

APK, STRINGS, OUT = sys.argv[1:4]
PKG = "jp.calendaralarm.app"
TITLE = "Emu231"
JST = datetime.timezone(datetime.timedelta(hours=9))
os.makedirs(OUT, exist_ok=True)
S = {e.get("name"): "".join(e.itertext()) for e in ET.parse(STRINGS).getroot().iter("string")}
rows = []


def run(*args):
    return subprocess.run(["adb", *args], capture_output=True, text=True, timeout=120)


def sh(cmd):
    r = run("shell", cmd)
    return (r.stdout + r.stderr).replace("\r", "")


def log(msg):
    line = f"[{datetime.datetime.now(JST):%H:%M:%S}] {msg}"
    print(line, flush=True)
    with open(f"{OUT}/run.log", "a") as f:
        f.write(line + "\n")


def jst(ms):
    return f"{datetime.datetime.fromtimestamp(ms / 1000, JST):%Y-%m-%d %H:%M:%S}"


def shot(name):
    with open(f"{OUT}/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True, timeout=60).stdout)


def nodes():
    for _ in range(6):
        sh("rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml")
        text = run("exec-out", "cat", "/sdcard/ui.xml").stdout
        try:
            return list(ET.fromstring(text).iter("node"))
        except ET.ParseError:
            time.sleep(2)
    return []


def box(n):
    return list(map(int, re.findall(r"-?\d+", n.get("bounds"))))


def center(n):
    x1, y1, x2, y2 = box(n)
    return (x1 + x2) // 2, (y1 + y2) // 2


def find(label):
    """label の文字を画面から探す。無ければ下へ送りながら探す"""
    for _ in range(10):
        ns = nodes()
        for n in ns:
            if n.get("resource-id") == "android:id/aerr_wait":  # 他アプリの「応答なし」
                sh("input tap %d %d" % center(n))
                time.sleep(2)
                break
            if n.get("text") == S["ask_later"]:
                log("許可を頼む画面を「あとで」で閉じる")
                sh("input tap %d %d" % center(n))
                time.sleep(2)
                break
        else:
            hit = [n for n in ns if label in (n.get("text"), n.get("content-desc")) and box(n)[3] > box(n)[1]]
            if hit:
                return hit, ns
            w, h = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
            sh(f"input swipe {w // 2} {h * 7 // 10} {w // 2} {h * 4 // 10} 400")
            time.sleep(1.5)
    shot("not-found")
    raise SystemExit(f"画面に「{label}」が無い")


def tap(label, last=False):
    hit, _ = find(label)
    sh("input tap %d %d" % center(hit[-1 if last else 0]))
    time.sleep(2.5)


def open_app():
    sh(f"am start -W -n {PKG}/.MainActivity")
    time.sleep(6)


def open_section(name):
    open_app()
    for _ in range(3):  # 前に開いた下位画面が残っていたら戻る
        if any(n.get("text") == S["tab_settings"] for n in nodes()):
            break
        sh("input keyevent KEYCODE_BACK")
        time.sleep(2)
    tap(S["tab_settings"], last=True)
    tap(S[name])


def os_alarms(text):
    """dumpsys alarm から、このアプリの鳴動の予約 (AlarmReceiver 宛) の時刻を返す"""
    found = {}
    for m in re.finditer(r"Alarm\{(\w+) type \d+ origWhen (\d+)[^}]*%s\}(.*?)(?=Alarm\{|\Z)" % re.escape(PKG), text, re.S):
        if "AlarmReceiver" in m[3][:400] or "FIRE" in m[3][:400]:
            found[m[1]] = int(m[2])
    return sorted(found.values())


def dump():
    return sh("dumpsys alarm")


def db_rows():
    d = f"{OUT}/db"
    os.makedirs(d, exist_ok=True)
    for base in (f"/data/user_de/0/{PKG}/databases", "databases"):
        for f in ("calendar-alarm.db", "calendar-alarm.db-wal", "calendar-alarm.db-shm"):
            data = subprocess.run(["adb", "exec-out", f"run-as {PKG} cat '{base}/{f}' 2>/dev/null"], capture_output=True).stdout
            path = f"{d}/{f}"
            if data:
                with open(path, "wb") as o:
                    o.write(data)
            elif os.path.exists(path):
                os.remove(path)
        if os.path.exists(f"{d}/calendar-alarm.db"):
            break
    con = sqlite3.connect(f"{d}/calendar-alarm.db")
    try:
        return con.execute("SELECT triggerAtMillis, snoozeMinutes, state FROM scheduled_instances "
                           "WHERE title = ? AND state = 'PENDING' ORDER BY 1", (TITLE,)).fetchall()
    finally:
        con.close()


def record(step, what, want_alarms, want_snooze=None, t0=None, limit=60):
    """期待の形になるまで待つ。アプリは開き直さない"""
    t0 = t0 or time.time()
    while True:
        text = dump()
        alarms = os_alarms(text)
        try:
            db = db_rows()
        except sqlite3.Error as e:
            db = [("db error", str(e), "")]
        ok = alarms == want_alarms and (want_snooze is None or [r[1] for r in db] == [want_snooze] * len(want_alarms))
        took = time.time() - t0
        if ok or took > limit:
            break
        time.sleep(1)
    # ホームへ戻った後も同じ予約である事まで見る (前面が自分のアプリのままなら不合格)
    for _ in range(15):
        top = re.search(r"topResumedActivity.*", sh("dumpsys activity activities"))
        home = bool(top) and PKG not in top[0]
        if home:
            break
        time.sleep(1)
    text = dump()
    alarms = os_alarms(text)
    ok = ok and home and alarms == want_alarms
    shot(f"{step}-home")
    with open(f"{OUT}/{step}.dumpsys-alarm.txt", "w") as f:
        f.write(text)
    row = {
        "step": step, "what": what, "ok": ok, "seconds": round(took, 1),
        "os_alarms": [jst(a) for a in alarms], "want": [jst(a) for a in want_alarms],
        "db": [[jst(r[0]) if isinstance(r[0], int) else r[0], r[1], r[2]] for r in db],
        "front": top[0].strip() if top else "", "pid": sh(f"pidof {PKG}").strip(),
    }
    rows.append(row)
    log(json.dumps(row, ensure_ascii=False))


def tap_then_home(xy):
    shot_time = time.time()
    sh("input tap %d %d; input keyevent KEYCODE_HOME" % xy)
    return shot_time


# ---- 準備 ----
fingerprint, sdk = sh("getprop ro.build.fingerprint").strip(), sh("getprop ro.build.version.sdk").strip()
log(f"device={fingerprint} sdk={sdk}")
sh("cmd alarm set-timezone Asia/Tokyo; service call alarm 3 s16 Asia/Tokyo")
r = run("install", "-r", "-g", APK)
log("install: " + (r.stdout + r.stderr).strip())
for p in ("POST_NOTIFICATIONS", "READ_CALENDAR", "WRITE_CALENDAR"):
    sh(f"pm grant {PKG} android.permission.{p}")
sh(f"appops set {PKG} USE_FULL_SCREEN_INTENT allow; appops set {PKG} SYSTEM_ALERT_WINDOW allow")
sh(f"dumpsys deviceidle whitelist +{PKG}; cmd locale set-app-locales {PKG} --locales ja")
sh("svc power stayon true; input keyevent KEYCODE_WAKEUP; wm dismiss-keyguard")

now = int(sh("date +%s"))
start = ((now + 3 * 3600) // 60 + 1) * 60_000
sync = "caller_is_syncadapter=true&account_name=emu231&account_type=LOCAL"
log("calendar: " + sh(
    f"content insert --uri 'content://com.android.calendar/calendars?{sync}' --bind account_name:s:emu231 "
    "--bind account_type:s:LOCAL --bind name:s:emu231 --bind calendar_displayName:s:emu231 --bind calendar_color:i:0 "
    "--bind calendar_access_level:i:700 --bind ownerAccount:s:emu231 --bind visible:i:1 --bind sync_events:i:1"))
q = sh("content query --uri content://com.android.calendar/calendars --projection _id:account_name")
log("calendars: " + q.strip())
cal = re.search(r"_id=(\d+), account_name=emu231", q)[1]
log("event: " + sh(
    f"content insert --uri content://com.android.calendar/events --bind calendar_id:i:{cal} --bind title:s:{TITLE} "
    f"--bind dtstart:l:{start} --bind dtend:l:{start + 1800_000} --bind eventTimezone:s:Asia/Tokyo"))
log("events: " + sh("content query --uri content://com.android.calendar/events --projection _id:title:dtstart").strip())
log(f"予定の開始 = {jst(start)}")

open_app()
find(TITLE)
shot("1-agenda")

# ---- 変える前: 「開始時」を選んだ状態 ----
open_section("settings_ring_time_title")
tap(S["minutes_before_at_start"])
shot("2-before-at-start")
sh("input keyevent KEYCODE_HOME")
record("1-before", "何分前 = 開始時", [start], 10)

# ---- 開始時 → 15分前、すぐホーム ----
open_section("settings_ring_time_title")
label = S["reminder_offset_before"].replace("%1$s", S["reminder_offset_minutes"].replace("%1$d", "15"))
hit, _ = find(label)
t0 = tap_then_home(center(hit[0]))
record("2-minutes-15", "何分前 = 15分前 に変えてすぐホーム", [start - 15 * 60_000], 10, t0)

# ---- スヌーズ 10分 → 5分、すぐホーム ----
open_section("settings_section_snooze")
hit, _ = find(S["unit_minutes_value"].replace("%1$d", "5"))
shot("3-snooze-before")
t0 = tap_then_home(center(hit[0]))
record("3-snooze-5", "スヌーズ = 5分 に変えてすぐホーム", [start - 15 * 60_000], 5, t0)

# ---- すべてのアラームをミュート、すぐホーム ----
# 1 回だけだと、たまたま通ったのか分からないので、ON と OFF を 5 回ずつ繰り返す。
# スイッチが画面の下の端に掛かると、押した所がホームの棒の上になって届かないので、真ん中まで送ってから押す
def mute_switch():
    open_section("settings_section_sound")
    w, h = map(int, re.findall(r"(\d+)x(\d+)", sh("wm size"))[-1])
    for _ in range(6):
        hit, ns = find(S["settings_mute_all"])
        y = center(hit[0])[1]
        if y < h * 8 // 10:
            break
        sh(f"input swipe {w // 2} {h * 7 // 10} {w // 2} {h * 4 // 10} 600")
        time.sleep(2)
    switches = sorted((n for n in ns if n.get("checkable") == "true"), key=lambda n: abs(center(n)[1] - y))
    if not switches:
        shot("no-switch")
        raise SystemExit("ミュートのスイッチが見つからない")
    log(f"mute switch: checked={switches[0].get('checked')} bounds={switches[0].get('bounds')} screen={w}x{h}")
    return switches[0]


for i in range(1, 6):
    for on in (True, False):
        sw = mute_switch()
        if sw.get("checked") != str(not on).lower():
            shot(f"4-mute-{i}-unexpected")
            raise SystemExit(f"{i}回目: スイッチが前の操作のままでない checked={sw.get('checked')}")
        shot(f"4-mute-{i}-{'on' if on else 'off'}-before")
        t0 = tap_then_home(center(sw))
        record(f"4-mute-{i}-{'on' if on else 'off'}", f"すべてのアラームをミュート = {'ON' if on else 'OFF'} にしてすぐホーム",
               [] if on else [start - 15 * 60_000], None if on else 5, t0, 20)

# ---- 最後に画面を開き直して、選んだ値が保存されている事を写す ----
open_section("settings_ring_time_title")
shot("5-after-minutes")
open_section("settings_section_snooze")
shot("6-after-snooze")

with open(f"{OUT}/result.json", "w") as f:
    json.dump({"device": fingerprint, "sdk": sdk, "event_start": jst(start), "rows": rows}, f, ensure_ascii=False, indent=2)
with open(f"{OUT}/summary.md", "w") as f:
    f.write(f"- device: {fingerprint} (sdk {sdk})\n- 予定の開始: {jst(start)}\n\n"
            "| 手順 | 操作 | OS の予約 | 期待 | スヌーズ分数 | 秒 | 判定 |\n|---|---|---|---|---|---|---|\n")
    for r in rows:
        f.write(f"| {r['step']} | {r['what']} | {', '.join(r['os_alarms']) or '無し'} | {', '.join(r['want']) or '無し'} | "
                f"{', '.join(str(d[1]) for d in r['db']) or '-'} | {r['seconds']} | {'PASS' if r['ok'] else 'FAIL'} |\n")
sys.exit(0 if len(rows) == 13 and all(r["ok"] for r in rows) else 1)
