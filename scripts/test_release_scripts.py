#!/usr/bin/env python3
"""发版 Python 脚本的离线冒烟测试。

覆盖两条由 .github/workflows/build-release.yml 自动调用的发版脚本：
1. scripts/compute_release_version.py：验证 UTC+8 的 YYYYMMDD-HHMM 格式化、
   撞 tag 时的分钟递增，以及 stdout 的 version= / tag= 输出行。
2. scripts/generate_update_manifest.py：在临时目录使用最小有效 PK\\x03\\x04 APK
   假件与发布说明文件，验证 update.json 字段、SHA-256 摘要，以及非法输入返回非零退出码。

只依赖 Python 标准库，可完全离线运行。
"""
from __future__ import annotations

import hashlib
import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
COMPUTE_SCRIPT = ROOT / "scripts" / "compute_release_version.py"
MANIFEST_SCRIPT = ROOT / "scripts" / "generate_update_manifest.py"
VERSION_RE = re.compile(r"^\d{8}-\d{4}$")


def run_script(script: Path, *args: str) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        [sys.executable, str(script), *args],
        cwd=ROOT,
        capture_output=True,
        text=True,
        check=False,
    )


class ComputeReleaseVersionTests(unittest.TestCase):
    def test_formats_utc8_version_and_tag_lines(self) -> None:
        proc = run_script(COMPUTE_SCRIPT, "--now", "2026-12-25T18:05:00+08:00")
        self.assertEqual(proc.returncode, 0, msg=proc.stderr)
        lines = proc.stdout.strip().splitlines()
        self.assertEqual(lines, ["version=20261225-1805", "tag=v20261225-1805"])
        version = lines[0].split("=", 1)[1]
        self.assertRegex(version, VERSION_RE)

    def test_converts_utc_input_to_utc8(self) -> None:
        proc = run_script(COMPUTE_SCRIPT, "--now", "2026-12-25T10:05:00+00:00")
        self.assertEqual(proc.returncode, 0, msg=proc.stderr)
        self.assertEqual(
            proc.stdout.strip().splitlines(),
            ["version=20261225-1805", "tag=v20261225-1805"],
        )

    def test_increments_minute_on_tag_collision(self) -> None:
        proc = run_script(
            COMPUTE_SCRIPT,
            "--now",
            "2026-12-25T18:05:00+08:00",
            "--existing-tag",
            "v20261225-1805",
        )
        self.assertEqual(proc.returncode, 0, msg=proc.stderr)
        self.assertEqual(
            proc.stdout.strip().splitlines(),
            ["version=20261225-1806", "tag=v20261225-1806"],
        )

    def test_increments_across_day_boundary_on_chained_collisions(self) -> None:
        proc = run_script(
            COMPUTE_SCRIPT,
            "--now",
            "2026-12-25T23:59:00+08:00",
            "--existing-tag",
            "v20261225-2359",
            "--existing-tag",
            "v20261226-0000",
        )
        self.assertEqual(proc.returncode, 0, msg=proc.stderr)
        self.assertEqual(
            proc.stdout.strip().splitlines(),
            ["version=20261226-0001", "tag=v20261226-0001"],
        )


