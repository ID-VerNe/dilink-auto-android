#!/usr/bin/env python3
"""评估指定提交是否命中 Android 发版路径白名单。

供 `.github/workflows/build-release.yml` 的只读 `eligibility` job 调用：
在 `Build (Main)` 于 `main` 分支 push 校验通过后，检查该次合并提交相对第一父提交
（`--first-parent`）变更的文件列表，判断是否需要继续执行 `build` 与 `publish`。
"""

from __future__ import annotations

import argparse
import re
import subprocess
import sys
from collections.abc import Iterable, Sequence
from pathlib import Path

# 与原 .github/workflows/build-release.yml on.push.paths 保持严格一致的白名单，
# 并额外包含本脚本自身。排除 src/test/**、src/debug/**、detekt/lint baseline、
# :app-desktop 与文档变更。
RELEASE_PATH_ALLOWLIST: tuple[str, ...] = (
    # Android 发版模块源码与构建配置
    "app-client/src/main/**",
    "app-client/src/release/**",
    "app-client/build.gradle.kts",
    "app-client/proguard-rules.pro",
    "app-server/src/main/**",
    "app-server/src/release/**",
    "app-server/build.gradle.kts",
    "app-server/proguard-rules.pro",
    "vd-server/src/main/**",
    "vd-server/src/release/**",
    "vd-server/build.gradle.kts",
    "vd-server/proguard-rules.pro",
    "protocol/src/main/**",
    "protocol/src/release/**",
    "protocol/build.gradle.kts",
    "protocol/proguard-rules.pro",
    "protocol-core/src/main/**",
    "protocol-core/src/release/**",
    "protocol-core/build.gradle.kts",
    "protocol-core/proguard-rules.pro",
    # 根 Gradle 与工具链配置
    "build.gradle.kts",
    "settings.gradle.kts",
    "gradle.properties",
    "gradlew",
    "gradle/**",
    # 发版流水线与脚本
    ".github/workflows/build-release.yml",
    ".github/workflows/verify-reusable.yml",
    ".github/actions/setup-android-gradle/**",
    "scripts/check_release_paths.py",
    "scripts/compute_release_version.py",
    "scripts/verify_apk_version.py",
    "scripts/release_notes.py",
    "scripts/generate_update_manifest.py",
)


def _glob_to_regex(pattern: str) -> re.Pattern[str]:
    """将 GitHub Actions 风格路径 glob（支持 `**` 与 `*`）编译为正则表达式。"""
    normalized = pattern.replace("\\", "/")
    parts: list[str] = ["^"]
    i = 0
    length = len(normalized)
    while i < length:
        if normalized[i : i + 3] == "**/":
            parts.append("(?:.*/)?")
            i += 3
        elif normalized[i : i + 2] == "**":
            parts.append(".*")
            i += 2
        elif normalized[i] == "*":
            parts.append("[^/]*")
            i += 1
        elif normalized[i] == "?":
            parts.append("[^/]")
            i += 1
        else:
            parts.append(re.escape(normalized[i]))
            i += 1
    parts.append("$")
    return re.compile("".join(parts))


_COMPILED_PATTERNS: tuple[tuple[str, re.Pattern[str]], ...] = tuple(
    (pat, _glob_to_regex(pat)) for pat in RELEASE_PATH_ALLOWLIST
)


def matches_release_path(path: str) -> bool:
    """判断单个仓库相对路径是否命中 Android 发版路径白名单。"""
    normalized = path.replace("\\", "/")
    while normalized.startswith("./"):
        normalized = normalized[2:]
    return any(regex.match(normalized) is not None for _, regex in _COMPILED_PATTERNS)


def find_matching_release_paths(changed_files: Iterable[str]) -> list[str]:
    """返回变更文件列表中命中白名单的文件（保持去重与排序）。"""
    return sorted({f.replace("\\", "/") for f in changed_files if f and matches_release_path(f)})


def get_commit_changed_files(commit: str, repo_dir: Path | None = None) -> list[str]:
    """通过 git diff-tree 读取指定提交相对第一父提交的变更文件列表。"""
    cmd = [
        "git",
        "diff-tree",
        "--no-commit-id",
        "--name-only",
        "-r",
        "-m",
        "--first-parent",
        "--root",
        commit,
    ]
    result = subprocess.run(
        cmd,
        cwd=str(repo_dir) if repo_dir else None,
        check=True,
        capture_output=True,
        text=True,
    )
    return [line.strip() for line in result.stdout.splitlines() if line.strip()]


def main(argv: Sequence[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="评估指定提交是否命中 Android 发版路径白名单。"
    )
    parser.add_argument(
        "--commit",
        required=True,
        help="要检查的 Git 提交 SHA（例如 github.event.workflow_run.head_sha）。",
    )
    parser.add_argument(
        "--github-output",
        type=Path,
        default=None,
        help="可选：$GITHUB_OUTPUT 文件路径，写入 should_release 与 commit_sha。",
    )
    args = parser.parse_args(argv)

    changed_files = get_commit_changed_files(args.commit)
    matched = find_matching_release_paths(changed_files)
    should_release = "true" if matched else "false"

    print(f"Commit: {args.commit}")
    print(f"Changed files ({len(changed_files)}): {changed_files}")
    print(f"Matched release paths ({len(matched)}): {matched}")
    print(f"should_release={should_release}")

    if args.github_output is not None:
        with args.github_output.open("a", encoding="utf-8") as fh:
            fh.write(f"should_release={should_release}\n")
            fh.write(f"commit_sha={args.commit}\n")

    return 0


if __name__ == "__main__":
    sys.exit(main())
