#!/usr/bin/env python3
"""Generate GitHub Release notes for stable releases and rolling nightly builds."""

from __future__ import annotations

import argparse
from datetime import datetime, timezone
import os
from pathlib import Path
import re
import subprocess
import sys

DEFAULT_REPO = "vyto4ka/vyspot"
SEMVER_TAG_RE = re.compile(r"^v\d+\.\d+\.\d+(?:-[0-9A-Za-z.-]+)?$")
LINK_RE = re.compile(r"(!?)\[([^\]]*)\]\(([^)\s]+)(\s+\"[^\"]*\")?\)")
INLINE_CODE_RE = re.compile(r"(`+[^`]*`+)")
FOOTER_REF_RE = re.compile(r"^\[[^\]]+\]:\s+\S+")


def format_size(size_bytes: int) -> str:
    """Format byte size into human-readable string."""
    if size_bytes < 1024:
        return f"{size_bytes} B"
    value = float(size_bytes)
    for unit in ("KB", "MB", "GB"):
        value /= 1024.0
        if value < 1024.0 or unit == "GB":
            return f"{value:.2f} {unit}" if unit != "KB" else f"{value:.1f} {unit}"
    return f"{size_bytes} B"


def extract_changelog_section(changelog_text: str, version: str) -> str | None:
    """Extract the markdown body of section `## [X.Y.Z]` from CHANGELOG.md."""
    clean_ver = version.lstrip("v")
    header_re = re.compile(
        rf"^##\s+\[{re.escape(clean_ver)}\](?:\s*-\s*.*)?\s*$"
    )
    lines = changelog_text.splitlines()
    start_idx: int | None = None
    for idx, line in enumerate(lines):
        if header_re.match(line):
            start_idx = idx + 1
            break

    if start_idx is None:
        return None

    collected: list[str] = []
    for line in lines[start_idx:]:
        if line.startswith("## "):
            break
        if FOOTER_REF_RE.match(line):
            break
        collected.append(line)

    body = "\n".join(collected).strip()
    return body or None


def _rewrite_line_links(line: str, repo: str, ref: str) -> str:
    parts = INLINE_CODE_RE.split(line)

    def _replace(match: re.Match[str]) -> str:
        bang, label, target, title = match.groups()
        if (
            target.startswith(("http://", "https://", "mailto:", "#", "//"))
            or "://" in target
        ):
            return match.group(0)
        clean_target = target.lstrip("./")
        if not clean_target:
            return match.group(0)
        if bang == "!":
            url = f"https://raw.githubusercontent.com/{repo}/{ref}/{clean_target}"
        else:
            url = f"https://github.com/{repo}/blob/{ref}/{clean_target}"
        title_part = title or ""
        return f"{bang}[{label}]({url}{title_part})"

    for idx in range(0, len(parts), 2):
        parts[idx] = LINK_RE.sub(_replace, parts[idx])
    return "".join(parts)


def rewrite_relative_links(markdown: str, repo: str, ref: str) -> str:
    """Rewrite relative markdown links/images to absolute GitHub URLs."""
    in_fence = False
    out_lines: list[str] = []
    for line in markdown.splitlines():
        stripped = line.lstrip()
        if stripped.startswith("```") or stripped.startswith("~~~"):
            in_fence = not in_fence
            out_lines.append(line)
            continue
        if in_fence:
            out_lines.append(line)
        else:
            out_lines.append(_rewrite_line_links(line, repo, ref))
    return "\n".join(out_lines)


def describe_artifact(filename: str) -> str:
    """Return human-readable Russian description for an artifact filename."""
    lower = filename.lower()
    if "arm64-v8a" in lower and lower.endswith(".apk"):
        return "Android 64-bit (`arm64-v8a`, рекомендуется)"
    if "armeabi-v7a" in lower and lower.endswith(".apk"):
        return "Android 32-bit (`armeabi-v7a`, старые и бюджетные устройства)"
    if lower.endswith(".apk"):
        return "Android APK"
    return "Файл релиза"


