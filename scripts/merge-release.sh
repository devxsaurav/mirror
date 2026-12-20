#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
RELEASE_SCRIPT="${ROOT_DIR}/scripts/release.sh"
cd "$ROOT_DIR"

usage() {
  cat <<'EOF'
Usage:
  ./scripts/merge-release.sh <branch> <scope> <version>

Arguments:
  branch   Local branch to merge into main (must exist locally and not be main).
  scope    Release scope passed to scripts/release.sh: desktop|android|tv|ios|all
  version  Bump or version passed to scripts/release.sh: patch|minor|major|X.Y.Z

Steps:
  1. Require a clean working tree (including untracked files).
  2. Fetch origin/main and tags from origin.
  3. Refuse if local main is ahead of or diverged from origin/main.
  4. Check out main, fast-forward if behind, and merge <branch> into main.
  5. Run ./scripts/release.sh <scope> <version>.
  6. Atomically push only refs/heads/main and the newly created release tag.
EOF
}

if [ $# -eq 1 ] && { [ "$1" = "-h" ] || [ "$1" = "--help" ]; }; then
  usage
  exit 0
fi

if [ $# -ne 3 ]; then
  usage >&2
  exit 1
fi

BRANCH="$1"
SCOPE="$2"
VERSION="$3"

if [ -z "$BRANCH" ] || [ "$BRANCH" = "main" ]; then
  echo "Invalid branch '${BRANCH}'. Provide a local branch other than 'main'." >&2
  exit 1
fi

case "$SCOPE" in
  desktop|android|tv|ios|all) ;;
  *)
    echo "Invalid scope '${SCOPE}'. Expected desktop, android, tv, ios, or all." >&2
    exit 1
    ;;
esac

if [[ ! "$VERSION" =~ ^(patch|minor|major|[vV]?[0-9]+\.[0-9]+\.[0-9]+(-[0-9A-Za-z.-]+)?)$ ]]; then
  echo "Invalid version '${VERSION}'. Expected patch, minor, major, or X.Y.Z." >&2
  exit 1
fi

if [ ! -x "$RELEASE_SCRIPT" ]; then
  echo "Missing executable release script: ${RELEASE_SCRIPT}" >&2
  exit 1
fi

if ! git show-ref --verify --quiet "refs/heads/${BRANCH}"; then
  echo "Local branch '${BRANCH}' does not exist." >&2
  exit 1
fi

if ! git show-ref --verify --quiet "refs/heads/main"; then
  echo "Local branch 'main' does not exist." >&2
  exit 1
fi

if [ -n "$(git status --porcelain)" ]; then
  echo "Working tree is not clean. Commit, stash, or remove changes before continuing." >&2
  exit 1
fi

git fetch --tags origin "+refs/heads/main:refs/remotes/origin/main"

if ! git show-ref --verify --quiet "refs/remotes/origin/main"; then
  echo "Remote ref 'refs/remotes/origin/main' does not exist after fetch." >&2
  exit 1
fi

read -r AHEAD BEHIND < <(git rev-list --left-right --count "refs/heads/main...refs/remotes/origin/main")

if [ "$AHEAD" -gt 0 ] && [ "$BEHIND" -gt 0 ]; then
  echo "Local 'main' has diverged from 'origin/main' (${AHEAD} ahead, ${BEHIND} behind). Refusing to continue." >&2
  exit 1
fi

if [ "$AHEAD" -gt 0 ]; then
  echo "Local 'main' is ahead of 'origin/main' by ${AHEAD} commit(s). Refusing to continue." >&2
  exit 1
fi

git checkout main

if [ "$BEHIND" -gt 0 ]; then
  git merge --ff-only "refs/remotes/origin/main"
fi

git merge --no-edit "refs/heads/$BRANCH"

"$RELEASE_SCRIPT" "$SCOPE" "$VERSION" --push
