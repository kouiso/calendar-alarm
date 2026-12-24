#!/usr/bin/env python3
"""エミュレータ E2E の採取物 (uiautomator dump / dumpsys) を判定する小道具。

サブコマンド:
  stop-node <ui.xml> <pkg> <text>   指定パッケージの text ノード中心座標を "x y" で出す (無ければ exit 1)。text と desc は「|」で並べたどれか
  slide-swipe <ui.xml> <pkg> <desc> [dpi]  スライド停止トラック (content-desc) の左端付近→右端付近のスワイプ座標 "x1 y x2 y" を出す (無ければ exit 1)
  overlay <dumpsys_window.txt> <pkg> 画面上にある pkg の APPLICATION_OVERLAY 窓の数を出す
  hiding-windows <dumpsys_window.txt> 画面上で他アプリのオーバーレイを隠す窓 (HIDE_NON_SYSTEM_OVERLAY_WINDOWS) を出す
  alarm-players <dumpsys_audio.txt> <uid>  uid の USAGE_ALARM で state:started のプレイヤー数を出す
  notif <dumpsys_notification.txt> <pkg> <id>  pkg/id の通知レコード数を出す
  anr-wait <ui.xml> <app_label>...   他アプリの「応答なし」ダイアログの「待機」中心座標を "x y" で出す (無い・自アプリのものなら exit 1)
  audit <db> [since_millis]          audit_log を時刻順に TSV で出す
  boot-rearm <db> <since_millis>     since より後で、再起動直後の張り直し (BOOT_REARM, armed=1 以上) が最初の RESYNC より前にあるか。
                                     理由を 1 行で出す (ある 0 / 無い 1 / 記録を読めない 3)
"""
import re
import sqlite3
import sys
import xml.etree.ElementTree as ET


def stop_node(path, pkg, text):
    wanted = text.split("|")
    try:
        root = ET.parse(path).getroot()
    except (ET.ParseError, FileNotFoundError):
        return 1
    for node in root.iter("node"):
        if node.get("package") != pkg:
            continue
        if node.get("text") not in wanted and node.get("content-desc") not in wanted:
            continue
        m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
        if not m:
            continue
        x1, y1, x2, y2 = map(int, m.groups())
        if x2 <= x1 or y2 <= y1:
            continue
        print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
        return 0
    return 1


def slide_swipe(path, pkg, desc, dpi=None):
    """スライド停止は左端の丸を右へドラッグする操作で、タップでは止まらない。
    掴み開始は丸の範囲 (トラック左端から約88dp) 内に限られるため、起点は左端から40dp
    (dpi が分かる時。分からなければトラック幅の10%)、終点は幅の97%にする
    (80%閾値を超える移動量になる)。幅に比例させると広い画面で掴み範囲を外れる。"""
    wanted = desc.split("|")
    try:
        root = ET.parse(path).getroot()
    except (ET.ParseError, FileNotFoundError):
        return 1
    for node in root.iter("node"):
        if node.get("package") != pkg or node.get("content-desc") not in wanted:
            continue
        m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
        if not m:
            continue
        x1, y1, x2, y2 = map(int, m.groups())
        if x2 <= x1 or y2 <= y1:
            continue
        w = x2 - x1
        y = (y1 + y2) // 2
        start = int(40 * int(dpi) / 160) if dpi and str(dpi).isdigit() else int(w * 0.10)
        start = min(start, int(w * 0.4))
        print(f"{x1 + start} {y} {x1 + int(w * 0.97)} {y}")
        return 0
    return 1


