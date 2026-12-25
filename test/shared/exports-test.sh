#!/bin/bash
# exports.sh check must refuse a manifest that says nothing: empty values agree with each other. Run: test/shared/exports-test.sh (needs sha256sum and jq).
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d)
trap 'rm -rf "${work}"' EXIT
mkdir -p "${work}/engines" "${work}/expressions" "${work}/offsets" "${work}/manifests"
for t in 6.2 7.1; do
  touch "${work}/engines/${t}.json" "${work}/expressions/${t}.json" "${work}/offsets/${t}".{plain,expressions}.{fixtures,statements,expressions,edge}.txt
  bash "${here}/exports.sh" write "${work}" "${t}" image 0123abc "${here}/exports.sh" "${here}/exports.sh" 7.1.0
done
check() { bash "${here}/exports.sh" check "${work}" 6.2 7.1 > "${work}/check.log" 2>&1; }
failed=0
check || { echo "FAIL: complete manifests are refused"; cat "${work}/check.log"; failed=1; }
cp "${work}/manifests/7.1.json" "${work}/7.1.good"
for key in gitSha agentSha256 bundleSha256; do
  jq --arg k "${key}" '.[$k] = ""' "${work}/7.1.good" > "${work}/manifests/7.1.json"
  ! check || { echo "FAIL: an empty ${key} is accepted"; failed=1; }
done
for t in 6.2 7.1; do bash "${here}/exports.sh" write "${work}" "${t}" image 0123abc "${here}/exports.sh" "${here}/exports.sh" 7.1.0; done
# run.sh writes "unknown" when git cannot say the commit: two of those agree and tell nothing
for t in 6.2 7.1; do jq '.gitSha = "unknown"' "${work}/manifests/${t}.json" > "${work}/m" && cp "${work}/m" "${work}/manifests/${t}.json"; done
! check || { echo "FAIL: gitSha \"unknown\" is accepted"; failed=1; }
for t in 6.2 7.1; do echo '{}' > "${work}/manifests/${t}.json"; done
! check || { echo "FAIL: manifests that are {} are accepted"; failed=1; }
[ "${failed}" = 0 ] && echo "exports.sh check: ok"
exit "${failed}"
