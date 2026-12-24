#!/bin/bash
# Checks the decision finder (cfml/Decisions.cfc) on the fixtures of test/branches, on a Lucee 7.1+ in Docker:
# the recorder runs the fixtures, the finder lists the decisions and their arms (expected.txt), and the reports written with branch figures must be
# expected-report.txt, and without branches expected-plain.txt.
# Usage: [UPDATE=1] test/branches/run.sh [image]   (default lucee/lucee:7.1; needs docker and the jar: gradle dist)
# UPDATE=1 rewrites expected.txt, expected-report.txt and expected-plain.txt from the run: read the diff before committing it.
# Lucee 7.0 gives a do-while a position that 7.1 and 8.0 do not (docs/java-analysis.md), so its listings and reports are not the same: the 7.0 series has
# a set of its own (expected-7.0.txt, expected-report-7.0.txt, expected-plain-7.0.txt, expected-unit-7.0.txt, expected-changed-7.0.txt), which UPDATE=1 on a
# 7.0 image rewrites. An engine whose capabilities() says branches false, or parser "compiler" (Lucee 5.3 to 7.0.1.50: no tree of astFromPath for the CFML finder to read) is skipped.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
jar="${repo}/build/libs/lucee-coverage.jar"
[ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
config=$(mktemp)
. "${repo}/test/lib/config.sh"
[ -n "${SHARED_URL:-}" ] || bundle_args "${image}" "${jar}" "${config}"   # SHARED_URL (with a trailing /): a server already running with the bundle (test/shared/run.sh)
name="${NAME_PREFIX:-lucee-coverage-branches}-$$"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
port=$(shuf -i 20000-29999 -n 1)
if [ -n "${SHARED_URL:-}" ]; then base="${SHARED_URL%/}"; else
# The execution log is read at startup: the config and the bundle are in place before the first start.
docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" \
  -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" \
  "${BUNDLE_ARGS[@]}" "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
base="http://127.0.0.1:${port}"
fi
series=$(curl -s -m 120 "${base}/run.cfm?series=1")
case "${series}" in
  *" false") echo "SKIP: ${image}: capabilities() has no usable astFromPath tree on Lucee ${series% *} (branches false, or parser compiler): there is no CFML finder to check"; exit 0;;
  *" true") ;;
  *) echo "FAIL: ${image}: the engine does not say what it can do: $(sed -n '/>Message</,/<\/td>/p' <<< "${series}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)" >&2; exit 1;;
esac
sfx=""; [ "$(cut -d. -f1,2 <<< "${series}")" = 7.0 ] && sfx="-7.0"
actual=$(curl -s -m 120 "${base}/run.cfm")
report=$(curl -s -m 120 "${base}/run.cfm?mode=report")
nsc=$(curl -s -m 120 "${base}/run.cfm?nsc=1")
nscReport=$(curl -s -m 120 "${base}/run.cfm?mode=report&nsc=1")
prepared=$(curl -s -m 120 "${base}/run.cfm?mode=prepared")
unit=$(curl -s -m 120 "${base}/run.cfm?mode=unit")
strings=$(curl -s -m 120 "${base}/offsets-strings.cfm")
imported=$(curl -s -m 120 "${base}/run.cfm?mode=offsets")
changed=$(curl -s -m 120 "${base}/run.cfm?mode=changed")
outside=$(curl -s -m 120 "${base}/run.cfm?mode=outside")
plain=$(curl -s -m 120 "${base}/run.cfm?mode=plain")
for page in "${actual}" "${report}" "${imported}" "${changed}" "${outside}" "${nsc}" "${nscReport}" "${unit}" "${plain}"; do
  if grep -q 'lucee-err' <<< "${page}"; then
    echo "FAIL: a page failed: $(sed -n '/>Message</,/<\/td>/p' <<< "${page}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)" >&2; exit 1
  fi
done
if [ "${UPDATE:-}" = 1 ]; then
  echo "${plain}" > "${here}/expected-plain${sfx}.txt"
  echo "${unit}" > "${here}/expected-unit${sfx}.txt"
  echo "${changed}" > "${here}/expected-changed${sfx}.txt"
  echo "${outside}" > "${here}/expected-outside.txt"
  echo "${actual}" > "${here}/expected${sfx}.txt"
  echo "${report}" > "${here}/expected-report${sfx}.txt"
  echo "branches: expected.txt, expected-report.txt, expected-plain.txt and expected-unit.txt rewritten"
  exit 0
fi
failed=0
diff <(echo "${actual}") "${here}/expected${sfx}.txt" || { echo "FAIL: the decisions differ from test/branches/expected${sfx}.txt (< actual, > expected)"; failed=1; }
diff <(echo "${report}") "${here}/expected-report${sfx}.txt" || { echo "FAIL: the reports differ from test/branches/expected-report.txt (< actual, > expected)"; failed=1; }
diff <(echo "${plain}") "${here}/expected-plain${sfx}.txt" || { echo "FAIL: the reports without branches differ from test/branches/expected-plain.txt (< actual, > expected)"; failed=1; }
diff <(echo "${imported}") "${here}/expected-report${sfx}.txt" || { echo "FAIL: the reports rebuilt from offsets.json differ from the ones of the run (< rebuilt, > expected-report.txt)"; failed=1; }
diff <(echo "${changed}") "${here}/expected-changed${sfx}.txt" || { echo "FAIL: an export of another source is not left out as expected (< actual, > expected-changed.txt)"; failed=1; }
diff <(echo "${outside}") "${here}/expected-outside.txt" || { echo "FAIL: an export with paths outside the root is not left out as expected (< actual, > expected-outside.txt)"; failed=1; }
diff <(echo "${nsc}") "${here}/expected${sfx}.txt" || { echo "FAIL: with full null support the decisions differ from expected.txt (< actual, > expected)"; failed=1; }
diff <(echo "${nscReport}") "${here}/expected-report${sfx}.txt" || { echo "FAIL: with full null support the reports differ from expected-report.txt (< actual, > expected)"; failed=1; }
diff <(echo "${prepared}" | head -n 1) <(echo "prepared files: 9 of 9") || { echo "FAIL: the thread started by begin() did not parse every file"; failed=1; }
diff <(echo "${prepared}" | tail -n +2) "${here}/expected-report${sfx}.txt" || { echo "FAIL: with the sources parsed in the background the reports differ from expected-report.txt (< actual, > expected)"; failed=1; }
diff <(echo "${unit}") "${here}/expected-unit${sfx}.txt" || { echo "FAIL: the edge cases differ from test/branches/expected-unit.txt (< actual, > expected)"; failed=1; }
diff <(echo "${strings}") <(printf 'export with jumps: %s\nexport without jumps: none\n' "$([ "${sfx}" = -7.0 ] && echo none || echo src/loop.cfm:2)") || { echo "FAIL: the string expressions of a report made from an offsets.json differ (< actual, > expected)"; failed=1; }
[ "${failed}" = 0 ] && echo "branches: the decisions and the reports are the expected ones"
exit "${failed}"
