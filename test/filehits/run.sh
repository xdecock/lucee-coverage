#!/bin/bash
# Checks Coverage.fileHits(path) and Coverage.recompile(path) (the recorder's calls that need no page class) on a real Lucee in Docker: fileHits equals
# pageHitsOf(...).getOffsets()/getCrc32()/isInstrumented() on a set of fixtures, and recompile makes the next request read the file again. With the agent (it logs a static { } block) a page with one is recompiled too:
# the lines count once per class initialisation, the new class counts again, and the hits of the old one are dropped.
# Usage: [MODE=bundle|agent] test/filehits/run.sh [image]   (default lucee/lucee:7.1; 5.3 and later in both modes (bundle: the log is configured by test/lib/config.sh, in lucee-server.xml on Lucee 5);
#   needs docker and the jars: gradle dist). bundle (default) is the execution log, agent the Java agent.
#   EXPECT_FAIL=1 only prints.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
mode="${MODE:-bundle}"
config=$(mktemp)
. "${repo}/test/lib/config.sh"
shared="${SHARED_URL:-}"   # the URL (with a trailing /) of a server already running in this mode (test/shared/run.sh): no container is started, waited for or removed
name="${NAME_PREFIX:-lucee-coverage-filehits}-$$"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
port=$(shuf -i 20000-29999 -n 1)
if [ -n "${shared}" ]; then
  base="${shared}"
else
if [ "${mode}" = bundle ]; then
  jar="${LIBS_DIR:-${repo}/build/libs}/lucee-coverage.jar"
  [ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
  bundle_args "${image}" "${jar}" "${config}"; extra=("${BUNDLE_ARGS[@]}")
else
  agent="${LIBS_DIR:-${repo}/build/libs}/lucee-coverage-agent.jar"
  [ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
  extra=(-e "LUCEE_JAVA_OPTS=-Xmx512m -javaagent:/agent/lucee-coverage-agent.jar" -v "$(dirname "${agent}"):/agent:ro")
fi
docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" --tmpfs /var/www/gen:exec,mode=1777 -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "${extra[@]}" "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
base="http://127.0.0.1:${port}/"
fi
actual=$(curl -s -m 600 "${base}${PAGE:-run.cfm}")
echo "${actual}"
[ "${EXPECT_FAIL:-}" = 1 ] && exit 0
expected=$(echo "${actual}" | sed -n 's/^EXPECT \([0-9]*\)$/\1/p' | head -1)
if echo "${actual}" | grep -q '^FAIL' || [ -z "${expected}" ] || [ "$(echo "${actual}" | grep -c '^PASS')" != "${expected}" ]; then
  echo "filehits: FAILED (expected ${expected:-?} passing checks)"; exit 1
fi
echo "filehits: ok"
