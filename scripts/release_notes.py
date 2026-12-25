#!/usr/bin/env python3
"""生成发版 Release notes 的「变更」段落（issue #394 OBS-5）。

首次自动发版把 ``v1.0.3..HEAD`` 的全部提交原样写进 Release body 与
``update.json.notes``（实测 update.json 24068 字节），手机端更新弹窗需要解析、
展示这份文本，体积失控。本模块把提交采集与截断抽成可单测的纯函数：

- 条数上限 ``MAX_COMMITS``（默认 60）：``git log`` 按时间倒序，只保留最近 N 条；
- 字节上限 ``MAX_NOTES_BYTES``（默认 12000，UTF-8）：整段（含结尾提示）仍超限
  时，从最旧的保留行逐行丢弃，避免超长 subject 把 notes 撑大；
- 被省略的条数在结尾写明「其余 N 条见 git log / GitHub Release」。

git 采集/回退口径与 build-release.yml 旧内联 bash 一致：有上一 tag 时取
``<tag>..HEAD``，区间为空或无 tag 时回退 ``HEAD~30..HEAD``，仍为空则取最近 30 条。

只依赖 Python 标准库。
"""
from __future__ import annotations

import argparse
import subprocess
import sys
from dataclasses import dataclass
from pathlib import Path

MAX_COMMITS = 60
MAX_NOTES_BYTES = 12000
FALLBACK_COMMITS = 30


@dataclass(frozen=True)
class CommitList:
    """一次提交采集的结果。"""

    lines: list[str]
    total: int  # 截断前的提交条数
    range_spec: str  # 实际使用的 git 区间/参数（用于结尾提示）
    prev_tag: str  # 非空表示按上一 tag 区间；空表示近期提交回退


def git_log(spec: str) -> list[str]:
    """执行 ``git log <spec> --no-merges``，返回非空提交行；失败返回空列表。"""
    proc = subprocess.run(
        [
            "git",
            "log",
            spec,
            "--no-merges",
            "--pretty=format:- %s (%h)",
        ],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        return []
    return [line for line in proc.stdout.splitlines() if line.strip()]


def collect_commits(
    prev_tag: str = "",
    *,
    head: str = "HEAD",
    fallback: int = FALLBACK_COMMITS,
) -> CommitList:
    """按旧 workflow 口径采集提交；tag 区间为空时逐级回退到最近 N 条。"""
    if prev_tag:
        range_spec = f"{prev_tag}..{head}"
        lines = git_log(range_spec)
        if lines:
            return CommitList(
                lines=lines, total=len(lines), range_spec=range_spec, prev_tag=prev_tag
            )

    # 无 tag，或 tag 区间没有提交（例如 tag 恰好指向 HEAD）：HEAD~N..HEAD。
    range_spec = f"HEAD~{fallback}..{head}"
    lines = git_log(range_spec)
    if not lines:
        # 浅克隆/HEAD~N 不可用时的最终兜底：直接取最近 N 条。
        range_spec = f"-{fallback}"
        lines = git_log(range_spec)

    return CommitList(
        lines=lines, total=len(lines), range_spec=range_spec, prev_tag=""
    )


def truncate_by_count(
    lines: list[str], max_commits: int = MAX_COMMITS
) -> list[str]:
    """按条数截断，保留最新的 ``max_commits`` 行（输入已按时间倒序）。"""
    if max_commits <= 0:
        return list(lines)
    return list(lines[:max_commits])


def render_changes_section(
    lines: list[str],
    *,
    prev_tag: str = "",
    range_spec: str = "",
    total: int | None = None,
    max_commits: int = MAX_COMMITS,
    max_bytes: int = MAX_NOTES_BYTES,
) -> str:
    """渲染完整的 ``## 变更`` 段落（含截断提示）。

    先按条数截断，再在整段 UTF-8 字节超限时从最旧保留行继续丢弃；
    ``total`` 为截断前总数（默认取 ``len(lines)``）。
    """
    if total is None:
        total = len(lines)

    kept = truncate_by_count(lines, max_commits)

    def intro() -> str:
        if prev_tag:
            return f"自 `{prev_tag}` 以来的提交："
        return "近期提交："

    def omitted_footer(omitted: int) -> str:
        if omitted <= 0:
            return ""
        if range_spec:
            log_hint = f"`git log {range_spec} --no-merges`"
        else:
            log_hint = "`git log --no-merges`"
        return (
            f"\n> 其余 {omitted} 条提交未展开（区间共 {total} 条）；"
            f"完整列表见 {log_hint} 或 GitHub Release 页面。\n"
        )

    def build(kept_lines: list[str], omitted: int) -> str:
        body = "\n".join(kept_lines)
        text = f"## 变更\n\n{intro()}\n\n{body}\n"
        footer = omitted_footer(omitted)
        if footer:
            text += "\n" + footer
        return text

    omitted = total - len(kept)

    # 字节兜底：整段（含结尾提示）仍超预算时，从最旧的保留行继续丢弃。
    # 每行是完整提交（不切半行），循环到满足预算或只剩 1 行。
    while len(kept) > 1:
        rendered = build(kept, omitted)
        if len(rendered.encode("utf-8")) <= max_bytes:
            break
        kept.pop()
        omitted = total - len(kept)

    return build(kept, omitted)


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--output", help="写入的 Markdown 文件；缺省输出到 stdout"
    )
    parser.add_argument(
        "--prev-tag",
        default="",
        help="上一个 tag（如 v20261225-1924）；为空时按近期提交回退",
    )
    parser.add_argument(
        "--max-commits", type=int, default=MAX_COMMITS, help="最多展开的提交条数"
    )
    parser.add_argument(
        "--max-bytes",
        type=int,
        default=MAX_NOTES_BYTES,
        help="整段 notes 的 UTF-8 字节上限（兜底）",
    )
    args = parser.parse_args(argv)

    commits = collect_commits(args.prev_tag)
    section = render_changes_section(
        commits.lines,
        prev_tag=commits.prev_tag,
        range_spec=commits.range_spec,
        total=commits.total,
        max_commits=args.max_commits,
        max_bytes=args.max_bytes,
    )

    if args.output:
        output_path = Path(args.output)
        output_path.write_text(section, encoding="utf-8")
        print(
            f"wrote {output_path}: total={commits.total} "
            f"bytes={len(section.encode('utf-8'))}",
            file=sys.stderr,
        )
    else:
        sys.stdout.write(section)
    return 0


if __name__ == "__main__":
    sys.exit(main())
