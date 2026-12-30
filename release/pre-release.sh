#!/usr/bin/env bash

# Licensed to the Apache Software Foundation (ASF) under one or more
# contributor license agreements.  See the NOTICE file distributed with
# this work for additional information regarding copyright ownership.
# The ASF licenses this file to You under the Apache License, Version 2.0
# (the "License"); you may not use this file except in compliance with
# the License.  You may obtain a copy of the License at
#
#     http://www.apache.org/licenses/LICENSE-2.0
#
# Unless required by applicable law or agreed to in writing, software
# distributed under the License is distributed on an "AS IS" BASIS,
# WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
# See the License for the specific language governing permissions and
# limitations under the License.

set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/.." && pwd)"

# ─── Helpers ─────────────────────────────────────────────────────────────────
log()   { echo "===> $*"; }
error() { echo "ERROR: $*" >&2; exit 1; }

# Replaces a version in every pom.xml of this repository; git lists none of the submodule's.
replace_version() {
    git ls-files -- '*pom.xml' | while IFS= read -r pom; do
        sed -i.bak "s/$1/$2/g" "${pom}"
        rm "${pom}.bak"
    done
}

# ─── Pre-flight checks ──────────────────────────────────────────────────────
cd "${REPO_ROOT}"

CURRENT_BRANCH=$(git branch --show-current)
[[ "${CURRENT_BRANCH}" == "main" ]] || error "Must be on main branch (currently on '${CURRENT_BRANCH}')"

# Use config so untracked-file visibility also propagates to submodule checks.
WORKTREE_STATUS=$(git -c status.showUntrackedFiles=all status --porcelain --ignore-submodules=none)
if [[ -n "${WORKTREE_STATUS}" ]]; then
    printf 'Uncommitted changes (paths relative to repository root):\n%s\n' "${WORKTREE_STATUS}" >&2
    git submodule foreach --quiet --recursive '
        status=$(git -c status.showUntrackedFiles=all status --porcelain --ignore-submodules=none) || exit
        if [ -n "$status" ]; then
            printf "\nSubmodule %s (paths relative to this submodule):\n%s\n" "$displaypath" "$status"
        fi
    ' >&2
    error "Working tree is not clean. Commit, stash, or remove the paths listed above first."
fi

# ─── Read current version from root pom.xml ──────────────────────────────────
CURRENT_VERSION=$(sed -n 's/.*<version>\(.*\)<\/version>.*/\1/p' "${REPO_ROOT}/pom.xml" | head -1)
[[ -n "${CURRENT_VERSION}" ]] || error "Could not read version from pom.xml"
[[ "${CURRENT_VERSION}" == *-SNAPSHOT ]] || error "Current version '${CURRENT_VERSION}' is not a SNAPSHOT version"

log "Current version: ${CURRENT_VERSION}"

# ─── Step 1: Determine release version ───────────────────────────────────────
DEFAULT_RELEASE_VERSION="${CURRENT_VERSION%-SNAPSHOT}"

echo ""
read -r -p "Release version [${DEFAULT_RELEASE_VERSION}]: " RELEASE_VERSION
RELEASE_VERSION="${RELEASE_VERSION:-${DEFAULT_RELEASE_VERSION}}"
[[ "${RELEASE_VERSION}" != *-SNAPSHOT ]] || error "Release version must not contain -SNAPSHOT"

# ─── Step 2: Determine next development version ─────────────────────────────
# Default: bump patch version (0.2.0 -> 0.2.1-SNAPSHOT)
IFS='.' read -r MAJOR MINOR PATCH <<< "${RELEASE_VERSION}"
DEFAULT_NEXT_VERSION="${MAJOR}.${MINOR}.$((PATCH + 1))-SNAPSHOT"

echo ""
read -r -p "Next development version [${DEFAULT_NEXT_VERSION}]: " NEXT_VERSION
NEXT_VERSION="${NEXT_VERSION:-${DEFAULT_NEXT_VERSION}}"
[[ "${NEXT_VERSION}" == *-SNAPSHOT ]] || error "Next development version must end with -SNAPSHOT"

RELEASE_BRANCH="release/v${RELEASE_VERSION}"

