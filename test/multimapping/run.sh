#!/bin/bash
# Checks the report of a folder that is reachable through several Lucee mappings (Application.cfc: /viaA and /viaB point at src, and the webroot
# reaches it too): the code runs through one mapping, Coverage.cfc is built with another, and what ran must be in the report. Also what it does when
# the same path was compiled from two sources.
# Usage: [MODE=bundle|agent|expressions] test/multimapping/run.sh [image]   (default lucee/lucee:7.1, 5.3 and later: the bundle's log is configured by test/lib/config.sh, in lucee-server.xml on Lucee 5;
#   needs docker and the jars: gradle dist). bundle (default) is the execution log, agent the Java agent, expressions the agent counting the jumps.
#   CFML_DIR=<dir> runs another copy of the cfml folder (to see what an older Coverage.cfc says), LIBS_DIR=<dir> the jars of another build (an older recorder),
#   EXPECT_FAIL=1 only prints. SHARED_URL (with a trailing /): a server already running in that MODE (test/shared/run.sh): nothing is started, waited for or removed.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
mode="${MODE:-bundle}"
cfml="${CFML_DIR:-${repo}/cfml}"
config=$(mktemp)
. "${repo}/test/lib/config.sh"
name="${NAME_PREFIX:-lucee-coverage-multimapping}-$$"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
port=$(shuf -i 20000-29999 -n 1)
if [ -n "${SHARED_URL:-}" ]; then
  expected=7; [ "${mode}" = expressions ] && expected=8
elif [ "${mode}" = bundle ]; then
  jar="${LIBS_DIR:-${repo}/build/libs}/lucee-coverage.jar"
  [ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
  bundle_args "${image}" "${jar}" "${config}"; extra=("${BUNDLE_ARGS[@]}")
  expected=7
else
  agent="${LIBS_DIR:-${repo}/build/libs}/lucee-coverage-agent.jar"
  [ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
  args=""; expected=7
  [ "${mode}" = expressions ] && { args="=expressions"; expected=8; }
  extra=(-e "LUCEE_JAVA_OPTS=-Xmx512m -javaagent:/agent/lucee-coverage-agent.jar${args}" -v "$(dirname "${agent}"):/agent:ro")
fi
if [ -n "${SHARED_URL:-}" ]; then base="${SHARED_URL}"; else
docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" --tmpfs /var/www/gen:exec,mode=1777 -v "${cfml}:/cfml:ro" -v "${here}:/var/www:ro" "${extra[@]}" "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
base="http://127.0.0.1:${port}/"
fi
actual=$(curl -s -m 600 "${base}${PAGE:-run.cfm}")
echo "${actual}"
[ "${EXPECT_FAIL:-}" = 1 ] && exit 0
if echo "${actual}" | grep -q '^FAIL' || [ "$(echo "${actual}" | grep -c '^PASS')" != "${expected}" ]; then
  echo "multimapping: FAILED (expected ${expected} passing checks)"; exit 1
fi
echo "multimapping: ok"
