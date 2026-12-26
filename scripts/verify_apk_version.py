#!/usr/bin/env python3
"""用 aapt2 dump badging 校验已暂存 APK 的包名与 versionName（issue #394 OBS-1）。

自动发版流水线此前只靠 ``-Papp.versionName`` 注入与 Gradle 解析，没有对**产物
本身**的 versionName 做运行时断言；一旦注入未生效或构建用了旧默认值，错误版本
仍会被上传并写进 update.json。本脚本在 ``dist/`` 暂存后用 aapt2 读取 APK 实际
元数据，包名或版本与 CI 计算值不一致即非零退出。

只依赖 Python 标准库；aapt2 解析顺序：``--aapt2`` 参数 → ``AAPT2`` 环境变量 →
``ANDROID_HOME``/``ANDROID_SDK_ROOT`` 下最高版本 build-tools → PATH。
"""
from __future__ import annotations

import argparse
import glob
import os
import re
import shutil
import subprocess
import sys
from pathlib import Path

PACKAGE_RE = re.compile(r"^package:\s+name='([^']+)'", re.MULTILINE)
VERSION_NAME_RE = re.compile(r"versionName='([^']*)'")
VERSION_CODE_RE = re.compile(r"versionCode='([^']*)'")


class ApkMetadataError(RuntimeError):
    """aapt2 输出无法解析，或产物元数据与期望不一致。"""


def parse_badging(text: str) -> dict[str, str]:
    """从 ``aapt2 dump badging`` 文本提取 package / versionName / versionCode。

    只取首行 ``package:`` 字段；缺 package 或 versionName 时抛
    :class:`ApkMetadataError`，不把空版本当成通过。
    """
    pkg_match = PACKAGE_RE.search(text)
    if not pkg_match:
        raise ApkMetadataError("badging 输出中找不到 package: name='...' 行")
    version_match = VERSION_NAME_RE.search(text)
    if not version_match:
        raise ApkMetadataError(
            f"badging 输出中找不到 versionName（package={pkg_match.group(1)}）"
        )
    code_match = VERSION_CODE_RE.search(text)
    return {
        "package": pkg_match.group(1),
        "versionName": version_match.group(1),
        "versionCode": code_match.group(1) if code_match else "",
    }


def find_aapt2(explicit: str | None = None) -> str:
    """按参数/环境变量/SDK 目录/PATH 顺序定位 aapt2 可执行文件。"""
    if explicit:
        path = Path(explicit)
        if not path.is_file():
            raise ApkMetadataError(f"指定的 aapt2 不存在: {explicit}")
        return str(path)

    env_path = os.environ.get("AAPT2")
    if env_path:
        return env_path

    android_home = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if android_home:
        candidates = sorted(
            p
            for p in glob.glob(os.path.join(android_home, "build-tools", "*", "aapt2*"))
            if os.path.isfile(p)
        )
        if candidates:
            return candidates[-1]  # 排序后取最高版本 build-tools

    found = shutil.which("aapt2") or shutil.which("aapt2.exe")
    if found:
        return found

    raise ApkMetadataError(
        "找不到 aapt2：请用 --aapt2 指定，或设置 ANDROID_HOME / AAPT2 环境变量"
    )


def dump_badging(apk: str | Path, aapt2: str) -> str:
    """执行 ``aapt2 dump badging <apk>`` 并返回 stdout 文本。"""
    apk_path = Path(apk)
    if not apk_path.is_file():
        raise ApkMetadataError(f"APK 不存在: {apk_path}")
    proc = subprocess.run(
        [aapt2, "dump", "badging", str(apk_path)],
        capture_output=True,
        text=True,
        check=False,
    )
    if proc.returncode != 0:
        raise ApkMetadataError(
            f"aapt2 dump badging 失败（exit={proc.returncode}）: {apk_path}\n"
            f"stderr: {proc.stderr.strip()}"
        )
    return proc.stdout


def verify_apk(
    apk: str | Path,
    expected_version: str,
    expected_package: str,
    *,
    aapt2: str | None = None,
    badging_text: str | None = None,
) -> dict[str, str]:
    """校验单个 APK 的包名与 versionName。

    ``badging_text`` 仅供单元测试直接注入 aapt2 输出，跳过真实执行。
    不一致时抛 :class:`ApkMetadataError`，消息同时给出 expected/actual。
    """
    if badging_text is None:
        tool = find_aapt2(aapt2)
        badging_text = dump_badging(apk, tool)

    meta = parse_badging(badging_text)
    problems: list[str] = []
    if meta["package"] != expected_package:
        problems.append(
            f"package 期望 {expected_package!r}，实际 {meta['package']!r}"
        )
    if meta["versionName"] != expected_version:
        problems.append(
            f"versionName 期望 {expected_version!r}，实际 {meta['versionName']!r}"
        )
    if problems:
        raise ApkMetadataError(
            f"APK 版本/包名断言失败: {apk}\n  - " + "\n  - ".join(problems)
        )
    return meta


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk", required=True, help="待校验 APK 路径")
    parser.add_argument(
        "--expected-version", required=True, help="期望 versionName（CI 本次计算值）"
    )
    parser.add_argument(
        "--expected-package", required=True, help="期望 applicationId（包名）"
    )
    parser.add_argument(
        "--aapt2", help="aapt2 可执行路径；缺省按 AAPT2/ANDROID_HOME/PATH 查找"
    )
    parser.add_argument(
        "--badging-file",
        help="测试用：直接读取已保存的 aapt2 输出文本，不执行 aapt2",
    )
    args = parser.parse_args(argv)

    badging_text: str | None = None
    if args.badging_file:
        badging_text = Path(args.badging_file).read_text(
            encoding="utf-8", errors="replace"
        )

    try:
        meta = verify_apk(
            args.apk,
            args.expected_version,
            args.expected_package,
            aapt2=args.aapt2,
            badging_text=badging_text,
        )
    except ApkMetadataError as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    print(
        f"OK {args.apk}: package={meta['package']} "
        f"versionName={meta['versionName']} versionCode={meta['versionCode']}"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