def _artifact_sort_key(path: Path) -> tuple[int, str]:
    name = path.name.lower()
    if "arm64-v8a" in name and name.endswith(".apk"):
        return (0, name)
    if "armeabi-v7a" in name and name.endswith(".apk"):
        return (1, name)
    if name.endswith(".apk"):
        return (2, name)
    return (3, name)


def build_download_table(
    artifacts_dir: Path, repo: str, tag: str
) -> tuple[str, bool]:
    """Build markdown download table for release artifacts."""
    if not artifacts_dir.is_dir():
        return "_Файлы сборки не найдены._", False

    files = [p for p in artifacts_dir.iterdir() if p.is_file()]
    has_checksums = any(p.name == "SHA256SUMS.txt" for p in files)
    download_files = sorted(
        (p for p in files if p.name != "SHA256SUMS.txt"),
        key=_artifact_sort_key,
    )

    if not download_files:
        return "_APK-файлы не найдены._", has_checksums

    rows = [
        "| Файл | Назначение | Размер |",
        "| --- | --- | ---: |",
    ]
    base_url = f"https://github.com/{repo}/releases/download/{tag}"
    for item in download_files:
        url = f"{base_url}/{item.name}"
        size_str = format_size(item.stat().st_size)
        desc = describe_artifact(item.name)
        rows.append(f"| [`{item.name}`]({url}) | {desc} | {size_str} |")

    return "\n".join(rows), has_checksums


def _run_git(args: list[str], cwd: Path | None = None) -> str | None:
    try:
        proc = subprocess.run(
            ["git", *args],
            cwd=str(cwd) if cwd else None,
            capture_output=True,
            text=True,
            check=True,
        )
    except (OSError, subprocess.CalledProcessError):
        return None
    return proc.stdout.strip()


def list_version_tags(cwd: Path | None = None) -> list[str]:
    """Return `vX.Y.Z*` tags sorted from newest to oldest."""
    out = _run_git(["tag", "--list", "v*", "--sort=-v:refname"], cwd=cwd)
    if not out:
        return []
    return [t for t in out.splitlines() if SEMVER_TAG_RE.match(t)]


def find_previous_version_tag(
    current_tag: str, cwd: Path | None = None
) -> str | None:
    """Find the most recent `v*` tag strictly before `current_tag`."""
    tags = list_version_tags(cwd=cwd)
    if current_tag in tags:
        idx = tags.index(current_tag)
        if idx + 1 < len(tags):
            return tags[idx + 1]
        return None
    return tags[0] if tags else None


def find_latest_version_tag(cwd: Path | None = None) -> str | None:
    """Find the latest `v*` tag in git history."""
    tags = list_version_tags(cwd=cwd)
    return tags[0] if tags else None


def get_commits_since(
    base_ref: str | None,
    head_ref: str = "HEAD",
    limit: int = 40,
    cwd: Path | None = None,
) -> list[str]:
    """Return formatted commit bullet lines since `base_ref` up to `head_ref`."""
    rev_range = f"{base_ref}..{head_ref}" if base_ref else head_ref
    args = [
        "log",
        rev_range,
        "--no-merges",
        f"-n{limit}",
        "--date=short",
        "--pretty=format:%h\t%s\t%ad",
    ]
    out = _run_git(args, cwd=cwd)
    if not out:
        return []
    commits: list[str] = []
    for line in out.splitlines():
        parts = line.split("\t", 2)
        if len(parts) == 3:
            sha, subject, date_str = parts
            commits.append(f"- `{sha}` {subject} ({date_str})")
    return commits


def signing_note(signed_mode: str) -> str:
    """Return Russian explanation of APK signing mode."""
    if signed_mode == "release":
        return "Подпись APK: релизный ключ (keystore)."
    return (
        "Подпись APK: временная подпись стандартным debug-ключом Android SDK "
        "(без релизного keystore; при переходе на релизную подпись потребуется переустановка)."
    )