class GenerateUpdateManifestTests(unittest.TestCase):
    def _write_apk_fixtures(self, dist_dir: Path) -> tuple[bytes, bytes]:
        phone_bytes = b"PK\x03\x04phone-apk-fixture-payload"
        car_bytes = b"PK\x03\x04car-apk-fixture-payload-longer"
        (dist_dir / "DiLinkAuto-Phone.apk").write_bytes(phone_bytes)
        (dist_dir / "DiLinkAuto-Car.apk").write_bytes(car_bytes)
        return phone_bytes, car_bytes

    def test_generates_valid_update_json_and_digests(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist_dir = Path(tmp)
            phone_bytes, car_bytes = self._write_apk_fixtures(dist_dir)
            notes_file = dist_dir / "release-notes.md"
            notes_file.write_text("## 变更\n\n- 离线冒烟测试\n", encoding="utf-8")

            proc = run_script(
                MANIFEST_SCRIPT,
                "--dist-dir",
                str(dist_dir),
                "--version",
                "20261225-1805",
                "--tag",
                "v20261225-1805",
                "--repo",
                "ID-VerNe/dilink-auto-android",
                "--notes-file",
                str(notes_file),
                "--published-at",
                "2026-12-25T10:05:00Z",
            )
            self.assertEqual(proc.returncode, 0, msg=proc.stderr)

            manifest_path = dist_dir / "update.json"
            self.assertTrue(manifest_path.is_file())
            doc = json.loads(manifest_path.read_text(encoding="utf-8"))

            self.assertEqual(doc["schema"], 1)
            self.assertEqual(doc["version"], "20261225-1805")
            self.assertEqual(doc["tag"], "v20261225-1805")
            self.assertEqual(doc["published_at"], "2026-12-25T10:05:00Z")
            self.assertEqual(
                doc["html_url"],
                "https://github.com/ID-VerNe/dilink-auto-android/releases/tag/v20261225-1805",
            )
            self.assertEqual(doc["notes"], "## 变更\n\n- 离线冒烟测试")

            self.assertEqual(
                doc["phone_apk"],
                {
                    "name": "DiLinkAuto-Phone.apk",
                    "size": len(phone_bytes),
                    "sha256": hashlib.sha256(phone_bytes).hexdigest(),
                    "url": "https://github.com/ID-VerNe/dilink-auto-android/releases/download/v20261225-1805/DiLinkAuto-Phone.apk",
                },
            )
            self.assertEqual(
                doc["car_apk"],
                {
                    "name": "DiLinkAuto-Car.apk",
                    "size": len(car_bytes),
                    "sha256": hashlib.sha256(car_bytes).hexdigest(),
                    "url": "https://github.com/ID-VerNe/dilink-auto-android/releases/download/v20261225-1805/DiLinkAuto-Car.apk",
                },
            )

    def test_fails_on_invalid_version_format(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist_dir = Path(tmp)
            self._write_apk_fixtures(dist_dir)
            proc = run_script(
                MANIFEST_SCRIPT,
                "--dist-dir",
                str(dist_dir),
                "--version",
                "1.0.0",
                "--tag",
                "v1.0.0",
            )
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("ERROR:", proc.stderr)

    def test_fails_on_mismatched_tag(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist_dir = Path(tmp)
            self._write_apk_fixtures(dist_dir)
            proc = run_script(
                MANIFEST_SCRIPT,
                "--dist-dir",
                str(dist_dir),
                "--version",
                "20261225-1805",
                "--tag",
                "v20261225-1806",
            )
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("ERROR:", proc.stderr)

    def test_fails_on_missing_apk(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist_dir = Path(tmp)
            (dist_dir / "DiLinkAuto-Phone.apk").write_bytes(b"PK\x03\x04only-phone")
            proc = run_script(
                MANIFEST_SCRIPT,
                "--dist-dir",
                str(dist_dir),
                "--version",
                "20261225-1805",
                "--tag",
                "v20261225-1805",
            )
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("ERROR:", proc.stderr)

    def test_fails_on_non_zip_apk_magic(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist_dir = Path(tmp)
            (dist_dir / "DiLinkAuto-Phone.apk").write_bytes(b"NOT_A_ZIP_FILE")
            (dist_dir / "DiLinkAuto-Car.apk").write_bytes(b"PK\x03\x04valid-car")
            proc = run_script(
                MANIFEST_SCRIPT,
                "--dist-dir",
                str(dist_dir),
                "--version",
                "20261225-1805",
                "--tag",
                "v20261225-1805",
            )
            self.assertNotEqual(proc.returncode, 0)
            self.assertIn("ERROR:", proc.stderr)


if __name__ == "__main__":
    unittest.main()
