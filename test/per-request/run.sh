#!/bin/bash
# Per-request coverage on a real Lucee: concurrent requests, each with its own report (docs/usage.md, "Per-request coverage").
# One capture for the whole run (begin() once, automatic mode on), then requests in parallel: two that overlap on the same lines, one that times out,
# one that aborts, one that starts a cfthread, one that runs no file of the project, one that runs another file; then the explicit pair, two at once.
# Checks the figures of each request, that the global report is their sum, that nothing is left running, the shapes (lines, branches, partialLines,
# getBranchesNotMeasured) and, with the agent's =expressions, the arms of a ternary per request.
# Then a request that does not join its threads (threads.cfm): it completes without them, they are read while they run, and a new capture sees them.
# Usage: [MODE=bundle|agent|expressions] test/per-request/run.sh [image]   (default lucee/lucee:7.1; needs docker and the jars: gradle dist;
#   bundle mode runs on 5.3 and later: the log is configured by test/lib/config.sh, in lucee-server.xml on Lucee 5). NAME_PREFIX sets the container name (default pr-per-request). EXPECT_FAIL=1 only prints.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
mode="${MODE:-agent}"
config=$(mktemp)
. "${repo}/test/lib/config.sh"
shared="${SHARED_URL:-}"   # the URL (with a trailing /) of a server already running in this mode (test/shared/run.sh): no container is started, waited for or removed
name="${NAME_PREFIX:-pr-per-request}-$$"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
port=$(shuf -i 20000-29999 -n 1)
if [ -n "${shared}" ]; then
  expected=46
elif [ "${mode}" = bundle ]; then
  jar="${LIBS_DIR:-${repo}/build/libs}/lucee-coverage.jar"
  [ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
  bundle_args "${image}" "${jar}" "${config}"; extra=("${BUNDLE_ARGS[@]}")
  expected=46
else
  agent="${LIBS_DIR:-${repo}/build/libs}/lucee-coverage-agent.jar"
  [ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
  args=""; expected=46
  [ "${mode}" = expressions ] && args="=expressions"
  extra=(-e "LUCEE_JAVA_OPTS=-Xmx512m -javaagent:/agent/lucee-coverage-agent.jar${args}" -v "$(dirname "${agent}"):/agent:ro")
fi
if [ -n "${shared}" ]; then base="${shared%/}"; else
docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "${extra[@]}" "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
base="http://127.0.0.1:${port}"
fi
setup=$(curl -s -m 300 "${base}/setup.cfm"); echo "${setup}"
# 1 and 2 meet half way; the others go at the same time
for who in 1 2 3 4 5 6 7; do
  curl -s -m 120 -o "${here}/.out-${who}" "${base}/work.cfm?who=${who}" &
done
wait
for who in 1 2 4 5 7; do echo "request ${who}: $(cat "${here}/.out-${who}")"; done
rm -f "${here}"/.out-* 2>/dev/null || true
curl -s -m 60 "${base}/autooff.cfm" > /dev/null
sleep 2 # the page contexts of the timed-out and the aborted requests are released by Lucee after the response, and this page ends too
actual=$(curl -s -m 600 "${base}/check.cfm")
echo "${actual}"
for who in A B; do curl -s -m 120 -o /dev/null "${base}/explicit.cfm?who=${who}" & done
wait
actual2=$(curl -s -m 600 "${base}/check-explicit.cfm")
echo "${actual2}"
started=$(curl -s -m 120 "${base}/threads.cfm"); echo "threads: ${started}"
actual3=$(curl -s -m 600 "${base}/check-threads.cfm")
echo "${actual3}"
[ "${EXPECT_FAIL:-}" = 1 ] && exit 0
all="${actual}
${actual2}
${actual3}"
if echo "${all}" | grep -q '^FAIL' || [ "$(echo "${all}" | grep -c '^PASS')" != "${expected}" ]; then
  echo "per-request: FAILED (expected ${expected} passing checks, got $(echo "${all}" | grep -c '^PASS'))"; exit 1
fi
echo "per-request: ok"
