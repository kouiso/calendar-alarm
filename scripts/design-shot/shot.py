#!/usr/bin/env python3
"""画面撮影 (run.sh) の判定の部品。adb を使わない処理だけを置く。

サブコマンド:
  check <ui.xml> [--expect Q]... [--forbid Q]... [--above-tab-bar] [--timer-button]
      画面が期待の状態なら exit 0。違えば理由を出して exit 1
  center <ui.xml> <Q> [--below Q]
      一致するノードのうち一番下の物の中心 "x y" (無ければ exit 1)。--below は、その文字より下で一番近い物
  alarm-clock <dumpsys_alarm.txt>   次に鳴る予約の時刻 (epoch ミリ秒。無ければ exit 1、読めなければ exit 2)
  texts <ui.xml>        見えている text の一覧
  signature <ui.xml>    画面の中身の指紋 (スクロールが端に着いたかの判定)
  locked-overlay <ui.xml> <window.txt> <題>
      ロック中に重ねた窓が隠れているだけ (鳴動は起きている) なら exit 0
  times <epoch秒>       予定の投入に使う時刻 (Asia/Tokyo 基準) を shell の代入文で出す

Q は text か content-desc との完全一致。"re:" で始めると正規表現 (全体一致)。
"""
import argparse
import datetime
import re
import sys
import xml.etree.ElementTree as ET

PKG = "com.calendaralarm"
# 360x740dp を density 480 で撮るので 1dp = 3px
TAB_HEIGHT_PX = 72 * 3
TIMER_BUTTON_PX = 64 * 3
TOLERANCE_PX = 3
TAB_LABELS = {"予定", "アラーム", "タイマー", "設定"}
JST = datetime.timezone(datetime.timedelta(hours=9))


def bounds(node):
    m = re.fullmatch(r"\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\]", node.get("bounds", ""))
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return (x1, y1, x2, y2) if x2 > x1 and y2 > y1 else None


def plain_spaces(text):
    """端末の ICU の版によって、時刻と AM/PM の間は U+202F か U+00A0 になるので、普通の空白にそろえる"""
    return text.replace("\u202f", " ").replace("\u00a0", " ")


def matches(node, query):
    query = plain_spaces(query)
    values = [plain_spaces(node.get(key, "")) for key in ("text", "content-desc")]
    if query.startswith("re:"):
        return any(re.fullmatch(query[3:], v) for v in values if v)
    return query in values


def find(root, query, package=None):
    """一致して画面に出ているノード。上から下の順に並べる"""
    found = [
        n for n in root.iter("node")
        if matches(n, query) and bounds(n) and (package is None or n.get("package") == package)
    ]
    return sorted(found, key=lambda n: bounds(n)[3])


def parents(root):
    return {child: node for node in root.iter() for child in node}


def chain(node, parent):
    while node is not None:
        yield node
        node = parent.get(node)


def tab_items(root):
    """下タブの4つ (高さ 72dp の押せる入れ物)。名前の文字から親をたどって見つける"""
    parent = parents(root)
    items = {}
    for label in TAB_LABELS:
        for text_node in reversed(find(root, label, PKG)):
            for node in chain(text_node, parent):
                b = bounds(node)
                if b and abs((b[3] - b[1]) - TAB_HEIGHT_PX) <= 2 * TOLERANCE_PX:
                    items[label] = node
                    break
            if label in items:
                break
    return items


def tab_bar_top(root):
    items = tab_items(root)
    if len(items) != len(TAB_LABELS):
        return None
    return min(bounds(n)[1] for n in items.values())


def above_tab_bar(root):
    top = tab_bar_top(root)
    if top is None:
        return "tab bar not found"
    in_bar = {n for item in tab_items(root).values() for n in item.iter("node")}
    content = [
        n for n in root.iter("node")
        if n.get("package") == PKG and n not in in_bar and bounds(n)
        and (n.get("text") or n.get("content-desc"))
    ]
    if not content:
        return "no content node"
    lowest = max(content, key=lambda n: bounds(n)[3])
    bottom = bounds(lowest)[3]
    if bottom > top:
        name = lowest.get("text") or lowest.get("content-desc")
        return f"'{name}' ends at {bottom}px, below the tab bar top {top}px"
    return None


def timer_button(root):
    """タイマーの「開始」が高さ 64dp のまま、下タブより上に出ていること"""
    top = tab_bar_top(root)
    if top is None:
        return "tab bar not found"
    parent = parents(root)
    for text_node in find(root, "開始", PKG):
        for node in chain(text_node, parent):
            if node.get("clickable") == "true" and bounds(node):
                _, y1, _, y2 = bounds(node)
                height = y2 - y1
                if abs(height - TIMER_BUTTON_PX) > TOLERANCE_PX:
                    return f"start button height {height}px, expected {TIMER_BUTTON_PX}px (bottom {y2}px, tab top {top}px)"
                if y2 > top:
                    return f"start button ends at {y2}px, below the tab bar top {top}px (height {height}px)"
                return None
    return "start button not found"


