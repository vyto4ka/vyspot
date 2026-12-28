#!/usr/bin/env python3
"""Unit tests for tool/release/make_notes.py and repository release metadata."""

from __future__ import annotations

from datetime import datetime, timezone
from pathlib import Path
import re
import sys
import tempfile
import unittest

RELEASE_DIR = Path(__file__).resolve().parent
REPO_ROOT = RELEASE_DIR.parent.parent
if str(RELEASE_DIR) not in sys.path:
    sys.path.insert(0, str(RELEASE_DIR))

import make_notes  # noqa: E402


SAMPLE_CHANGELOG = """# История изменений

## [Unreleased]

- Невышедшее изменение

## [0.0.3] - 2026-12-28
> Удержание состояния ошибки старта и диагностика Rust JNI

### 🐛 Исправлено
- Исправлено стирание `PHASE_ERROR`, подробности в [CONTRACTS.md](docs/CONTRACTS.md#errors).
- Внешняя ссылка [keqdroid](https://github.com/Lemonochka/keqdroid) не меняется.

### ✨ Новое
- Копирование диагностического отчёта в один тап.

## [0.0.2] - 2026-12-28
> Исправление Wireless ADB

### 🐛 Исправлено
- Обновлён Conscrypt.

[Unreleased]: https://github.com/vyto4ka/vyspot/compare/v0.0.3...HEAD
[0.0.3]: https://github.com/vyto4ka/vyspot/compare/v0.0.2...v0.0.3
"""


