#!/usr/bin/env bash
set -euo pipefail

usage() {
  cat <<'EOF'
Usage: bash tool/release/publish_release.sh [options]

Verifies that the prepared release commit in `main` is ready and triggers
the versioned GitHub Release pipeline (`release.yml`).

Options:
  --dry-run      Run all preflight checks and print commands without modifying git/GitHub.
  --prerelease   Mark the release as pre-release (use with --dispatch for non-hyphen tags).
  --dispatch     Trigger release.yml via `gh workflow run` instead of pushing a git tag.
  --push-main    Push local `main` to `origin/main` first if local HEAD is ahead.
  -h, --help     Show this help message.
EOF
}

DRY_RUN=0
PRERELEASE=0
DISPATCH=0
PUSH_MAIN=0

while [[ "$#" -gt 0 ]]; do
  case "$1" in
    --dry-run)
      DRY_RUN=1
      ;;
    --prerelease)
      PRERELEASE=1
      ;;
    --dispatch)
      DISPATCH=1
      ;;
    --push-main)
      PUSH_MAIN=1
      ;;
    -h|--help)
      usage
      exit 0
      ;;
    *)
      echo "ERROR: Unknown option: $1" >&2
      usage >&2
      exit 2
      ;;
  esac
  shift
done

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
PUBSPEC_FILE="${REPO_ROOT}/pubspec.yaml"
CHANGELOG_FILE="${REPO_ROOT}/CHANGELOG.md"

FAILURES=0

ok() {
  printf '[OK]   %s\n' "$1"
}

warn() {
  printf '[WARN] %s\n' "$1"
}

fail() {
  printf '[FAIL] %s\n' "$1" >&2
  FAILURES=$((FAILURES + 1))
}

# 1. Clean working tree
DIRTY_FILES="$(git -C "${REPO_ROOT}" status --porcelain)"
if [[ -z "${DIRTY_FILES}" ]]; then
  ok "Рабочее дерево чистое."
else
  fail "Рабочее дерево содержит незакоммиченные изменения:"
  printf '%s\n' "${DIRTY_FILES}" | sed 's/^/       /' >&2
fi

# 2. Branch must be main
CURRENT_BRANCH="$(git -C "${REPO_ROOT}" symbolic-ref --short HEAD 2>/dev/null || true)"
if [[ "${CURRENT_BRANCH}" == "main" ]]; then
  ok "Текущая ветка: main."
else
  fail "Ожидается ветка main, текущая: '${CURRENT_BRANCH:-detached HEAD}'."
fi

# 3. Parse version and buildNumber from pubspec.yaml
VERSION=""
BUILD_NUM=""
TAG=""
PUBSPEC_LINE="$(sed -nE 's/^version:[[:space:]]*([0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?)\+([0-9]+)[[:space:]]*$/\1 \3/p' "${PUBSPEC_FILE}" | head -n 1)"
if [[ -n "${PUBSPEC_LINE}" ]]; then
  read -r VERSION BUILD_NUM <<< "${PUBSPEC_LINE}"
  TAG="v${VERSION}"
  ok "Версия в pubspec.yaml: ${VERSION}+${BUILD_NUM} (тег ${TAG})."
else
  fail "Не удалось распарсить 'version: X.Y.Z+N' из pubspec.yaml."
fi

# 4. Sync check with origin/main
LOCAL_HEAD="$(git -C "${REPO_ROOT}" rev-parse HEAD)"
ORIGIN_MAIN="$(git -C "${REPO_ROOT}" rev-parse origin/main 2>/dev/null || true)"
if [[ -z "${ORIGIN_MAIN}" ]]; then
  fail "Ветка origin/main не найдена в локальном репозитории."
elif [[ "${LOCAL_HEAD}" == "${ORIGIN_MAIN}" ]]; then
  ok "HEAD (${LOCAL_HEAD:0:7}) совпадает с origin/main."
else
  AHEAD_COUNT="$(git -C "${REPO_ROOT}" rev-list --count origin/main..HEAD 2>/dev/null || echo 0)"
  BEHIND_COUNT="$(git -C "${REPO_ROOT}" rev-list --count HEAD..origin/main 2>/dev/null || echo 0)"
  if [[ "${BEHIND_COUNT}" -eq 0 && "${AHEAD_COUNT}" -gt 0 && "${PUSH_MAIN}" -eq 1 ]]; then
    if [[ "${DRY_RUN}" -eq 1 ]]; then
      ok "HEAD опережает origin/main на ${AHEAD_COUNT} коммит(ов); с --push-main будет выполнен 'git push origin main'."
    else
      echo "Отправка локальной ветки main в origin/main (--push-main)..."
      git -C "${REPO_ROOT}" push origin main
      ok "Ветка main синхронизирована с origin/main."
    fi
  elif [[ "${BEHIND_COUNT}" -eq 0 && "${AHEAD_COUNT}" -gt 0 ]]; then
    fail "Локальный main опережает origin/main на ${AHEAD_COUNT} коммит(ов). Выполни 'git push origin main' или передай --push-main."
  else
    fail "Локальный main расходится с origin/main (ahead=${AHEAD_COUNT}, behind=${BEHIND_COUNT}). Сначала синхронизируй ветку."
  fi
fi

