#!/usr/bin/env python3
"""生成 App 自更新用的 update.json（issue #390 / #391）。

读取 dist 目录里的 DiLinkAuto-Phone.apk 与 DiLinkAuto-Car.apk，计算文件大小与
SHA-256，连同版本号、tag、发布说明写出 update.json。手机端通过固定地址
`/releases/latest/download/update.json` 拉取（不经过 GitHub API，避开未认证限流）。

只依赖 Python 标准库。
"""
from __future__ import annotations

import argparse
import datetime as dt
import hashlib
import json
import re
import sys
from pathlib import Path

VERSION_RE = re.compile(r"^\d{8}-\d{4}$")
APKS = (("phone_apk", "DiLinkAuto-Phone.apk"), ("car_apk", "DiLinkAuto-Car.apk"))


def sha256_file(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as handle:
        for chunk in iter(lambda: handle.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def build_manifest(
    dist_dir: Path, version: str, tag: str, repo: str, notes: str, published_at: str
) -> dict:
    if not VERSION_RE.match(version):
        raise ValueError(f"version 不符合 YYYYMMDD-HHMM: {version!r}")
    if tag != f"v{version}":
        raise ValueError(f"tag({tag}) 必须等于 v{version}")
    base_url = f"https://github.com/{repo}/releases/download/{tag}"
    doc: dict = {
        "schema": 1,
        "version": version,
        "tag": tag,
        "published_at": published_at,
        "html_url": f"https://github.com/{repo}/releases/tag/{tag}",
        "notes": notes,
    }
    for key, filename in APKS:
        apk = dist_dir / filename
        if not apk.is_file():
            raise FileNotFoundError(f"缺少 {apk}")
        with apk.open("rb") as handle:
            magic = handle.read(4)
        if magic != b"PK\x03\x04":
            raise ValueError(f"{apk} 不是 ZIP/APK（magic={magic!r}）")
        doc[key] = {
            "name": filename,
            "size": apk.stat().st_size,
            "sha256": sha256_file(apk),
            "url": f"{base_url}/{filename}",
        }
    return doc


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--dist-dir", required=True)
    parser.add_argument("--version", required=True)
    parser.add_argument("--tag", required=True)
    parser.add_argument("--repo", default="ID-VerNe/dilink-auto-android")
    parser.add_argument("--notes-file")
    parser.add_argument("--published-at")
    parser.add_argument("--output", help="默认 <dist-dir>/update.json")
    args = parser.parse_args()

    dist_dir = Path(args.dist_dir)
    notes = ""
    if args.notes_file:
        notes = Path(args.notes_file).read_text(encoding="utf-8").strip()
    published_at = args.published_at or dt.datetime.now(dt.timezone.utc).strftime(
        "%Y-%m-%dT%H:%M:%SZ"
    )
    try:
        doc = build_manifest(dist_dir, args.version, args.tag, args.repo, notes, published_at)
    except (OSError, ValueError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1
    output = Path(args.output) if args.output else dist_dir / "update.json"
    output.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(
        f"wrote {output}: version={doc['version']} "
        f"phone_sha256={doc['phone_apk']['sha256'][:12]}… "
        f"car_sha256={doc['car_apk']['sha256'][:12]}…"
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())