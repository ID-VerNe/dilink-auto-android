"""scripts/check_release_paths.py 的 stdlib 单元测试。"""

from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

SCRIPTS_DIR = Path(__file__).resolve().parents[1]
if str(SCRIPTS_DIR) not in sys.path:
    sys.path.insert(0, str(SCRIPTS_DIR))

import check_release_paths  # noqa: E402


class CheckReleasePathsTest(unittest.TestCase):
    def test_matches_android_module_main_and_release_sources(self) -> None:
        positives = [
            "app-client/src/main/java/com/dilinkauto/client/MainActivity.kt",
            "app-client/src/release/res/values/strings.xml",
            "app-client/build.gradle.kts",
            "app-client/proguard-rules.pro",
            "app-server/src/main/res/values/strings.xml",
            "app-server/src/release/AndroidManifest.xml",
            "app-server/build.gradle.kts",
            "app-server/proguard-rules.pro",
            "vd-server/src/main/java/com/dilinkauto/vdserver/PipelineServer.kt",
            "vd-server/build.gradle.kts",
            "protocol/src/main/java/com/dilinkauto/protocol/Adb.kt",
            "protocol-core/src/main/kotlin/com/dilinkauto/protocol/Frame.kt",
        ]
        for path in positives:
            with self.subTest(path=path):
                self.assertTrue(check_release_paths.matches_release_path(path))

    def test_matches_root_gradle_and_release_workflow_files(self) -> None:
        positives = [
            "build.gradle.kts",
            "settings.gradle.kts",
            "gradle.properties",
            "gradlew",
            "gradle/verification-metadata.xml",
            "gradle/wrapper/gradle-wrapper.properties",
            ".github/workflows/build-release.yml",
            ".github/workflows/verify-reusable.yml",
            ".github/actions/setup-android-gradle/action.yml",
            "scripts/check_release_paths.py",
            "scripts/compute_release_version.py",
            "scripts/verify_apk_version.py",
            "scripts/release_notes.py",
            "scripts/generate_update_manifest.py",
        ]
        for path in positives:
            with self.subTest(path=path):
                self.assertTrue(check_release_paths.matches_release_path(path))

    def test_excludes_tests_debug_desktop_docs_and_baselines(self) -> None:
        negatives = [
            "app-client/src/test/java/com/dilinkauto/client/LogSharerTest.kt",
            "app-server/src/debug/AndroidManifest.xml",
            "app-server/lint-baseline.xml",
            "app-server/detekt-baseline.xml",
            "vd-server/src/test/java/com/dilinkauto/vdserver/PipelineTest.kt",
            "app-desktop/src/main/kotlin/com/dilinkauto/desktop/Main.kt",
            "app-desktop/build.gradle.kts",
            "docs/release.md",
            "docs/PR_GUIDE.md",
            "AGENTS.md",
            "README.md",
            ".github/workflows/build.yml",
            "scripts/tests/test_check_release_paths.py",
            "evidence/2026-12-30-560-car-command-router-shutdown/SUMMARY.md",
        ]
        for path in negatives:
            with self.subTest(path=path):
                self.assertFalse(check_release_paths.matches_release_path(path))

    def test_find_matching_release_paths_filters_and_sorts(self) -> None:
        changed = [
            "docs/release.md",
            "vd-server/build.gradle.kts",
            "app-desktop/src/main/kotlin/Main.kt",
            "gradle/verification-metadata.xml",
        ]
        self.assertEqual(
            check_release_paths.find_matching_release_paths(changed),
            ["gradle/verification-metadata.xml", "vd-server/build.gradle.kts"],
        )

    def test_git_commit_diff_and_github_output(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp) / "repo"
            repo.mkdir()
            git = lambda *args: subprocess.run(  # noqa: E731
                ["git", *args],
                cwd=repo,
                check=True,
                capture_output=True,
                text=True,
            )
            git("init")
            git("config", "user.email", "test@example.com")
            git("config", "user.name", "Test")

            (repo / "README.md").write_text("init\n", encoding="utf-8")
            git("add", "README.md")
            git("commit", "-m", "init")

            (repo / "docs").mkdir()
            (repo / "docs" / "note.md").write_text("doc only\n", encoding="utf-8")
            git("add", "docs/note.md")
            git("commit", "-m", "docs change")
            doc_sha = git("rev-parse", "HEAD").stdout.strip()

            self.assertEqual(
                check_release_paths.get_commit_changed_files(doc_sha, repo_dir=repo),
                ["docs/note.md"],
            )
            self.assertEqual(
                check_release_paths.find_matching_release_paths(
                    check_release_paths.get_commit_changed_files(doc_sha, repo_dir=repo)
                ),
                [],
            )

            (repo / "gradle").mkdir()
            (repo / "gradle" / "verification-metadata.xml").write_text("<v/>\n", encoding="utf-8")
            git("add", "gradle/verification-metadata.xml")
            git("commit", "-m", "gradle change")
            rel_sha = git("rev-parse", "HEAD").stdout.strip()

            self.assertEqual(
                check_release_paths.find_matching_release_paths(
                    check_release_paths.get_commit_changed_files(rel_sha, repo_dir=repo)
                ),
                ["gradle/verification-metadata.xml"],
            )


if __name__ == "__main__":
    unittest.main()