class MakeNotesTests(unittest.TestCase):
    def test_extract_changelog_section_exact_match(self) -> None:
        section = make_notes.extract_changelog_section(SAMPLE_CHANGELOG, "0.0.3")
        self.assertIsNotNone(section)
        assert section is not None
        self.assertIn("Удержание состояния ошибки старта", section)
        self.assertIn("Копирование диагностического отчёта", section)
        self.assertNotIn("Невышедшее изменение", section)
        self.assertNotIn("Обновлён Conscrypt", section)
        self.assertNotIn("[Unreleased]:", section)

    def test_extract_changelog_section_strips_v_prefix_and_stops_at_footer(self) -> None:
        section = make_notes.extract_changelog_section(SAMPLE_CHANGELOG, "v0.0.2")
        self.assertIsNotNone(section)
        assert section is not None
        self.assertIn("Обновлён Conscrypt", section)
        self.assertNotIn("[Unreleased]:", section)
        self.assertNotIn("[0.0.3]:", section)

    def test_extract_changelog_section_missing_and_fallback_notes(self) -> None:
        self.assertIsNone(
            make_notes.extract_changelog_section(SAMPLE_CHANGELOG, "9.9.9")
        )
        with tempfile.TemporaryDirectory() as tmp:
            dist = Path(tmp)
            (dist / "vyspot-9.9.9-arm64-v8a.apk").write_bytes(b"a" * 2048)
            title, body = make_notes.render_release_notes(
                tag="v9.9.9",
                repo="vyto4ka/vyspot",
                artifacts_dir=dist,
                changelog_text=SAMPLE_CHANGELOG,
            )
        self.assertEqual(title, "vyspot v9.9.9")
        self.assertIn("Сборка релиза `vyspot v9.9.9`", body)
        self.assertIn("vyspot-9.9.9-arm64-v8a.apk", body)

    def test_rewrite_relative_links_and_preserve_code_and_external(self) -> None:
        md = "\n".join(
            [
                "См. [документацию](docs/CONTRACTS.md#jni) и [README](./README.md).",
                "Картинка: ![иконка](docs/images/icon.png).",
                "Внешняя: [GitHub](https://github.com/vyto4ka/vyspot), [якорь](#top), [mail](mailto:test@example.com).",
                "В коде не трогать: `[fake](docs/LOCAL.md)`.",
                "```markdown",
                "[fenced](docs/FENCED.md)",
                "```",
            ]
        )
        rewritten = make_notes.rewrite_relative_links(
            md, repo="vyto4ka/vyspot", ref="v0.0.3"
        )
        self.assertIn(
            "[документацию](https://github.com/vyto4ka/vyspot/blob/v0.0.3/docs/CONTRACTS.md#jni)",
            rewritten,
        )
        self.assertIn(
            "[README](https://github.com/vyto4ka/vyspot/blob/v0.0.3/README.md)",
            rewritten,
        )
        self.assertIn(
            "![иконка](https://raw.githubusercontent.com/vyto4ka/vyspot/v0.0.3/docs/images/icon.png)",
            rewritten,
        )
        self.assertIn("[GitHub](https://github.com/vyto4ka/vyspot)", rewritten)
        self.assertIn("[якорь](#top)", rewritten)
        self.assertIn("[mail](mailto:test@example.com)", rewritten)
        self.assertIn("`[fake](docs/LOCAL.md)`", rewritten)
        self.assertIn("[fenced](docs/FENCED.md)", rewritten)

    def test_build_download_table_ordering_sizes_and_checksums(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist = Path(tmp)
            (dist / "vyspot-0.0.3-armeabi-v7a.apk").write_bytes(b"x" * (2 * 1024 * 1024))
            (dist / "vyspot-0.0.3-arm64-v8a.apk").write_bytes(b"y" * (3 * 1024 * 1024))
            (dist / "SHA256SUMS.txt").write_text("abc  vyspot-0.0.3-arm64-v8a.apk\n", encoding="utf-8")

            table, has_sums = make_notes.build_download_table(
                dist, repo="vyto4ka/vyspot", tag="v0.0.3"
            )

        self.assertTrue(has_sums)
        arm64_pos = table.index("vyspot-0.0.3-arm64-v8a.apk")
        arm32_pos = table.index("vyspot-0.0.3-armeabi-v7a.apk")
        self.assertLess(arm64_pos, arm32_pos)
        self.assertIn(
            "https://github.com/vyto4ka/vyspot/releases/download/v0.0.3/vyspot-0.0.3-arm64-v8a.apk",
            table,
        )
        self.assertIn("3.00 MB", table)
        self.assertIn("2.00 MB", table)
        self.assertNotIn("SHA256SUMS.txt", table)

    def test_render_release_notes_full_and_github_output(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist = Path(tmp) / "dist"
            dist.mkdir()
            (dist / "vyspot-0.0.3-arm64-v8a.apk").write_bytes(b"1" * 1024 * 1024)
            (dist / "SHA256SUMS.txt").write_text("deadbeef  vyspot-0.0.3-arm64-v8a.apk\n", encoding="utf-8")
            gh_out = Path(tmp) / "gh_output.txt"

            title, body = make_notes.render_release_notes(
                tag="v0.0.3",
                repo="vyto4ka/vyspot",
                artifacts_dir=dist,
                changelog_text=SAMPLE_CHANGELOG,
                signed_mode="release",
                prev_tag="v0.0.2",
            )
            make_notes.write_github_output(str(gh_out), {"name": title})
            written_output = gh_out.read_text(encoding="utf-8")

        self.assertEqual(title, "vyspot v0.0.3")
        self.assertEqual(written_output.strip(), "name=vyspot v0.0.3")
        self.assertIn("релизный ключ (keystore)", body)
        self.assertIn(
            "https://github.com/vyto4ka/vyspot/blob/v0.0.3/docs/CONTRACTS.md#errors",
            body,
        )
        self.assertIn(
            "https://github.com/vyto4ka/vyspot/releases/download/v0.0.3/SHA256SUMS.txt",
            body,
        )
        self.assertIn(
            "https://github.com/vyto4ka/vyspot/compare/v0.0.2...v0.0.3",
            body,
        )

    def test_render_nightly_notes_with_commits(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist = Path(tmp)
            (dist / "vyspot-nightly-arm64-v8a.apk").write_bytes(b"z" * 1500000)
            (dist / "SHA256SUMS.txt").write_text("0000  vyspot-nightly-arm64-v8a.apk\n", encoding="utf-8")

            title, body = make_notes.render_nightly_notes(
                repo="vyto4ka/vyspot",
                artifacts_dir=dist,
                commit_sha="abcdef1234567890",
                commits=[
                    "- `abcdef1` Улучшен выбор интерфейса (2026-12-28)",
                    "- `1234567` Оптимизация APK (2026-12-28)",
                ],
                last_stable_tag="v0.0.3",
                built_at=datetime(2026, 12, 28, 22, 15, tzinfo=timezone.utc),
            )

        self.assertEqual(title, "vyspot Nightly (abcdef1)")
        self.assertIn("Тестовая rolling-сборка (`nightly`)", body)
        self.assertIn("2026-12-28 22:15 UTC", body)
        self.assertIn(
            "https://github.com/vyto4ka/vyspot/commit/abcdef1234567890", body
        )
        self.assertIn(
            "https://github.com/vyto4ka/vyspot/releases/download/nightly/vyspot-nightly-arm64-v8a.apk",
            body,
        )
        self.assertIn("### Изменения с `v0.0.3`", body)
        self.assertIn("Улучшен выбор интерфейса", body)
        self.assertIn(
            "https://github.com/vyto4ka/vyspot/compare/v0.0.3...abcdef1", body
        )

    def test_render_nightly_notes_without_new_commits(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            dist = Path(tmp)
            (dist / "vyspot-nightly-arm64-v8a.apk").write_bytes(b"z" * 1024)
            title, body = make_notes.render_nightly_notes(
                repo="vyto4ka/vyspot",
                artifacts_dir=dist,
                commit_sha="b7216a6deadbeef",
                commits=[],
                last_stable_tag="v0.0.3",
            )
        self.assertEqual(title, "vyspot Nightly (b7216a6)")
        self.assertIn("Новых коммитов после `v0.0.3` нет", body)

    def test_repo_changelog_and_fastlane_match_pubspec(self) -> None:
        pubspec = (REPO_ROOT / "pubspec.yaml").read_text(encoding="utf-8")
        match = re.search(
            r"^version:\s*([0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)?)\+([0-9]+)",
            pubspec,
            re.MULTILINE,
        )
        self.assertIsNotNone(match, "pubspec.yaml must contain version: X.Y.Z+N")
        assert match is not None
        version, build_num = match.group(1), match.group(2)

        changelog_path = REPO_ROOT / "CHANGELOG.md"
        self.assertTrue(changelog_path.is_file(), "CHANGELOG.md must exist")
        section = make_notes.extract_changelog_section(
            changelog_path.read_text(encoding="utf-8"), version
        )
        self.assertIsNotNone(
            section, f"CHANGELOG.md must contain section ## [{version}]"
        )

        for locale in ("ru-RU", "en-US"):
            base = REPO_ROOT / "fastlane" / "metadata" / "android" / locale
            short_desc = (base / "short_description.txt").read_text(encoding="utf-8").strip()
            self.assertLessEqual(
                len(short_desc),
                80,
                f"{locale}/short_description.txt exceeds 80 chars ({len(short_desc)})",
            )
            cl_file = base / "changelogs" / f"{build_num}.txt"
            self.assertTrue(cl_file.is_file(), f"Missing {cl_file}")
            cl_text = cl_file.read_text(encoding="utf-8").strip()
            self.assertGreater(len(cl_text), 0)
            self.assertLessEqual(
                len(cl_text),
                500,
                f"{cl_file} exceeds 500 chars ({len(cl_text)})",
            )

    def test_prepare_release_script_end_to_end(self) -> None:
        import shutil
        import subprocess

        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            rel_dir = root / "tool" / "release"
            rel_dir.mkdir(parents=True)
            shutil.copy2(RELEASE_DIR / "prepare_release.sh", rel_dir / "prepare_release.sh")
            shutil.copy2(RELEASE_DIR / "make_notes.py", rel_dir / "make_notes.py")
            (root / "pubspec.yaml").write_text(
                "name: vyspot\nversion: 0.0.3+3\n", encoding="utf-8"
            )
            (root / "CHANGELOG.md").write_text(
                SAMPLE_CHANGELOG, encoding="utf-8"
            )
            subprocess.run(["git", "init", "-q"], cwd=root, check=True)

            proc = subprocess.run(
                ["bash", str(rel_dir / "prepare_release.sh"), "0.0.4"],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(proc.returncode, 0, proc.stderr)
            self.assertIn("version: 0.0.4+4", (root / "pubspec.yaml").read_text(encoding="utf-8"))

            updated_cl = (root / "CHANGELOG.md").read_text(encoding="utf-8")
            section = make_notes.extract_changelog_section(updated_cl, "0.0.4")
            self.assertIsNotNone(section)
            assert section is not None
            self.assertIn("Невышедшее изменение", section)
            self.assertIn(
                "[Unreleased]: https://github.com/vyto4ka/vyspot/compare/v0.0.4...HEAD",
                updated_cl,
            )
            self.assertIn(
                "[0.0.4]: https://github.com/vyto4ka/vyspot/compare/v0.0.3...v0.0.4",
                updated_cl,
            )

            for locale in ("ru-RU", "en-US"):
                cl_file = (
                    root
                    / "fastlane"
                    / "metadata"
                    / "android"
                    / locale
                    / "changelogs"
                    / "4.txt"
                )
                self.assertTrue(cl_file.is_file(), f"Missing {cl_file}")
                text = cl_file.read_text(encoding="utf-8").strip()
                self.assertIn("Невышедшее изменение", text)
                self.assertLessEqual(len(text), 500)


if __name__ == "__main__":
    unittest.main()
