#!/bin/bash
# Checks the stale-source rule (docs/usage.md, contract v2 4.7) in Docker, on any Lucee that has the bundle (5.3 and later; on 5.x the bundle's log is configured in lucee-server.xml, see test/lib/config.sh): on a file whose source is not
# the one that was recorded, lines() throws lucee.coverage.page, branches() and partialLines() are [], getBranchesNotMeasured() is
# [{line: 1, reason: "stale-source"}] and fileHits() answers with the crc32 of the recording; an unchanged file answers as before. Global instance,
# forRequest( id ) and the trailing id; Java and CFML analysis. See stale.cfm.
# SHARED_URL (with a trailing /): a server already running in that MODE (test/shared/run.sh): nothing is started, waited for or removed.
# Usage: test/branches/stale.sh [image]   (default lucee/lucee:7.1; needs docker and the jars: gradle dist). MODE=agent runs with the Java agent instead of the bundle. NAME_PREFIX names the containers.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
jar="${repo}/build/libs/lucee-coverage.jar"
[ "${MODE:-bundle}" = agent ] || [ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
agent="${repo}/build/libs/lucee-coverage-agent.jar"
config=$(mktemp)
. "${repo}/test/lib/config.sh"
names=()
trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1 || true; done; rm -f "${config}"' EXIT
# run_mode bundle|agent: starts a container (the bundle's execution log, or the Java agent) and sets ${actual} to the answer of stale.cfm
run_mode() {
  local mode="$1" name port extra
  if [ -n "${SHARED_URL:-}" ]; then actual=$(curl -s -m 300 "${SHARED_URL}stale.cfm"); return; fi
  name="${NAME_PREFIX:-lucee-coverage-stale}-$$-${#names[@]}"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1)
  if [ "${mode}" = agent ]; then
    [ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
    extra=(-e "LUCEE_JAVA_OPTS=-Xmx768m -javaagent:/agent/lucee-coverage-agent.jar" -v "$(dirname "${agent}"):/agent:ro")
  else
    bundle_args "${image}" "${jar}" "${config}"; extra=("${BUNDLE_ARGS[@]}")
  fi
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "${extra[@]}" "${image}" > /dev/null
  for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
  actual=$(curl -s -m 300 "http://127.0.0.1:${port}/stale.cfm")
  docker rm -f "${name}" > /dev/null 2>&1 || true
}
mode="${MODE:-bundle}"
run_mode "${mode}"
echo "${actual}"
if grep -q 'lucee-err' <<< "${actual}" || grep -q '^FAIL' <<< "${actual}" || ! grep -q '^PASS' <<< "${actual}"; then
  echo "stale: FAILED on ${image} (${mode})"; exit 1
fi
echo "stale: ok on ${image} (${mode}, $(grep -c '^PASS' <<< "${actual}") checks, $(grep -c '^SKIP' <<< "${actual}") skipped)"
