#!/usr/bin/env bash
set -euo pipefail

repo="${1:-${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}}"
prefix=Aura-android-
releases=$(gh api --paginate "repos/$repo/releases" --jq '.[] | [.tag_name, .draft] | @tsv')

highest_release_version() {
  # Two-digit minor and patch components keep the versionCode encoding injective.
  sed -nE "s/^${prefix}((0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?))$/\\1/p" |
    LC_ALL=C sort -t. -k1,1n -k2,2n -k3,3n |
    tail -n 1
}

# 仅从当前分支（HEAD 可达历史）中查找上一个同平台 tag，用于生成本次变更记录。
previous=$(git tag --merged HEAD --list "${prefix}*" | highest_release_version)
latest=$(
  {
    # Drafts and unpublished tags can reserve a version during a failed publish.
    printf '%s\n' "$releases" | cut -f1
    git tag --list "${prefix}*"
    # Start first Aura release at 0.11.0 (versionCode 1100) to supersede fsplayer's 0.1.9.
    printf '%s\n' "${prefix}0.10.99"
  } | highest_release_version
)

IFS=. read -r major minor patch <<< "$latest"
version_code=$((major * 10000 + minor * 100 + patch + 1))
if ((version_code > 2100000000)); then
  echo '::error::The next Android versionCode exceeds 2100000000' >&2
  exit 1
fi
version="$((version_code / 10000)).$((version_code / 100 % 100)).$((version_code % 100))"

printf 'VERSION=%s\nVERSION_CODE=%s\nTAG=%s%s\nPREV_TAG=%s\n' \
  "$version" "$version_code" "$prefix" "$version" "${previous:+${prefix}${previous}}"
