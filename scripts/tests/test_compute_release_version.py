"""compute_release_version.py 的测试（issue #394 OBS-4）。

重点钉住「--now 不带 --fetch 时不读真实 tag」的隔离语义：
git_tags 被调用即视为失败。
"""
from __future__ import annotations

import contextlib
import io
import sys
import unittest
from pathlib import Path
from unittest import mock

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS_DIR))

import compute_release_version as mod  # noqa: E402


class NextFreeVersionTest(unittest.TestCase):
    def test_no_collision(self):
        import datetime as dt

        now = dt.datetime(2026, 12, 25, 18, 0, tzinfo=mod.TZ)
        self.assertEqual(mod.next_free_version(now, set()), "20261225-1800")

    def test_minute_increments_on_collision(self):
        import datetime as dt

        now = dt.datetime(2026, 12, 25, 18, 0, tzinfo=mod.TZ)
        tags = {"v20261225-1800", "v20261225-1801"}
        self.assertEqual(mod.next_free_version(now, tags), "20261225-1802")


class NowIsolationTest(unittest.TestCase):
    def test_now_without_fetch_does_not_read_git_tags(self):
        stdout = io.StringIO()
        # 若实现错误地在 --now 无 --fetch 时调用 git_tags，立即失败。
        with mock.patch.object(
            mod, "git_tags", side_effect=AssertionError("不应读取真实 tag")
        ):
            with contextlib.redirect_stdout(stdout):
                rc = mod.main(
                    [
                        "--now",
                        "2026-12-25T18:00:00+08:00",
                        "--existing-tag",
                        "v20261225-1800",
                    ]
                )
        self.assertEqual(rc, 0)
        output = stdout.getvalue()
        self.assertIn("version=20261225-1801", output)
        self.assertIn("tag=v20261225-1801", output)

    def test_now_with_fetch_reads_tags(self):
        with mock.patch.object(mod, "git_tags", return_value=set()) as git_tags:
            rc = mod.main(
                [
                    "--now",
                    "2026-12-25T18:00:00+08:00",
                    "--fetch",
                ]
            )
        self.assertEqual(rc, 0)
        git_tags.assert_called_once_with(True)

    def test_no_now_reads_tags_without_fetch(self):
        # 不带 --now：即使没有 --fetch 也应读本地 tag（旧行为）。
        with mock.patch.object(mod, "git_tags", return_value=set()) as git_tags:
            rc = mod.main([])
        self.assertEqual(rc, 0)
        git_tags.assert_called_once_with(False)


if __name__ == "__main__":
    unittest.main()
