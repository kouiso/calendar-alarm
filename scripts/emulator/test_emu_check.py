#!/usr/bin/env python3
"""emu_check.py anr-wait の試験。CI の実エミュレータで採れた uiautomator dump と同じ形のノードを使う。
実行: python3 scripts/emulator/test_emu_check.py
"""
import os
import sqlite3
import subprocess
import sys
import tempfile
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))


def dump(title=None):
    nodes = ""
    if title:
        nodes = (
            f'<node text="{title}" resource-id="android:id/alertTitle" package="android" bounds="[40,246][280,292]" />'
            '<node text="Wait" resource-id="android:id/aerr_wait" package="android" bounds="[16,355][304,403]" />'
        )
    return f'<?xml version="1.0"?><hierarchy rotation="0">{nodes}<node text="停止" package="com.calendar_alarm.app" bounds="[0,0][10,10]" /></hierarchy>'


def dialog(title, bounds="[16,355][304,403]", wrap=True):
    inner = (
        f'<node text="{title}" resource-id="android:id/alertTitle" package="android" bounds="[40,246][280,292]" />'
        f'<node text="Wait" resource-id="android:id/aerr_wait" package="android" bounds="{bounds}" />'
    )
    return f'<node class="android.widget.FrameLayout" package="android">{inner}</node>' if wrap else inner


def wrap_xml(*nodes):
    return '<?xml version="1.0"?><hierarchy rotation="0">' + "".join(nodes) + "</hierarchy>"


def anr_wait(xml, *labels):
    labels = labels or ("Calendar Alarm",)
    with tempfile.NamedTemporaryFile("w", suffix=".xml", delete=False) as f:
        f.write(xml)
    try:
        r = subprocess.run([sys.executable, os.path.join(HERE, "emu_check.py"), "anr-wait", f.name, *labels], capture_output=True, text=True)
        return r.returncode, r.stdout.strip()
    finally:
        os.unlink(f.name)


class AnrWait(unittest.TestCase):
    def test_other_app_dialog_returns_wait_center(self):
        self.assertEqual(anr_wait(dump("Pixel Launcher isn't responding")), (0, "160 379"))

    def test_own_app_dialog_is_not_dismissed(self):
        self.assertEqual(anr_wait(dump("Calendar Alarm isn't responding"))[0], 1)

    def test_no_dialog(self):
        self.assertEqual(anr_wait(dump())[0], 1)

    def test_two_dialogs_are_paired_per_dialog(self):
        # 他アプリのタイトルと自アプリの「待機」を取り違えて、自アプリの方を押さない
        xml = wrap_xml(dialog("Pixel Launcher isn't responding", "[0,0][10,10]"), dialog("Calendar Alarm isn't responding", "[100,100][200,200]"))
        self.assertEqual(anr_wait(xml), (0, "5 5"))
        only_own = wrap_xml(dialog("Calendar Alarm isn't responding"), dialog("Calendar Alarm isn't responding", "[1,1][3,3]"))
        self.assertEqual(anr_wait(only_own)[0], 1)

    def test_dialogs_without_own_wrapper_are_not_cross_paired(self):
        # 同じ親の直下に 2 つのダイアログの部品が並んでいても、他方のタイトルは拾わない
        flat = wrap_xml(
            '<node class="root" package="android">'
            + dialog("Calendar Alarm isn't responding", "[1,1][3,3]", wrap=False)
            + dialog("Pixel Launcher isn't responding", "[100,100][200,200]", wrap=False)
            + "</node>"
        )
        self.assertEqual(anr_wait(flat)[0], 1)

    def test_localized_title_of_other_app_is_dismissed(self):
        self.assertEqual(anr_wait(wrap_xml(dialog("Pixel Launcher は応答していません")))[0], 0)

    def test_localized_title_of_own_app_is_not_dismissed(self):
        self.assertEqual(anr_wait(wrap_xml(dialog("Calendar Alarm は応答していません")))[0], 1)

    def test_empty_bounds_is_ignored(self):
        self.assertEqual(anr_wait(wrap_xml(dialog("Pixel Launcher isn't responding", "")))[0], 1)

    def test_dialog_without_readable_title_is_not_touched(self):
        xml = wrap_xml('<node class="x" package="android"><node text="Wait" resource-id="android:id/aerr_wait" package="android" bounds="[0,0][10,10]" /></node>')
        self.assertEqual(anr_wait(xml)[0], 1)

    def test_empty_title_is_not_touched(self):
        self.assertEqual(anr_wait(wrap_xml(dialog("  ")))[0], 1)

    def test_any_known_own_label_blocks_dismissal(self):
        xml = wrap_xml(dialog("カレンダーアラーム は応答していません"))
        self.assertEqual(anr_wait(xml, "Calendar Alarm", "カレンダーアラーム")[0], 1)
        self.assertEqual(anr_wait(xml, "Calendar Alarm")[0], 0)

    def test_no_known_label_dismisses_nothing(self):
        self.assertEqual(anr_wait(wrap_xml(dialog("Pixel Launcher isn't responding")), "")[0], 1)

    def test_broken_xml(self):
        self.assertEqual(anr_wait("<hierarchy")[0], 1)