def render_release_notes(
    *,
    tag: str,
    repo: str,
    artifacts_dir: Path,
    changelog_text: str | None,
    signed_mode: str = "debug-fallback",
    prev_tag: str | None = None,
) -> tuple[str, str]:
    """Render title and markdown body for a versioned release."""
    version = tag.lstrip("v")
    title = f"vyspot {tag}"
    section = (
        extract_changelog_section(changelog_text, version)
        if changelog_text
        else None
    )

    parts: list[str] = [f"## vyspot {tag}"]
    if section:
        parts.append(rewrite_relative_links(section, repo=repo, ref=tag))
    else:
        parts.append(
            f"Сборка релиза `vyspot {tag}`. Подробности изменений доступны в истории коммитов репозитория."
        )

    table, has_checksums = build_download_table(artifacts_dir, repo=repo, tag=tag)
    parts.append("### Скачать\n\n" + table)
    if has_checksums:
        sums_url = f"https://github.com/{repo}/releases/download/{tag}/SHA256SUMS.txt"
        parts.append(f"Контрольные суммы: [`SHA256SUMS.txt`]({sums_url})")

    notes_block = "\n".join(
        [
            "### Примечания",
            f"- {signing_note(signed_mode)}",
            "- Требует Android 8.0+ (прозрачный безрутовый режим `TestNetwork` — Android 13–17, а также Android 11–12L при наличии `setPreferTestNetworks`).",
            "- Поддерживает внешний `Shizuku` (`Shizuku-API`), встроенный `Wireless ADB` (однократный ввод 6-значного PIN в шторке без `BIND_ACCESSIBILITY_SERVICE`), `Root` и резервный `Local Proxy Fallback`.",
        ]
    )
    parts.append(notes_block)

    if prev_tag and prev_tag != tag:
        compare_url = f"https://github.com/{repo}/compare/{prev_tag}...{tag}"
        parts.append(f"**Полный список изменений:** [`{prev_tag}...{tag}`]({compare_url})")

    return title, "\n\n".join(parts) + "\n"


def render_nightly_notes(
    *,
    repo: str,
    artifacts_dir: Path,
    commit_sha: str,
    commits: list[str],
    last_stable_tag: str | None = None,
    signed_mode: str = "debug-fallback",
    built_at: datetime | None = None,
) -> tuple[str, str]:
    """Render title and markdown body for the rolling nightly pre-release."""
    short_sha = commit_sha[:7] if commit_sha else "unknown"
    timestamp = (built_at or datetime.now(timezone.utc)).strftime("%Y-%m-%d %H:%M UTC")
    title = f"vyspot Nightly ({short_sha})"

    commit_link = (
        f"[`{short_sha}`](https://github.com/{repo}/commit/{commit_sha})"
        if commit_sha and commit_sha != "unknown"
        else f"`{short_sha}`"
    )

    warning = (
        "> **Тестовая rolling-сборка (`nightly`)** — автоматически пересобирается и "
        "перезаписывается на каждый коммит в ветку `main`. Возможны регрессии; "
        f"для повседневного использования выбирайте [стабильные релизы](https://github.com/{repo}/releases/latest)."
    )

    meta_line = f"**Коммит:** {commit_link} · **Собрано:** {timestamp}"
    table, has_checksums = build_download_table(
        artifacts_dir, repo=repo, tag="nightly"
    )

    parts: list[str] = [
        f"## vyspot Nightly (`{short_sha}`)",
        warning,
        meta_line,
        "### Скачать\n\n" + table,
    ]
    if has_checksums:
        sums_url = f"https://github.com/{repo}/releases/download/nightly/SHA256SUMS.txt"
        parts.append(f"Контрольные суммы: [`SHA256SUMS.txt`]({sums_url})")

    if last_stable_tag:
        changes_header = f"### Изменения с `{last_stable_tag}`"
        if commits:
            changes_body = "\n".join(commits)
        else:
            changes_body = f"_Новых коммитов после `{last_stable_tag}` нет._"
        parts.append(f"{changes_header}\n\n{changes_body}")
        if commit_sha and commit_sha != "unknown":
            compare_url = (
                f"https://github.com/{repo}/compare/{last_stable_tag}...{short_sha}"
            )
            parts.append(
                f"**Сравнение с последним релизом:** [`{last_stable_tag}...{short_sha}`]({compare_url})"
            )
    else:
        changes_body = "\n".join(commits) if commits else "_История коммитов недоступна._"
        parts.append(f"### Последние коммиты\n\n{changes_body}")

    parts.append(f"### Примечания\n- {signing_note(signed_mode)}")

    return title, "\n\n".join(parts) + "\n"


