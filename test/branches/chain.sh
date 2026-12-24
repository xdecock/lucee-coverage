#!/bin/bash
# Checks the limit on a condition chain (docs/usage.md: expression-too-long) in Docker, on any Lucee that has the bundle or the agent: see chain.cfm.
# Usage: [MODE=bundle|agent|expressions] test/branches/chain.sh [image]   (default lucee/lucee:7.1, expressions; needs docker and the jars: gradle dist). NAME_PREFIX names the containers.
# SHARED_URL (with a trailing /): a server already running in that MODE (test/shared/run.sh): nothing is started, waited for or removed.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
jar="${repo}/build/libs/lucee-coverage.jar"
[ "${MODE:-expressions}" != bundle ] || [ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
agent="${repo}/build/libs/lucee-coverage-agent.jar"
config=$(mktemp)
. "${repo}/test/lib/config.sh"
names=()
trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1 || true; done; rm -f "${config}"' EXIT
# run_mode: starts a container (the bundle's execution log, or the Java agent) and sets ${actual} to the answer of chain.cfm
run_mode() {
  local mode="$1" name port extra
  if [ -n "${SHARED_URL:-}" ]; then actual=$(curl -s -m 600 "${SHARED_URL}chain.cfm"); return; fi
  name="${NAME_PREFIX:-lucee-coverage-chain}-$$-${#names[@]}"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1)
  if [ "${mode}" != bundle ]; then
    local options=""; [ "${mode}" != expressions ] || options="=expressions"
    [ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
    extra=(-e "LUCEE_JAVA_OPTS=-Xmx768m -javaagent:/agent/lucee-coverage-agent.jar${options}" -v "$(dirname "${agent}"):/agent:ro")
  else
    bundle_args "${image}" "${jar}" "${config}"; extra=("${BUNDLE_ARGS[@]}")
  fi
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "${extra[@]}" "${image}" > /dev/null
  for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
  actual=$(curl -s -m 600 "http://127.0.0.1:${port}/chain.cfm")
  docker rm -f "${name}" > /dev/null 2>&1 || true
}
mode="${MODE:-expressions}"
run_mode "${mode}"
echo "${actual}"
if grep -q 'lucee-err' <<< "${actual}" || grep -q '^FAIL' <<< "${actual}" || ! grep -q '^PASS' <<< "${actual}"; then
  echo "chain: FAILED on ${image} (${mode})"; exit 1
fi
echo "chain: ok on ${image} (${mode}, $(grep -c '^PASS' <<< "${actual}") checks, $(grep -c '^SKIP' <<< "${actual}") skipped)"
