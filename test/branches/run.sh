#!/bin/bash
# Checks the decision finder (cfml/Decisions.cfc) on the fixtures of test/branches, on a Lucee 7.1+ in Docker:
# the recorder runs the fixtures, the finder lists the decisions and their arms (expected.txt), and the reports written with branch figures must be
# expected-report.txt, and without branches expected-plain.txt.
# Usage: [UPDATE=1] test/branches/run.sh [image]   (default lucee/lucee:7.1; needs docker and the jar: gradle dist)
# UPDATE=1 rewrites expected.txt, expected-report.txt and expected-plain.txt from the run: read the diff before committing it.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
jar="${repo}/build/libs/lucee-coverage.jar"
[ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
config=$(mktemp)
cp "${repo}/lucee-config.json" "${config}"
name="lucee-coverage-branches-$$"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
port=$(shuf -i 20000-29999 -n 1)
# The execution log is read at startup: the config and the bundle are in place before the first start.
docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" \
  -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" \
  -v "${jar}:/opt/lucee/server/lucee-server/bundles/lucee-coverage.jar:ro" \
  -v "${config}:/opt/lucee/server/lucee-server/context/.CFConfig.json" \
  "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
actual=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm")
report=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm?mode=report")
nsc=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm?nsc=1")
nscReport=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm?mode=report&nsc=1")
prepared=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm?mode=prepared")
unit=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm?mode=unit")
imported=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm?mode=offsets")
changed=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm?mode=changed")
plain=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm?mode=plain")
for page in "${actual}" "${report}" "${imported}" "${changed}" "${nsc}" "${nscReport}" "${unit}" "${plain}"; do
  if grep -q 'lucee-err' <<< "${page}"; then
    echo "FAIL: a page failed: $(sed -n '/>Message</,/<\/td>/p' <<< "${page}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)" >&2; exit 1
  fi
done
if [ "${UPDATE:-}" = 1 ]; then
  echo "${plain}" > "${here}/expected-plain.txt"
  echo "${unit}" > "${here}/expected-unit.txt"
  echo "${changed}" > "${here}/expected-changed.txt"
  echo "${actual}" > "${here}/expected.txt"
  echo "${report}" > "${here}/expected-report.txt"
  echo "branches: expected.txt, expected-report.txt, expected-plain.txt and expected-unit.txt rewritten"
  exit 0
fi
failed=0
diff <(echo "${actual}") "${here}/expected.txt" || { echo "FAIL: the decisions differ from test/branches/expected.txt (< actual, > expected)"; failed=1; }
diff <(echo "${report}") "${here}/expected-report.txt" || { echo "FAIL: the reports differ from test/branches/expected-report.txt (< actual, > expected)"; failed=1; }
diff <(echo "${plain}") "${here}/expected-plain.txt" || { echo "FAIL: the reports without branches differ from test/branches/expected-plain.txt (< actual, > expected)"; failed=1; }
diff <(echo "${imported}") "${here}/expected-report.txt" || { echo "FAIL: the reports rebuilt from offsets.json differ from the ones of the run (< rebuilt, > expected-report.txt)"; failed=1; }
diff <(echo "${changed}") "${here}/expected-changed.txt" || { echo "FAIL: an export of another source is not left out as expected (< actual, > expected-changed.txt)"; failed=1; }
diff <(echo "${nsc}") "${here}/expected.txt" || { echo "FAIL: with full null support the decisions differ from expected.txt (< actual, > expected)"; failed=1; }
diff <(echo "${nscReport}") "${here}/expected-report.txt" || { echo "FAIL: with full null support the reports differ from expected-report.txt (< actual, > expected)"; failed=1; }
diff <(echo "${prepared}" | head -n 1) <(echo "prepared files: 7 of 7") || { echo "FAIL: the thread started by begin() did not parse every file"; failed=1; }
diff <(echo "${prepared}" | tail -n +2) "${here}/expected-report.txt" || { echo "FAIL: with the sources parsed in the background the reports differ from expected-report.txt (< actual, > expected)"; failed=1; }
diff <(echo "${unit}") "${here}/expected-unit.txt" || { echo "FAIL: the edge cases differ from test/branches/expected-unit.txt (< actual, > expected)"; failed=1; }
[ "${failed}" = 0 ] && echo "branches: the decisions and the reports are the expected ones"
exit "${failed}"
