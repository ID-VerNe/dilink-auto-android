"""verify_apk_version.py 的单元测试（issue #394 OBS-1）。

aapt2 输出 fixture 取自本机 build-tools 36.0.0 对 v20261225-1924 两个 release
APK 的真实 ``dump badging`` 首行；不依赖本机安装 aapt2。
"""
from __future__ import annotations

import sys
import unittest
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(SCRIPTS_DIR))

import verify_apk_version as mod  # noqa: E402

PHONE_BADGING = (
    "package: name='com.dilinkauto.client' versionCode='26122519' "
    "versionName='20261225-1924' platformBuildVersionName='14' "
    "compileSdkVersion='34'\n"
    "sdkVersion:'29'\n"
)
CAR_BADGING = (
    "package: name='com.dilinkauto.server' versionCode='26122519' "
    "versionName='20261225-1924' platformBuildVersionName='14'\n"
)


class ParseBadgingTest(unittest.TestCase):
    def test_real_phone_fixture(self):
        meta = mod.parse_badging(PHONE_BADGING)
        self.assertEqual(meta["package"], "com.dilinkauto.client")
        self.assertEqual(meta["versionName"], "20261225-1924")
        self.assertEqual(meta["versionCode"], "26122519")

    def test_real_car_fixture(self):
        meta = mod.parse_badging(CAR_BADGING)
        self.assertEqual(meta["package"], "com.dilinkauto.server")
        self.assertEqual(meta["versionName"], "20261225-1924")

    def test_missing_package_raises(self):
        with self.assertRaises(mod.ApkMetadataError) as ctx:
            mod.parse_badging("application-label:'DiLink'\n")
        self.assertIn("package", str(ctx.exception))

    def test_missing_version_name_raises(self):
        with self.assertRaises(mod.ApkMetadataError) as ctx:
            mod.parse_badging("package: name='x' versionCode='1'\n")
        self.assertIn("versionName", str(ctx.exception))


class VerifyApkTest(unittest.TestCase):
    def test_match_passes(self):
        meta = mod.verify_apk(
            "dist/DiLinkAuto-Phone.apk",
            "20261225-1924",
            "com.dilinkauto.client",
            badging_text=PHONE_BADGING,
        )
        self.assertEqual(meta["versionName"], "20261225-1924")

    def test_version_mismatch_raises_with_expected_actual(self):
        with self.assertRaises(mod.ApkMetadataError) as ctx:
            mod.verify_apk(
                "dist/DiLinkAuto-Phone.apk",
                "20261225-2219",
                "com.dilinkauto.client",
                badging_text=PHONE_BADGING,
            )
        message = str(ctx.exception)
        self.assertIn("versionName", message)
        self.assertIn("'20261225-2219'", message)
        self.assertIn("'20261225-1924'", message)

    def test_package_mismatch_raises(self):
        with self.assertRaises(mod.ApkMetadataError) as ctx:
            mod.verify_apk(
                "dist/DiLinkAuto-Car.apk",
                "20261225-1924",
                "com.dilinkauto.client",  # 故意传手机包名给车机包
                badging_text=CAR_BADGING,
            )
        message = str(ctx.exception)
        self.assertIn("package", message)
        self.assertIn("'com.dilinkauto.server'", message)

    def test_both_mismatches_reported_together(self):
        with self.assertRaises(mod.ApkMetadataError) as ctx:
            mod.verify_apk(
                "x.apk",
                "wrong-version",
                "wrong.package",
                badging_text=PHONE_BADGING,
            )
        message = str(ctx.exception)
        self.assertIn("package 期望", message)
        self.assertIn("versionName 期望", message)


class CliTest(unittest.TestCase):
    def test_cli_happy_path_via_badging_file(self):
        import tempfile

        with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8") as f:
            f.write(PHONE_BADGING)
            badging_path = f.name
        try:
            rc = mod.main(
                [
                    "--apk",
                    "dist/DiLinkAuto-Phone.apk",
                    "--expected-version",
                    "20261225-1924",
                    "--expected-package",
                    "com.dilinkauto.client",
                    "--badging-file",
                    badging_path,
                ]
            )
            self.assertEqual(rc, 0)
        finally:
            Path(badging_path).unlink(missing_ok=True)

    def test_cli_mismatch_returns_1(self):
        import tempfile

        with tempfile.NamedTemporaryFile("w", suffix=".txt", delete=False, encoding="utf-8") as f:
            f.write(PHONE_BADGING)
            badging_path = f.name
        try:
            rc = mod.main(
                [
                    "--apk",
                    "dist/x.apk",
                    "--expected-version",
                    "99999999-9999",
                    "--expected-package",
                    "com.dilinkauto.client",
                    "--badging-file",
                    badging_path,
                ]
            )
            self.assertEqual(rc, 1)
        finally:
            Path(badging_path).unlink(missing_ok=True)

    def test_find_aapt2_explicit_missing_raises(self):
        with self.assertRaises(mod.ApkMetadataError):
            mod.find_aapt2("C:/definitely/not/aapt2")


if __name__ == "__main__":
    unittest.main()