def start_state(*vals):
    r = subprocess.run([sys.executable, os.path.join(HERE, "emu_check.py"), "start-state", *vals], capture_output=True, text=True)
    return r.stdout.strip()


class StartState(unittest.TestCase):
    """#193: 採取失敗 (err) を DIRTY_START と取り違えない"""

    def test_all_zero_is_clean(self):
        self.assertEqual(start_state("0", "0", "0"), "clean")

    def test_capture_failure_is_unknown_not_dirty(self):
        self.assertEqual(start_state("err", "err", "err"), "unknown")

    def test_partial_failure_is_unknown(self):
        self.assertEqual(start_state("0", "err", "0"), "unknown")

    def test_missing_values_are_unknown(self):
        # stop_state が何も出さなかった時も「残り」とは言わない
        self.assertEqual(start_state(), "unknown")
        self.assertEqual(start_state("0", "0"), "unknown")

    def test_leftover_ring_is_dirty(self):
        self.assertEqual(start_state("1", "0", "0"), "dirty")
        self.assertEqual(start_state("0", "1", "0"), "dirty")
        self.assertEqual(start_state("0", "0", "1"), "dirty")

    def test_pre_stop_states_for_retry_decision(self):
        # #375: 止める前の採り直しは unknown の時だけ。"0 1 1" (再生だけ見えない) は採れた値なので採り直さず PROBE_PRECONDITION のまま
        self.assertEqual(start_state("err", "err", "err"), "unknown")
        self.assertEqual(start_state("0", "1", "1"), "dirty")
        self.assertEqual(start_state("1", "1", "1"), "dirty")


class BootRearm(unittest.TestCase):
    """#356: 再起動の後の予約が、BootReceiver の張り直しで戻ったか"""

    def run_check(self, rows, since=1000):
        with tempfile.TemporaryDirectory() as d:
            db = os.path.join(d, "a.db")
            con = sqlite3.connect(db)
            if rows is not None:
                con.execute("CREATE TABLE audit_log (id INTEGER PRIMARY KEY AUTOINCREMENT, atMillis INTEGER, action TEXT, detail TEXT)")
                con.executemany("INSERT INTO audit_log (atMillis, action, detail) VALUES (?, ?, ?)", rows)
            con.commit()
            con.close()
            r = subprocess.run(
                [sys.executable, os.path.join(HERE, "emu_check.py"), "boot-rearm", db, str(since)],
                capture_output=True, text=True,
            )
            return r.returncode, r.stdout.strip()

    def test_rearm_before_resync(self):
        rows = [(2000, "BOOT_REARM", "reason=boot armed=1"), (2000, "RESYNC", "via=boot"), (2100, "FIRE", "x")]
        self.assertEqual(self.run_check(rows), (0, "BOOT_REARM armed=1 before the first RESYNC"))

    def test_resync_first(self):
        rows = [(2000, "RESYNC", "via=boot"), (2100, "BOOT_REARM", "reason=boot armed=1")]
        rc, out = self.run_check(rows)
        self.assertEqual(rc, 1)
        self.assertIn("via=boot", out)

    def test_nothing_armed(self):
        self.assertEqual(self.run_check([(2000, "BOOT_REARM", "reason=boot armed=0")])[0], 1)
        self.assertEqual(self.run_check([(2000, "FIRE", "x")])[0], 1)

    def test_rows_before_reboot_are_ignored(self):
        self.assertEqual(self.run_check([(900, "BOOT_REARM", "reason=boot armed=1")])[0], 1)
        rows = [(900, "RESYNC", "via=app"), (2000, "BOOT_REARM", "reason=boot armed=2")]
        self.assertEqual(self.run_check(rows)[0], 0)

    def test_unreadable_log(self):
        self.assertEqual(self.run_check(None)[0], 3)


class StopTextTest(unittest.TestCase):
    """端末の言語でアプリの文言が変わるので、「|」で並べたどれかに一致すれば見つける"""

    def run_check(self, cmd, label, wanted):
        with tempfile.TemporaryDirectory() as d:
            path = os.path.join(d, "ui.xml")
            with open(path, "w", encoding="utf-8") as f:
                f.write(f'<hierarchy><node text="" content-desc="{label}" package="p" bounds="[0,0][100,20]" /></hierarchy>')
            return subprocess.run(
                [sys.executable, os.path.join(HERE, "emu_check.py"), cmd, path, "p", wanted],
                capture_output=True, text=True,
            ).returncode

    def test_either_language_matches(self):
        for cmd, ja, en in (("stop-node", "停止", "Stop"), ("slide-swipe", "スライドして停止", "Slide to stop")):
            for label in (ja, en):
                self.assertEqual(self.run_check(cmd, label, f"{ja}|{en}"), 0, f"{cmd} {label}")
            self.assertEqual(self.run_check(cmd, f"{en} it", f"{ja}|{en}"), 1)
            self.assertEqual(self.run_check(cmd, "", f"{ja}|{en}"), 1)


if __name__ == "__main__":
    unittest.main()
