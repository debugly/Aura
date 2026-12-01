#!/usr/bin/env bash
set -euo pipefail

repo="${1:-${GITHUB_REPOSITORY:?GITHUB_REPOSITORY is required}}"
prefix=Aura-macos-
releases=$(gh api --paginate "repos/$repo/releases" --jq '.[] | [.tag_name, .draft] | @tsv')

highest_release_version() {
  sed -nE "s/^${prefix}((0|[1-9][0-9]{0,5})\.(0|[1-9][0-9]?)\.(0|[1-9][0-9]?))$/\\1/p" |
    LC_ALL=C sort -t. -k1,1n -k2,2n -k3,3n |
    tail -n 1
}

previous=$(printf '%s\n' "$releases" | awk -F '\t' '$2 == "false" { print $1 }' | highest_release_version)
latest=$(
  {
    printf '%s\n' "$releases" | cut -f1
    git tag --list "${prefix}*"
    # Floor at 0.10.99 so the next release is at least 0.11.0 (superseding fsplayer's 0.10.10).
    printf '%s\n' "${prefix}0.10.99"
  } | highest_release_version
)

if [[ "$latest" == "0.10.99" ]]; then
  version="0.11.0"
else
  IFS=. read -r major minor patch <<< "$latest"
  major=$((10#$major))
  minor=$((10#$minor))
  patch=$((10#$patch + 1))
  version="${major}.${minor}.${patch}"
fi

printf 'VERSION=%s\nTAG=%s%s\nPREV_TAG=%s\n' \
  "$version" "$prefix" "$version" "${previous:+${prefix}${previous}}"
