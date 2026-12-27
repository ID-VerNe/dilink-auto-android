#!/usr/bin/env python3
"""按 UTC+8 当前时间计算下一个可用的日期-时间版本号（issue #390）。

发版流水线（.github/workflows/build-release.yml）调用：版本号不再由人工写进
gradle.properties，而是取构建时刻的 UTC+8 时间（YYYYMMDD-HHMM）。同一分钟已有
同名 tag（vYYYYMMDD-HHMM）时往后挪 1 分钟，循环到空闲为止——与 abdm-rs 的
release 版本计算同思路。

输出为两行 shell 赋值（version=... / tag=v...），可直接追加到 $GITHUB_OUTPUT。

注意：``--now`` 仅用于测试隔离。指定 ``--now`` 且不带 ``--fetch`` 时，脚本既不
读本地 git tag 也不 fetch 远端，已存在 tag 只来自 ``--existing-tag``；真实发版
必须带 ``--fetch``（见 .github/workflows/build-release.yml，issue #394 OBS-4）。
"""
from __future__ import annotations

import argparse
import datetime as dt
import re
import subprocess
import sys

VERSION_RE = re.compile(r"^\d{8}-\d{4}$")
# 北京时间固定 UTC+8（无夏令时），用固定偏移避免依赖系统 tzdata。
TZ = dt.timezone(dt.timedelta(hours=8), "UTC+8")


def next_free_version(now: dt.datetime, existing_tags: set[str]) -> str:
    current = now.astimezone(TZ)
    while True:
        version = current.strftime("%Y%m%d-%H%M")
        if f"v{version}" not in existing_tags:
            return version
        current += dt.timedelta(minutes=1)


def git_tags(fetch: bool) -> set[str]:
    if fetch:
        subprocess.run(["git", "fetch", "--tags", "--quiet", "origin"], check=True)
    out = subprocess.run(
        ["git", "tag", "--list"], check=True, capture_output=True, text=True
    ).stdout
    return {line.strip() for line in out.splitlines() if line.strip()}


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--fetch", action="store_true", help="先从 origin 拉取 tag")
    parser.add_argument(
        "--now",
        help=(
            "测试隔离用：覆盖当前时间（ISO 8601，如 2026-12-25T18:00:00+08:00）；"
            "不带 --fetch 时不读取真实 tag，tag 仅来自 --existing-tag"
        ),
    )
    parser.add_argument(
        "--existing-tag", action="append", default=[], help="测试用：额外视为已存在的 tag"
    )
    args = parser.parse_args(argv)

    now = dt.datetime.fromisoformat(args.now) if args.now else dt.datetime.now(TZ)
    tags = set(args.existing_tag)
    if args.now is None or args.fetch:
        tags |= git_tags(args.fetch)

    version = next_free_version(now, tags)
    if not VERSION_RE.match(version):
        print(f"ERROR: 计算出的版本号 {version!r} 不符合 YYYYMMDD-HHMM", file=sys.stderr)
        return 1
    print(f"version={version}")
    print(f"tag=v{version}")
    print(
        f"计算版本 v{version}（UTC+8，当前时间 {now.astimezone(TZ).isoformat()}）",
        file=sys.stderr,
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
