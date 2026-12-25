#!/bin/bash
# Attaches the assets of a release (release.yml), so that a run that failed part-way can be run again. No release for the tag: it is created with
# them. A release exists: an asset it lacks is uploaded, one it has must be byte for byte ours; a different one fails the run before anything is
# uploaded. Nothing is ever overwritten. (An asset left half uploaded cannot be downloaded: delete it by hand, then run again.)
# Usage: upload-release-assets.sh <tag> <owner/repo> <file>...   (needs gh and GH_TOKEN)
set -euo pipefail
tag=$1; repo=$2; shift 2
if ! gh release view "${tag}" --repo "${repo}" > /dev/null 2>&1; then
  gh release create "${tag}" --repo "${repo}" --verify-tag --generate-notes --title "${tag}" "$@"
  exit
fi
present=$(gh release view "${tag}" --repo "${repo}" --json assets --jq '.assets[].name')
work=$(mktemp -d); trap 'rm -rf "${work}"' EXIT
missing=(); different=0
for f in "$@"; do
  name=$(basename "${f}")
  if ! grep -qxF -- "${name}" <<< "${present}"; then missing+=("${f}"); continue; fi
  gh release download "${tag}" --repo "${repo}" --pattern "${name}" --dir "${work}"
  if cmp -s "${f}" "${work}/${name}"; then echo "${name}: already attached"
  else echo "::error::the release ${tag} already has a different ${name}: not overwritten" >&2; different=1; fi
done
[ "${different}" = 0 ] || exit 1
[ ${#missing[@]} = 0 ] || gh release upload "${tag}" --repo "${repo}" "${missing[@]}"