# ─── Verify changes.md ──────────────────────────────────────────────────────
CHANGES_FILE="${REPO_ROOT}/changes/changes.md"
[[ -f "${CHANGES_FILE}" ]] || error "changes/changes.md not found"
if ! grep -q "^## ${RELEASE_VERSION}$" "${CHANGES_FILE}"; then
    error "changes/changes.md does not contain a '## ${RELEASE_VERSION}' section. Add release notes before releasing."
fi
SECTION_CONTENT=$(sed -n "/^## ${RELEASE_VERSION}$/,/^## /p" "${CHANGES_FILE}" | sed '1d;/^## /d' | grep -v '^$' | head -1)
[[ -n "${SECTION_CONTENT}" ]] \
    || error "changes/changes.md has a '## ${RELEASE_VERSION}' section but it is empty. Add release notes."
log "changes/changes.md: found release notes for ${RELEASE_VERSION}"

# ─── Confirm ─────────────────────────────────────────────────────────────────
echo ""
echo "Summary:"
echo "  Current version      : ${CURRENT_VERSION}"
echo "  Release version      : ${RELEASE_VERSION}"
echo "  Release branch       : ${RELEASE_BRANCH}"
echo "  Next dev version     : ${NEXT_VERSION}"
echo "  Tag                  : v${RELEASE_VERSION}"
echo ""
read -r -p "Proceed? [y/N] " confirm
[[ "${confirm}" =~ ^[Yy]$ ]] || { echo "Aborted."; exit 0; }

# ─── Step 3: Create release branch and bump to release version ───────────────
log "Creating release branch ${RELEASE_BRANCH}..."
git checkout -b "${RELEASE_BRANCH}"

log "Bumping version to ${RELEASE_VERSION}..."

replace_version "${CURRENT_VERSION}" "${RELEASE_VERSION}"

# Verify the change
VERIFY_VERSION=$(sed -n 's/.*<version>\(.*\)<\/version>.*/\1/p' "${REPO_ROOT}/pom.xml" | head -1)
[[ "${VERIFY_VERSION}" == "${RELEASE_VERSION}" ]] || error "Version bump failed. pom.xml shows '${VERIFY_VERSION}'"

log "Committing release version..."
git add -u -- '*pom.xml'
git commit -m "Release ${RELEASE_VERSION}"

log "Creating tag v${RELEASE_VERSION}..."
git tag "v${RELEASE_VERSION}"

# ─── Step 4: Bump to next development version (same branch) ─────────────────
log "Bumping version to ${NEXT_VERSION} on ${RELEASE_BRANCH}..."

replace_version "${RELEASE_VERSION}" "${NEXT_VERSION}"

VERIFY_VERSION=$(sed -n 's/.*<version>\(.*\)<\/version>.*/\1/p' "${REPO_ROOT}/pom.xml" | head -1)
[[ "${VERIFY_VERSION}" == "${NEXT_VERSION}" ]] || error "Version bump failed. pom.xml shows '${VERIFY_VERSION}'"

log "Committing next development version..."
git add -u -- '*pom.xml'
git commit -m "Bump version to ${NEXT_VERSION}"

# ─── Step 5: Switch back to main (unchanged) ────────────────────────────────
log "Switching back to main (unchanged)..."
git checkout main

# ─── Summary ─────────────────────────────────────────────────────────────────
echo ""
log "Pre-release complete!"
echo ""
echo "Created on branch ${RELEASE_BRANCH}:"
echo "  - Commit 1: Release ${RELEASE_VERSION}"
echo "  - Tag:      v${RELEASE_VERSION} (on commit 1)"
echo "  - Commit 2: Bump version to ${NEXT_VERSION}"
echo ""
echo "Main branch is unchanged."
echo ""
echo "Next steps:"
echo "  1. Review:            git log --oneline ${RELEASE_BRANCH} -2"
echo "  2. Push tag:          git push origin v${RELEASE_VERSION}"
echo "  3. Push branch:       git push -u origin ${RELEASE_BRANCH}"
echo "  4. Create PR:         gh pr create --base main --head ${RELEASE_BRANCH}"
echo "  5. Wait for CI release workflow to complete (triggered by tag push)"
echo "  6. Run:               release/release.sh ${RELEASE_VERSION}"