def write_github_output(output_path: str | None, pairs: dict[str, str]) -> None:
    """Append key=value pairs to GITHUB_OUTPUT if provided."""
    if not output_path:
        return
    with Path(output_path).open("a", encoding="utf-8") as fh:
        for key, value in pairs.items():
            clean_val = value.replace("\r", " ").replace("\n", " ")
            fh.write(f"{key}={clean_val}\n")


def _detect_pubspec_tag(repo_root: Path) -> str | None:
    pubspec = repo_root / "pubspec.yaml"
    if not pubspec.is_file():
        return None
    for line in pubspec.read_text(encoding="utf-8").splitlines():
        match = re.match(
            r"^version:\s*([0-9]+\.[0-9]+\.[0-9]+(?:-[0-9A-Za-z.-]+)?)", line
        )
        if match:
            return f"v{match.group(1)}"
    return None


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(
        description="Generate GitHub Release notes for vyspot."
    )
    parser.add_argument(
        "artifacts_dir",
        type=Path,
        help="Directory containing built APK files and SHA256SUMS.txt.",
    )
    parser.add_argument(
        "--nightly",
        action="store_true",
        help="Generate rolling nightly pre-release notes instead of versioned release notes.",
    )
    parser.add_argument(
        "--tag",
        default=os.environ.get("TAG") or os.environ.get("GITHUB_REF_NAME") or "",
        help="Release tag (e.g. v0.0.4). Defaults to TAG/GITHUB_REF_NAME or pubspec.yaml.",
    )
    parser.add_argument(
        "--repo",
        default=os.environ.get("GITHUB_REPOSITORY") or DEFAULT_REPO,
        help="GitHub repository in owner/name format.",
    )
    parser.add_argument(
        "--changelog",
        type=Path,
        default=Path("CHANGELOG.md"),
        help="Path to CHANGELOG.md.",
    )
    parser.add_argument(
        "--signed-mode",
        default=os.environ.get("SIGNED_MODE")
        or os.environ.get("signed_mode")
        or "debug-fallback",
        choices=("release", "debug-fallback"),
        help="APK signing mode.",
    )
    parser.add_argument(
        "--commit-sha",
        default=os.environ.get("GITHUB_SHA") or "",
        help="Commit SHA for nightly notes.",
    )
    parser.add_argument(
        "--prev-tag",
        default="",
        help="Override previous version tag for compare link / commit log.",
    )
    parser.add_argument(
        "--github-output",
        default=os.environ.get("GITHUB_OUTPUT") or "",
        help="Path to GITHUB_OUTPUT file.",
    )

    args = parser.parse_args(argv)

    if args.nightly:
        commit_sha = args.commit_sha or (_run_git(["rev-parse", "HEAD"]) or "unknown")
        last_tag = args.prev_tag or find_latest_version_tag()
        commits = get_commits_since(last_tag, head_ref=commit_sha if commit_sha != "unknown" else "HEAD")
        title, body = render_nightly_notes(
            repo=args.repo,
            artifacts_dir=args.artifacts_dir,
            commit_sha=commit_sha,
            commits=commits,
            last_stable_tag=last_tag,
            signed_mode=args.signed_mode,
        )
    else:
        tag = args.tag or _detect_pubspec_tag(Path.cwd())
        if not tag:
            print(
                "ERROR: Unable to determine release tag. Pass --tag or set TAG.",
                file=sys.stderr,
            )
            return 1
        changelog_text = (
            args.changelog.read_text(encoding="utf-8")
            if args.changelog.is_file()
            else None
        )
        prev_tag = args.prev_tag or find_previous_version_tag(tag)
        title, body = render_release_notes(
            tag=tag,
            repo=args.repo,
            artifacts_dir=args.artifacts_dir,
            changelog_text=changelog_text,
            signed_mode=args.signed_mode,
            prev_tag=prev_tag,
        )

    write_github_output(args.github_output or None, {"name": title})
    sys.stdout.write(body)
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
