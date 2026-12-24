#!/usr/bin/env python3
"""shot.py の判定の試験 (adb 不要)。"""
import unittest
import xml.etree.ElementTree as ET

import shot

PKG = shot.PKG


def node(text="", y1=0, y2=10, children="", desc="", clickable="false"):
    return (
        f'<node package="{PKG}" text="{text}" content-desc="{desc}" clickable="{clickable}" '
        f'bounds="[0,{y1}][300,{y2}]">{children}</node>'
    )


def tabs(top=2000):
    return "".join(
        node(y1=top, y2=top + 216, clickable="true", children=node(label, top + 130, top + 170))
        for label in ("予定", "アラーム", "タイマー", "設定")
    )


def tree(*nodes):
    return ET.fromstring("<hierarchy>" + "".join(nodes) + "</hierarchy>")


def start_button(y1, y2):
    return node(y1=y1, y2=y2, clickable="true", children=node("開始", y1 + 10, y1 + 50))


class CheckTest(unittest.TestCase):
    def test_expect_and_forbid(self):
        root = tree(node("次 7:00"), node(desc="スライドして停止"))
        self.assertEqual(shot.check(root, ["次 7:00", "スライドして停止", r"re:次 \d+:\d\d"], ["ミュート中"]), [])
        self.assertEqual(len(shot.check(root, ["ミュート中"], [r"re:次 .*"])), 2)

    def test_narrow_and_no_break_spaces(self):
        # 端末の ICU の版によって、時刻と AM/PM の間は U+202F か U+00A0 になる
        root = tree(node("Next tomorrow 6:00\u202fAM"), node(desc="Start 9:00\u00a0AM"))
        self.assertEqual(shot.check(root, ["Next tomorrow 6:00 AM", "Start 9:00 AM", r"re:Start \d:\d\d [AP]M"], []), [])
        self.assertEqual(len(shot.check(root, [], ["Start 9:00 AM", r"re:.* 6:00 AM"])), 2)
        self.assertEqual(shot.check(root, ["Start 9:00\u202fAM"], []), [])

    def test_timer_button_full_height(self):
        self.assertIsNone(shot.timer_button(tree(start_button(1700, 1892), tabs())))

    def test_timer_button_squashed(self):
        self.assertIn("height 150px", shot.timer_button(tree(start_button(1850, 2000), tabs())))

    def test_timer_button_behind_bar(self):
        self.assertIn("below the tab bar", shot.timer_button(tree(start_button(1900, 2092), tabs())))

    def test_timer_button_missing(self):
        self.assertEqual(shot.timer_button(tree(tabs())), "start button not found")

    def test_content_above_tab_bar(self):
        self.assertIsNone(shot.above_tab_bar(tree(node("末尾", 1900, 2000), tabs())))
        self.assertIn("末尾", shot.above_tab_bar(tree(node("末尾", 1990, 2040), tabs())))

    def test_tab_bar_missing(self):
        self.assertEqual(shot.above_tab_bar(tree(node("末尾"))), "tab bar not found")


class CenterTest(unittest.TestCase):
    def test_nearest_below(self):
        root = tree(node("選ぶ", 100, 200), node("アラーム音: 標準", 300, 400), node("選ぶ", 420, 500), node("選ぶ", 900, 1000))
        found = shot.nearest_below(root, "選ぶ", "アラーム音: 標準")
        self.assertEqual(shot.bounds(found)[1], 420)

    def test_nothing_below(self):
        root = tree(node("選ぶ", 100, 200), node("アラーム音: 標準", 300, 400))
        self.assertIsNone(shot.nearest_below(root, "選ぶ", "アラーム音: 標準"))
        self.assertIsNone(shot.nearest_below(root, "選ぶ", "無い文字"))


class AlarmClockTest(unittest.TestCase):
    def test_reserved(self):
        dump = (
            "  Next alarm clock information: \n"
            "    user:0 pendingSend:false time:1798070400000 = 2026-12-24 09:00:00.000 = +12h0m0s0ms\n"
        )
        self.assertEqual(shot.alarm_clock(dump), 1798070400000)

    def test_none(self):
        self.assertIsNone(shot.alarm_clock("  Next alarm clock information: \n\n  Pending alarms per uid: []\n"))
        with self.assertRaises(ValueError):
            shot.alarm_clock("Can't find service: alarm")


def ui(package, text):
    return f'<node package="{package}" text="{text}" content-desc="" bounds="[0,0][10,10]"/>'


OVERLAY_DUMP = f"""  Window #6 Window{{1a u0 {PKG}}}:
    mAttrs={{(0,0)(fillxfill) ty=APPLICATION_OVERLAY fmt=TRANSLUCENT
"""


class LockedOverlayTest(unittest.TestCase):
    """ロック中は重ねた窓が出ない。鳴っていて通知がロック画面に出ている時だけ、想定どおりとする"""

    notice = (ui("com.android.systemui", "テスト鳴動"), ui("com.android.systemui", "「停止」でそのまま止められます"))

    def test_ringing_under_keyguard(self):
        self.assertEqual(shot.locked_overlay(tree(*self.notice), OVERLAY_DUMP, "テスト鳴動"), [])

    def test_no_notification(self):
        self.assertTrue(shot.locked_overlay(tree(ui("com.android.systemui", "8:16")), OVERLAY_DUMP, "テスト鳴動"))

    def test_other_ring(self):
        self.assertTrue(shot.locked_overlay(tree(*self.notice), OVERLAY_DUMP, "定例"))

    def test_overlay_never_added(self):
        dump = OVERLAY_DUMP.replace("APPLICATION_OVERLAY", "BASE_APPLICATION")
        self.assertTrue(shot.locked_overlay(tree(*self.notice), dump, "テスト鳴動"))

    def test_app_screen_visible(self):
        screen = ui(PKG, "テスト鳴動")
        self.assertTrue(shot.locked_overlay(tree(screen, *self.notice), OVERLAY_DUMP, "テスト鳴動"))


class TimesTest(unittest.TestCase):
    def test_tokyo_day(self):
        # 2026-12-23 20:00 UTC は東京の 12/24
        values = shot.times(1798056000)
        self.assertEqual(values["CLOCK_0800"], "122408002026.00")
        self.assertEqual(values["D0_0900"], 1798070400000)
        self.assertEqual(values["D1_0900"] - values["D0_0900"], 86_400_000)


if __name__ == "__main__":
    unittest.main()