def check(root, expect, forbid, above=False, timer=False):
    reasons = [f"missing '{q}'" for q in expect if not find(root, q)]
    reasons += [f"unexpected '{q}'" for q in forbid if find(root, q, PKG)]
    for enabled, rule in ((above, above_tab_bar), (timer, timer_button)):
        if enabled:
            reason = rule(root)
            if reason:
                reasons.append(reason)
    return reasons


# 鳴動の通知の本文 (AlarmService)
RING_NOTICE = "「停止」でそのまま止められます"


def locked_overlay(root, window_dump, title):
    """OS はロック画面の上に他アプリの重ね窓を出さない。それだけが撮れない理由だと言えない点を返す"""
    reasons = [
        f"'{q}' is not on the lock screen" for q in (title, RING_NOTICE)
        if not find(root, q, "com.android.systemui")
    ]
    if any(n.get("package") == PKG and bounds(n) and (n.get("text") or n.get("content-desc"))
           for n in root.iter("node")):
        reasons.append("an app screen is visible")
    blocks = re.split(r"(?m)^(?=\s*Window #\d+ Window\{)", window_dump)
    if not any(f" {PKG}}}" in b.split("\n", 1)[0] and "ty=APPLICATION_OVERLAY" in b for b in blocks):
        reasons.append("the app added no overlay window")
    return reasons


def times(epoch):
    """今日・明日以降の予定の時刻 (ミリ秒)。端末は Asia/Tokyo なので 9:00 JST は UTC の 0:00"""
    today = datetime.datetime.fromtimestamp(epoch, JST).date()
    utc0 = int(datetime.datetime(today.year, today.month, today.day, tzinfo=datetime.timezone.utc).timestamp())
    values = {"CLOCK_0800": today.strftime("%m%d") + "0800" + today.strftime("%Y") + ".00"}
    for day in range(7):
        base = (utc0 + day * 86400) * 1000
        values[f"D{day}_0900"] = base
        values[f"D{day}_1000"] = base + 3_600_000
        # 終日の予定は UTC の 0:00 から翌日の 0:00
        values[f"D{day}_ALLDAY"] = base
        values[f"D{day}_ALLDAY_END"] = base + 86_400_000
    return values


def nearest_below(root, query, anchor):
    anchors = find(root, anchor)
    if not anchors:
        return None
    bottom = bounds(anchors[-1])[3]
    return next((n for n in find(root, query) if bounds(n)[1] >= bottom), None)


def alarm_clock(dump):
    """dumpsys alarm の「Next alarm clock information」にある setAlarmClock の予約"""
    _, found, section = dump.partition("Next alarm clock information")
    if not found:
        raise ValueError("no alarm clock section")
    m = re.search(r"^\s*user:\d+ .*\btime:(\d{13})\b", section, re.M)
    return int(m.group(1)) if m else None


def main(argv):
    parser = argparse.ArgumentParser()
    sub = parser.add_subparsers(dest="cmd", required=True)
    c = sub.add_parser("check")
    c.add_argument("xml")
    c.add_argument("--expect", action="append", default=[])
    c.add_argument("--forbid", action="append", default=[])
    c.add_argument("--above-tab-bar", action="store_true")
    c.add_argument("--timer-button", action="store_true")
    c = sub.add_parser("center")
    c.add_argument("xml")
    c.add_argument("query")
    c.add_argument("--below")
    sub.add_parser("alarm-clock").add_argument("dump")
    for name in ("texts", "signature"):
        sub.add_parser(name).add_argument("xml")
    c = sub.add_parser("locked-overlay")
    for name in ("xml", "window", "title"):
        c.add_argument(name)
    sub.add_parser("times").add_argument("epoch", type=int)
    args = parser.parse_args(argv)

    if args.cmd == "times":
        for key, value in times(args.epoch).items():
            print(f"{key}={value}")
        return 0
    if args.cmd == "alarm-clock":
        with open(args.dump, encoding="utf-8", errors="replace") as f:
            try:
                value = alarm_clock(f.read())
            except ValueError:
                print("alarm dump unreadable", file=sys.stderr)
                return 2
        if value is None:
            return 1
        print(value)
        return 0
    try:
        root = ET.parse(args.xml).getroot()
    except (ET.ParseError, FileNotFoundError):
        print("ui dump unreadable")
        return 1
    if args.cmd == "check":
        reasons = check(root, args.expect, args.forbid, args.above_tab_bar, args.timer_button)
        print("; ".join(reasons))
        return 1 if reasons else 0
    if args.cmd == "locked-overlay":
        with open(args.window, encoding="utf-8", errors="replace") as f:
            reasons = locked_overlay(root, f.read(), args.title)
        print("; ".join(reasons))
        return 1 if reasons else 0
    if args.cmd == "center":
        if args.below:
            target = nearest_below(root, args.query, args.below)
        else:
            target = next(reversed(find(root, args.query)), None)
        if target is None:
            return 1
        x1, y1, x2, y2 = bounds(target)
        print(f"{(x1 + x2) // 2} {(y1 + y2) // 2}")
        return 0
    if args.cmd == "texts":
        print(" | ".join(n.get("text") for n in root.iter("node") if n.get("text")))
        return 0
    print(";".join(
        f"{n.get('text')}{n.get('bounds')}" for n in root.iter("node")
        if n.get("package") == PKG and n.get("text")
    ))
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
