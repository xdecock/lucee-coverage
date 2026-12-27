#!/bin/bash
# Checks the recorder (Recorder.java and Coverage.java under src/main/java/io/github/xdecock/luceecoverage) on a real Lucee in Docker: closures and includes are kept, the offsets of an earlier
# compilation of a file are not reported, and the budget of recorded statements holds when thousands of variants of a file run.
# Usage: test/recorder/run.sh [image]   (default lucee/lucee:7.1, 5.3 or later: the bundle's execution log is configured the way the image reads it, see test/lib/config.sh; needs docker, jq and the jar: gradle dist)
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
jar="${repo}/build/libs/lucee-coverage.jar"
[ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
name="${NAME_PREFIX:-lucee-coverage-recorder}-$$"
config=$(mktemp)
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
# The configuration is prepared by test/lib/config.sh the way the image reads it (.CFConfig.json merged on 6.0 and later, an <execution-log> in lucee-server.xml on 5.x).
. "${repo}/test/lib/config.sh"
if [ -n "${SHARED_URL:-}" ]; then base="${SHARED_URL}"  # a server already running with the bundle (test/shared/run.sh): no container is started, waited for or removed
else
bundle_args "${image}" "${jar}" "${config}"
port=$(shuf -i 20000-29999 -n 1)
mvn_dir="${MVN_PREFETCH_DIR:-${XDG_CACHE_HOME:-${HOME}/.cache}/lucee-coverage/mvn}"; mvn_mounts=()   # see test/lib/mvn-prefetch.sh
if folders=$("${here}/../lib/mvn-prefetch.sh" "$(lucee_tag "${image}")" "${mvn_dir}"); then
  for d in ${folders}; do mvn_mounts+=(-v "${mvn_dir}/${d}:/opt/lucee/server/lucee-server/mvn/${d}:ro"); done
else echo "WARNING: Lucee will download the missing Maven files itself" >&2; fi
docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" "${mvn_mounts[@]}" \
  -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" \
  "${BUNDLE_ARGS[@]}" "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
base="http://127.0.0.1:${port}/"
fi
actual=$(curl -s -m 600 "${base}${PAGE:-run.cfm}")
echo "${actual}"
if echo "${actual}" | grep -q '^FAIL' || ! echo "${actual}" | grep -q '^PASS'; then
  echo "recorder: FAILED"; exit 1
fi
[ "$(echo "${actual}" | grep -c '^PASS')" = 29 ] || { echo "recorder: unexpected output (expected 29 checks)"; exit 1; }
echo "recorder: ok"
