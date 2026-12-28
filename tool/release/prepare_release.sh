#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: bash tool/release/prepare_release.sh <version>

Prepares a versioned release in the working tree:
  1. Validates semantic version format (e.g. 0.0.4 or 0.0.4-rc.1, without leading 'v').
  2. Increments buildNumber (+N) and updates version: in pubspec.yaml.
  3. Moves entries from ## [Unreleased] into ## [<version>] - YYYY-MM-DD in CHANGELOG.md
     (or creates a template section if [Unreleased] is empty).
  4. Generates fastlane/metadata/android/{ru-RU,en-US}/changelogs/<buildNumber>.txt
     enforcing the 500-character store limit.
EOF
}

if [[ "${1:-}" == "-h" || "${1:-}" == "--help" ]]; then
  usage
  exit 0
fi

if [[ "$#" -ne 1 ]]; then
  usage >&2
  exit 2
fi

NEW_VERSION="$1"
if [[ ! "${NEW_VERSION}" =~ ^[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?$ ]]; then
  echo "ERROR: Invalid version '${NEW_VERSION}'. Expected X.Y.Z or X.Y.Z-rc.1 (without leading 'v')." >&2
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
PUBSPEC_FILE="${REPO_ROOT}/pubspec.yaml"
CHANGELOG_FILE="${REPO_ROOT}/CHANGELOG.md"

if [[ ! -f "${PUBSPEC_FILE}" ]]; then
  echo "ERROR: pubspec.yaml not found at ${PUBSPEC_FILE}" >&2
  exit 1
fi
if [[ ! -f "${CHANGELOG_FILE}" ]]; then
  echo "ERROR: CHANGELOG.md not found at ${CHANGELOG_FILE}" >&2
  exit 1
fi

if git -C "${REPO_ROOT}" rev-parse -q --verify "refs/tags/v${NEW_VERSION}" >/dev/null 2>&1; then
  echo "ERROR: Git tag v${NEW_VERSION} already exists." >&2
  exit 1
fi

PUBSPEC_LINE="$(sed -nE 's/^version:[[:space:]]*([0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?)\+([0-9]+)[[:space:]]*$/\1 \3/p' "${PUBSPEC_FILE}" | head -n 1)"
if [[ -z "${PUBSPEC_LINE}" ]]; then
  echo "ERROR: Could not parse 'version: X.Y.Z+N' from ${PUBSPEC_FILE}" >&2
  exit 1
fi
read -r CURRENT_VERSION CURRENT_BUILD <<< "${PUBSPEC_LINE}"

if [[ "${NEW_VERSION}" == "${CURRENT_VERSION}" ]]; then
  echo "ERROR: pubspec.yaml is already at version ${NEW_VERSION}+${CURRENT_BUILD}." >&2
  exit 1
fi

NEW_BUILD=$((CURRENT_BUILD + 1))
TODAY="$(date -u +%Y-%m-%d)"

python3 - "${PUBSPEC_FILE}" "${CHANGELOG_FILE}" "${REPO_ROOT}" "${CURRENT_VERSION}" "${NEW_VERSION}" "${NEW_BUILD}" "${TODAY}" <<'PY'
from pathlib import Path
import re
import sys

pubspec_path = Path(sys.argv[1])
changelog_path = Path(sys.argv[2])
repo_root = Path(sys.argv[3])
cur_ver = sys.argv[4]
new_ver = sys.argv[5]
new_build = sys.argv[6]
today = sys.argv[7]

changelog = changelog_path.read_text(encoding="utf-8")
if re.search(rf"^##\s+\[{re.escape(new_ver)}\]", changelog, re.MULTILINE):
    print(f"ERROR: CHANGELOG.md already contains section ## [{new_ver}].", file=sys.stderr)
    sys.exit(1)

unreleased_re = re.compile(r"^##\s+\[Unreleased\][ \t]*$", re.MULTILINE)
unreleased_match = unreleased_re.search(changelog)
if not unreleased_match:
    print("ERROR: CHANGELOG.md is missing '## [Unreleased]' section.", file=sys.stderr)
    sys.exit(1)

after_unreleased = unreleased_match.end()
next_section_re = re.compile(r"^##\s+\[", re.MULTILINE)
next_match = next_section_re.search(changelog, after_unreleased)
next_pos = next_match.start() if next_match else len(changelog)

raw_unreleased = changelog[after_unreleased:next_pos]
cleaned_lines = [
    line for line in raw_unreleased.splitlines()
    if line.strip() and not re.match(r"^\s*<!--.*-->\s*$", line)
]

if cleaned_lines:
    section_body = "\n".join(cleaned_lines).strip()
    used_template = False
else:
    section_body = (
        "> TODO: краткое описание релиза\n\n"
        "### ✨ Новое\n"
        "- TODO: опишите новые возможности\n\n"
        "### 🐛 Исправлено\n"
        "- TODO: опишите исправления"
    )
    used_template = True

unreleased_placeholder = "\n\n<!-- Добавляйте сюда изменения для следующего релиза -->\n\n"
new_section = f"## [{new_ver}] - {today}\n{section_body}\n\n"

updated_changelog = (
    changelog[:after_unreleased]
    + unreleased_placeholder
    + new_section
    + changelog[next_pos:].lstrip("\n")
)

# Update footer compare links if present
updated_changelog = re.sub(
    r"^(\[Unreleased\]:\s*https://github\.com/[^/]+/[^/]+/compare/).+?(\.\.\.HEAD)[ \t]*$",
    rf"\1v{new_ver}\2",
    updated_changelog,
    flags=re.MULTILINE,
)
unreleased_link_re = re.compile(
    r"^(\[Unreleased\]:\s*(https://github\.com/[^/]+/[^/]+)/compare/[^\n]+)$",
    re.MULTILINE,
)
link_match = unreleased_link_re.search(updated_changelog)
if link_match and not re.search(rf"^\[{re.escape(new_ver)}\]:", updated_changelog, re.MULTILINE):
    repo_url = link_match.group(2)
    new_link = f"[{new_ver}]: {repo_url}/compare/v{cur_ver}...v{new_ver}"
    updated_changelog = (
        updated_changelog[:link_match.end()]
        + "\n"
        + new_link
        + updated_changelog[link_match.end():]
    )

# Update pubspec.yaml
pubspec = pubspec_path.read_text(encoding="utf-8")
updated_pubspec, count = re.subn(
    r"^(version:\s*)[^\s#]+(.*)$",
    rf"\g<1>{new_ver}+{new_build}\2",
    pubspec,
    count=1,
    flags=re.MULTILINE,
)
if count != 1:
    print("ERROR: Failed to update version line in pubspec.yaml.", file=sys.stderr)
    sys.exit(1)

pubspec_path.write_text(updated_pubspec, encoding="utf-8")
changelog_path.write_text(updated_changelog, encoding="utf-8")

def to_plain_store_notes(md: str, max_len: int = 500) -> tuple[str, bool]:
    plain_lines: list[str] = []
    for raw in md.splitlines():
        s = raw.strip()
        if not s or s.startswith("### "):
            continue
        if s.startswith("> "):
            s = s[2:].strip()
        s = re.sub(r"\*\*([^*]+)\*\*", r"\1", s)
        s = re.sub(r"`([^`]+)`", r"\1", s)
        s = re.sub(r"\[([^\]]+)\]\([^)]+\)", r"\1", s)
        plain_lines.append(s)
    text = "\n".join(plain_lines).strip()
    if not text:
        text = f"Обновление vyspot {new_ver}"
    if len(text) <= max_len:
        return text, False
    trimmed = text[: max_len - 1].rstrip()
    if "\n" in trimmed and len(trimmed.rsplit("\n", 1)[0]) >= 200:
        trimmed = trimmed.rsplit("\n", 1)[0].rstrip()
    return trimmed + "…", True

store_text, truncated = to_plain_store_notes(section_body, max_len=500)
for locale in ("ru-RU", "en-US"):
    cl_dir = repo_root / "fastlane" / "metadata" / "android" / locale / "changelogs"
    cl_dir.mkdir(parents=True, exist_ok=True)
    target = cl_dir / f"{new_build}.txt"
    if locale == "en-US" and used_template:
        content = f"vyspot {new_ver}\n- TODO: add English release notes\n"
    else:
        content = store_text + "\n"
    target.write_text(content, encoding="utf-8")

if used_template:
    print("NOTE: [Unreleased] was empty — inserted a TODO template into CHANGELOG.md.")
if truncated:
    print("WARNING: Fastlane changelog exceeded 500 chars and was trimmed cleanly.")
PY

echo ""
echo "Подготовлен релиз vyspot v${NEW_VERSION} (build ${NEW_BUILD}):"
echo "  - pubspec.yaml -> version: ${NEW_VERSION}+${NEW_BUILD}"
echo "  - CHANGELOG.md -> ## [${NEW_VERSION}] - ${TODAY}"
echo "  - fastlane/metadata/android/ru-RU/changelogs/${NEW_BUILD}.txt"
echo "  - fastlane/metadata/android/en-US/changelogs/${NEW_BUILD}.txt"
echo ""
echo "Следующие шаги:"
echo "  1. Проверь и дополни CHANGELOG.md и fastlane-ченджлоги (особенно перевод en-US, лимит <= 500 символов)."
echo "  2. Закоммить подготовленные файлы в main и запушь:"
echo "       git add pubspec.yaml CHANGELOG.md fastlane/metadata/android/ru-RU/changelogs/${NEW_BUILD}.txt fastlane/metadata/android/en-US/changelogs/${NEW_BUILD}.txt"
echo "       git commit -m \"Подготовка релиза v${NEW_VERSION}\""
echo "       git push origin main"
echo "  3. Опубликуй релиз одной командой:"
echo "       bash tool/release/publish_release.sh"
