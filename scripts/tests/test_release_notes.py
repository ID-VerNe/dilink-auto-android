"""release_notes.py 截断/采集逻辑的单元测试（issue #394 OBS-5）。"""
from __future__ import annotations

import sys
import unittest
from pathlib import Path
from unittest import mock

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS_DIR))

import release_notes as mod  # noqa: E402


def commit_line(i: int) -> str:
    return f"- 提交 {i:03d}（{i:07x}）"


class TruncateCountTest(unittest.TestCase):
    def test_below_limit_keeps_all_no_footer(self):
        lines = [commit_line(i) for i in range(3)]
        text = mod.render_changes_section(
            lines, prev_tag="v1.0.3", range_spec="v1.0.3..HEAD"
        )
        self.assertIn("自 `v1.0.3` 以来的提交：", text)
        self.assertEqual(text.count("\n- "), 3)
        self.assertNotIn("其余", text)

    def test_count_cap_keeps_newest_and_reports_omitted(self):
        lines = [commit_line(i) for i in range(100)]  # 倒序：0 最新
        text = mod.render_changes_section(
            lines,
            prev_tag="v1.0.3",
            range_spec="v1.0.3..HEAD",
            max_commits=60,
        )
        self.assertEqual(text.count("\n- "), 60)
        self.assertIn(commit_line(0), text)  # 最新保留
        self.assertNotIn(commit_line(99), text)  # 最旧被截
        self.assertIn("其余 40 条提交未展开（区间共 100 条）", text)
        self.assertIn("git log v1.0.3..HEAD --no-merges", text)

    def test_exact_limit_no_footer(self):
        lines = [commit_line(i) for i in range(60)]
        text = mod.render_changes_section(lines, max_commits=60)
        self.assertNotIn("其余", text)
        self.assertEqual(text.count("\n- "), 60)

    def test_empty_list(self):
        text = mod.render_changes_section([], prev_tag="", range_spec="HEAD~30..HEAD")
        self.assertIn("近期提交：", text)
        self.assertNotIn("其余", text)


class ByteBudgetTest(unittest.TestCase):
    def test_byte_cap_drops_oldest_kept_lines(self):
        # 60 条 × 较长 subject，条数上限不触发，但 12000 字节预算应继续裁剪。
        lines = [
            "- " + "很长的提交说明" * 20 + f" ({i:07x})"
            for i in range(60)
        ]
        text = mod.render_changes_section(
            lines, max_commits=60, max_bytes=4000
        )
        self.assertLessEqual(len(text.encode("utf-8")), 4000)
        shown = text.count("\n- ")
        self.assertGreater(shown, 0)
        self.assertLess(shown, 60)
        # 被裁剪的是最旧（尾部）行：最新的第一条必须还在。
        self.assertIn(lines[0], text)
        self.assertIn("条提交未展开", text)

    def test_byte_budget_does_not_cut_mid_line(self):
        lines = ["- " + "字" * 500 for _ in range(10)]
        text = mod.render_changes_section(lines, max_commits=60, max_bytes=1000)
        for line in text.splitlines():
            if line.startswith("- "):
                self.assertTrue(line.endswith("）") or len(line) <= 500 + 2)


class CollectCommitsTest(unittest.TestCase):
    def test_prev_tag_range_used_when_nonempty(self):
        with mock.patch.object(mod, "git_log", return_value=["- a (1)"]) as log:
            result = mod.collect_commits("v1.0.3")
        log.assert_called_once_with("v1.0.3..HEAD")
        self.assertEqual(result.prev_tag, "v1.0.3")
        self.assertEqual(result.range_spec, "v1.0.3..HEAD")
        self.assertEqual(result.total, 1)

    def test_empty_tag_range_falls_back_to_recent_30(self):
        # 第一次（tag 区间）与 HEAD~30 均空，最终 -30 有内容。
        side_effect = [[], [], ["- recent (h)"]]
        with mock.patch.object(mod, "git_log", side_effect=side_effect) as log:
            result = mod.collect_commits("v1.0.3", fallback=30)
        calls = [c.args[0] for c in log.call_args_list]
        self.assertEqual(calls, ["v1.0.3..HEAD", "HEAD~30..HEAD", "-30"])
        self.assertEqual(result.prev_tag, "")
        self.assertEqual(result.range_spec, "-30")
        self.assertEqual(result.lines, ["- recent (h)"])

    def test_no_prev_tag_skips_tag_range(self):
        with mock.patch.object(mod, "git_log", return_value=["- x"]) as log:
            result = mod.collect_commits("")
        log.assert_called_once_with("HEAD~30..HEAD")
        self.assertEqual(result.prev_tag, "")


class CliTest(unittest.TestCase):
    def test_cli_writes_file_and_reports_bytes(self):
        import tempfile

        with tempfile.TemporaryDirectory() as d:
            out = Path(d) / "notes.md"
            with mock.patch.object(
                mod,
                "collect_commits",
                return_value=mod.CommitList(
                    lines=["- a (1)"], total=1, range_spec="vX..HEAD", prev_tag="vX"
                ),
            ):
                rc = mod.main(["--output", str(out), "--prev-tag", "vX"])
            self.assertEqual(rc, 0)
            content = out.read_text(encoding="utf-8")
            self.assertIn("## 变更", content)
            self.assertIn("- a (1)", content)


if __name__ == "__main__":
    unittest.main()