# 5. Check CHANGELOG.md section for VERSION
if [[ -n "${VERSION}" ]]; then
  if [[ ! -f "${CHANGELOG_FILE}" ]]; then
    fail "Файл CHANGELOG.md не найден."
  else
    CL_CHECK="$(python3 - "${CHANGELOG_FILE}" "${VERSION}" <<'PY'
from pathlib import Path
import sys
sys.path.insert(0, str(Path(sys.argv[1]).resolve().parent / "tool" / "release"))
import make_notes

text = Path(sys.argv[1]).read_text(encoding="utf-8")
section = make_notes.extract_changelog_section(text, sys.argv[2])
if not section:
    print("MISSING")
elif "TODO:" in section:
    print("TODO")
else:
    print("OK")
PY
)"
    case "${CL_CHECK}" in
      OK)
        ok "Секция ## [${VERSION}] найдена и заполнена в CHANGELOG.md."
        ;;
      TODO)
        fail "Секция ## [${VERSION}] в CHANGELOG.md всё ещё содержит заглушки 'TODO:'."
        ;;
      *)
        fail "В CHANGELOG.md отсутствует заполненная секция ## [${VERSION}]."
        ;;
    esac
  fi
fi

# 6. Check fastlane changelogs for BUILD_NUM
if [[ -n "${BUILD_NUM}" ]]; then
  for locale in ru-RU en-US; do
    CL_PATH="${REPO_ROOT}/fastlane/metadata/android/${locale}/changelogs/${BUILD_NUM}.txt"
    if [[ ! -f "${CL_PATH}" ]]; then
      fail "Отсутствует файл fastlane/metadata/android/${locale}/changelogs/${BUILD_NUM}.txt."
      continue
    fi
    CHAR_COUNT="$(python3 -c 'import pathlib, sys; print(len(pathlib.Path(sys.argv[1]).read_text(encoding="utf-8").strip()))' "${CL_PATH}")"
    if [[ "${CHAR_COUNT}" -eq 0 ]]; then
      fail "Файл fastlane/metadata/android/${locale}/changelogs/${BUILD_NUM}.txt пуст."
    elif [[ "${CHAR_COUNT}" -gt 500 ]]; then
      fail "Файл fastlane/metadata/android/${locale}/changelogs/${BUILD_NUM}.txt превышает лимит 500 символов (${CHAR_COUNT})."
    elif grep -q "TODO:" "${CL_PATH}"; then
      fail "Файл fastlane/metadata/android/${locale}/changelogs/${BUILD_NUM}.txt содержит заглушку 'TODO:'."
    else
      ok "Fastlane changelog (${locale}/${BUILD_NUM}.txt): ${CHAR_COUNT}/500 символов."
    fi
  done
fi

# 7. Check tag does not already exist
if [[ -n "${TAG}" ]]; then
  if git -C "${REPO_ROOT}" rev-parse -q --verify "refs/tags/${TAG}" >/dev/null 2>&1; then
    fail "Тег ${TAG} уже существует локально. Для нового релиза сначала выполни 'bash tool/release/prepare_release.sh <next_version>'."
  else
    ok "Тег ${TAG} свободен локально."
  fi
fi

# 8. Check prerelease / dispatch compatibility
PRERELEASE_BOOL="false"
if [[ "${PRERELEASE}" -eq 1 || "${VERSION}" == *-* ]]; then
  PRERELEASE_BOOL="true"
fi

if [[ "${PRERELEASE}" -eq 1 && "${DISPATCH}" -eq 0 && "${VERSION}" != *-* ]]; then
  warn "Флаг --prerelease для тега без суффикса (-rc/-beta) требует --dispatch; переключаюсь в режим --dispatch."
  DISPATCH=1
fi

if [[ "${DISPATCH}" -eq 1 ]] && ! command -v gh >/dev/null 2>&1; then
  fail "Для режима --dispatch требуется установленный GitHub CLI (gh)."
fi

if [[ "${FAILURES}" -gt 0 ]]; then
  echo "" >&2
  echo "Проверка релиза не пройдена (ошибок: ${FAILURES}). Исправь замечания выше и повтори." >&2
  exit 1
fi

echo ""
if [[ "${DRY_RUN}" -eq 1 ]]; then
  echo "Все проверки пройдены (--dry-run). Будут выполнены команды:"
  if [[ "${DISPATCH}" -eq 1 ]]; then
    echo "  gh workflow run release.yml --ref main -f tag=${TAG} -f prerelease=${PRERELEASE_BOOL}"
  else
    echo "  git tag -a ${TAG} -m \"vyspot ${TAG}\""
    echo "  git push origin ${TAG}"
  fi
  exit 0
fi

if [[ "${DISPATCH}" -eq 1 ]]; then
  echo "Запуск GitHub Actions workflow release.yml для ${TAG} (prerelease=${PRERELEASE_BOOL})..."
  gh workflow run release.yml --ref main -f "tag=${TAG}" -f "prerelease=${PRERELEASE_BOOL}"
  echo "Готово! Статус сборки: gh run list --workflow=release.yml --limit 3"
else
  echo "Создание и отправка аннотированного тега ${TAG}..."
  git -C "${REPO_ROOT}" tag -a "${TAG}" -m "vyspot ${TAG}"
  git -C "${REPO_ROOT}" push origin "${TAG}"
  echo "Готово! Тег ${TAG} отправлен и запустил release.yml."
  echo "Проверить статус: gh run list --workflow=release.yml --limit 3"
fi
