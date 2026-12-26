#!/bin/bash
# The manifest of what one engine run exported, and the check of the exports before the comparisons (test/shared/run.sh --compare). Needs sha256sum and jq.
#   exports.sh write <dir> <tag> <image> <git-sha> <agent.jar> <bundle.jar> <lucee-version>   writes <dir>/manifests/<tag>.json
#   exports.sh check <dir> <tag> ...                                                          every expected engine has its exports and a manifest, and the manifests agree
# The manifest is small and has no host path: the git sha of the checkout, the SHA-256 of the two jars, the image tag, the version the running engine says, a UTC time.
# check exits 1 when something is missing, differs, a manifest is not one JSON object, or its git sha is "unknown".
set -euo pipefail

sha() { local out; out=$(sha256sum < "$1") || exit 1; printf '%s\n' "${out%% *}"; }

write() { # <dir> <tag> <image> <git-sha> <agent.jar> <bundle.jar> <lucee-version>
  local agent bundle
  agent=$(sha "$5"); bundle=$(sha "$6")
  mkdir -p "$1/manifests"
  jq -n -S --indent 1 --arg image "$3" --arg git "${4:-unknown}" --arg agent "${agent}" --arg bundle "${bundle}" --arg lucee "${7:-unknown}" --arg time "$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
    '{image: $image, gitSha: $git, agentSha256: $agent, bundleSha256: $bundle, luceeVersion: $lucee, time: $time}' > "$1/manifests/$2.json"
}

check() { # <dir> <tag> ...
  local d=$1 bad=0 t m c p key line values first differ v
  shift
  local -A manifests=()
  for t in "$@"; do
    for p in "engines/${t}.json" "expressions/${t}.json" offsets/"${t}".{plain,expressions}.{fixtures,statements,expressions,edge}.txt; do
      [ -e "${d}/${p}" ] || { echo "MISSING export of Lucee ${t}: ${p} (${p%%/*})"; bad=1; }
    done
    m="${d}/manifests/${t}.json"
    if [ ! -e "${m}" ]; then
      echo "MISSING manifest of Lucee ${t}: manifests/${t}.json"; bad=1
    else
      jq -e -s 'length == 1 and (.[0] | type) == "object"' "${m}" > /dev/null 2>&1 || { echo "ERROR: manifests/${t}.json is not a JSON object" >&2; exit 1; }
      jq -e '[.gitSha, .agentSha256, .bundleSha256] | all(type == "string" and length > 0)' "${m}" > /dev/null 2>&1 || { echo "ERROR: manifests/${t}.json: gitSha, agentSha256 and bundleSha256 must be non-empty strings"; bad=1; }
      jq -e '.gitSha != "unknown"' "${m}" > /dev/null || { echo "ERROR: manifests/${t}.json: gitSha is \"unknown\": the run could not read the commit (set GIT_SHA)"; bad=1; }
      manifests[${t}]=${m}
    fi
  done
  for key in gitSha agentSha256 bundleSha256; do
    line=""; first=""; differ=""; values=0
    while IFS= read -r t; do
      [ -n "${t}" ] || continue
      v=$(jq -r --arg k "${key}" '.[$k] // "" | tostring' "${manifests[${t}]}")
      if [ "${values}" = 0 ]; then first=${v}; elif [ "${v}" != "${first}" ]; then differ=1; fi
      values=$((values + 1)); v=${v:-none}; line="${line:+${line}, }${t}=${v:0:12}"
    done < <([ ${#manifests[@]} = 0 ] || printf '%s\n' "${!manifests[@]}" | LC_ALL=C sort)
    [ -z "${differ}" ] || { echo "MANIFEST MISMATCH ${key}: ${line}"; bad=1; }
  done
  echo "exports check: $([ "${bad}" = 0 ] && echo ok || echo FAILED) ($# engines: $*)"
  return "${bad}"
}

case "${1:-}" in
  write) shift; write "$@" ;;
  check) shift; check "$@" ;;
  *) echo "usage: see the header" >&2; exit 1 ;;
esac