def anr_wait(path, *app_labels):
    """遅い共有ランナーでは Pixel Launcher 等が応答なしになり、全画面のダイアログが停止UIを隠す。
    それを「停止UIが無い」と読まないために、他アプリのものだけ「待機」で閉じる。
    自アプリの応答なしは本物の不具合なので閉じず、そのまま判定に回す。
    ダイアログが複数あっても、タイトルと「待機」は同じダイアログの中のものだけを組にする。
    英語以外の表示でも動くよう、ダイアログの印は文言でなく resource-id (aerr_wait) で見る"""
    # 自アプリの表示名が分からなければ、自アプリのものと見分けられないので何も閉じない
    labels = [label for label in app_labels if label.strip()]
    if not labels:
        return 1
    try:
        root = ET.parse(path).getroot()
    except (ET.ParseError, FileNotFoundError):
        return 1
    parent = {child: node for node in root.iter() for child in node}
    found = []
    for node in root.iter("node"):
        if node.get("resource-id") != "android:id/aerr_wait":
            continue
        # この「待機」を含む最小の祖先のうち、タイトルを持つもの
        # 別のダイアログの「待機」まで含む祖先に上がったら、そこで止める (他のダイアログのタイトルを拾わない)
        anc, title = parent.get(node), None
        while anc is not None and title is None:
            subtree = list(anc.iter("node"))
            if sum(1 for t in subtree if t.get("resource-id") == "android:id/aerr_wait") > 1:
                break
            for t in subtree:
                if t.get("resource-id") == "android:id/alertTitle":
                    title = t.get("text") or ""
                    break
            anc = parent.get(anc)
        found.append((title, node.get("bounds", "")))
    if not found:
        return 1
    for title, bounds in found:
        # タイトルが読めない (無い・空)・自アプリの名前を含むダイアログは触らない (本物の不具合を隠さない)
        if title is None or not title.strip() or any(label in title for label in labels):
            continue
        m = re.match(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", bounds)
        if not m:
            continue
        x1, y1, x2, y2 = map(int, m.groups())
        if x2 <= x1 or y2 <= y1:
            continue
        print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
        return 0
    return 1


def _window_blocks(text):
    """dumpsys window windows を "Window #n Window{...}:" 単位に分割する。"""
    blocks, cur = [], None
    for line in text.splitlines():
        if re.match(r"\s*Window #\d+ Window\{", line):
            if cur:
                blocks.append(cur)
            cur = [line]
        elif cur is not None:
            cur.append(line)
    if cur:
        blocks.append(cur)
    return ["\n".join(b) for b in blocks]


def overlay(path, pkg):
    text = open(path, encoding="utf-8", errors="replace").read()
    n = 0
    for block in _window_blocks(text):
        head = block.splitlines()[0]
        if pkg not in head:
            continue
        if "ty=APPLICATION_OVERLAY" not in block:
            continue
        # 窓が存在しても画面に出ていない (キーガードに隠れる等) なら数えない
        if "isOnScreen=false" in block or "isVisible=false" in block:
            continue
        if "mHasSurface=false" in block:
            continue
        n += 1
    print(n)
    return 0


def hiding_windows(path):
    """dumpsys window の "Hiding System Alert Windows:" 節に載っている窓 (= 今オーバーレイを隠している窓)。"""
    inside = False
    for line in open(path, encoding="utf-8", errors="replace"):
        line = line.rstrip("\n")
        if line.strip() == "Hiding System Alert Windows:":
            inside = True
            continue
        if not inside:
            continue
        m = re.match(r"\s*#\d+ (Window\{.*\}):?$", line)
        if m:
            print(m.group(1))
        elif line.strip() and not line.startswith("    "):
            inside = False
    return 0


def alarm_players(path, uid):
    n = 0
    for line in open(path, encoding="utf-8", errors="replace"):
        if "AudioPlaybackConfiguration" not in line:
            continue
        if f"u/pid:{uid}/" not in line:
            continue
        if "state:started" in line and "USAGE_ALARM" in line:
            n += 1
    print(n)
    return 0


def notif(path, pkg, nid):
    n = 0
    pat = re.compile(r"NotificationRecord\(.*pkg=" + re.escape(pkg) + r"\b.*\bid=" + re.escape(nid) + r"\b")
    for line in open(path, encoding="utf-8", errors="replace"):
        if pat.search(line):
            n += 1
    print(n)
    return 0


def audit(db, since=0):
    con = sqlite3.connect(db)
    for at, action, detail in con.execute(
        "SELECT atMillis, action, detail FROM audit_log WHERE atMillis >= ? ORDER BY atMillis, id",
        (int(since),),
    ):
        print(f"{at}\t{action}\t{detail}")
    return 0


def boot_rearm(db, since):
    """予約が戻ったのが BootReceiver の張り直しか、後から走った再同期かを見分ける (#356)"""
    try:
        con = sqlite3.connect(db)
        rows = con.execute(
            "SELECT action, detail FROM audit_log WHERE atMillis >= ? AND action IN ('BOOT_REARM', 'RESYNC') ORDER BY id",
            (int(since),),
        ).fetchall()
    except sqlite3.Error as e:
        print(f"audit log unreadable: {e}")
        return 3
    for action, detail in rows:
        if action == "RESYNC":
            print(f"RESYNC came before any BOOT_REARM with armed>=1: {detail}")
            return 1
        m = re.search(r"\barmed=(\d+)", detail)
        if m and int(m.group(1)) >= 1:
            print(f"BOOT_REARM armed={m.group(1)} before the first RESYNC")
            return 0
    print("no BOOT_REARM with armed>=1 after reboot")
    return 1


def start_state(players="", service="", notif="", *extra):
    """シナリオ開始前の状態を判定する (#193)。stop_state の 3 値を受け取り
    clean (全部 0) / unknown (採取失敗の err を含む・値が欠けている) / dirty (何か残っている) を出す。
    採取できなかっただけの時を「前のシナリオの残り」と取り違えないため"""
    vals = (players, service, notif)
    if "err" in vals or "" in vals or extra:
        print("unknown")
    elif all(v == "0" for v in vals):
        print("clean")
    else:
        print("dirty")
    return 0


def main(argv):
    if len(argv) < 2:
        print(__doc__, file=sys.stderr)
        return 2
    cmd, args = argv[1], argv[2:]
    if cmd == "stop-node":
        return stop_node(*args)
    if cmd == "slide-swipe":
        return slide_swipe(*args)
    if cmd == "overlay":
        return overlay(*args)
    if cmd == "hiding-windows":
        return hiding_windows(*args)
    if cmd == "alarm-players":
        return alarm_players(*args)
    if cmd == "notif":
        return notif(*args)
    if cmd == "anr-wait":
        return anr_wait(*args)
    if cmd == "audit":
        return audit(*args)
    if cmd == "boot-rearm":
        return boot_rearm(*args)
    if cmd == "start-state":
        return start_state(*args)
    print(f"unknown command: {cmd}", file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv))
