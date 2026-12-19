#!/bin/bash
# Checks the recorder (Recorder.java and Coverage.java under src/main/java/io/github/xdecock/luceecoverage) on a real Lucee in Docker: closures and includes are kept, the offsets of an earlier
# compilation of a file are not reported, and the budget of recorded statements holds when thousands of variants of a file run.
# Usage: test/recorder/run.sh [image]   (default lucee/lucee:7.1, any 6.2 or later: the config file is read as is; needs docker and the jar: gradle dist)
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
jar="${repo}/build/libs/lucee-coverage.jar"
[ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
config=$(mktemp)
cp "${repo}/lucee-config.json" "${config}"
name="lucee-coverage-recorder-$$"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
port=$(shuf -i 20000-29999 -n 1)
docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" \
  -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" \
  -v "${jar}:/opt/lucee/server/lucee-server/bundles/lucee-coverage.jar:ro" \
  -v "${config}:/opt/lucee/server/lucee-server/context/.CFConfig.json" \
  "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
actual=$(curl -s -m 600 "http://127.0.0.1:${port}/${PAGE:-run.cfm}")
echo "${actual}"
if echo "${actual}" | grep -q '^FAIL' || ! echo "${actual}" | grep -q '^PASS'; then
  echo "recorder: FAILED"; exit 1
fi
[ "$(echo "${actual}" | grep -c '^PASS')" = 14 ] || { echo "recorder: unexpected output (expected 14 checks)"; exit 1; }
echo "recorder: ok"
