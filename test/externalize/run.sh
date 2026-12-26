#!/bin/bash
# Checks the line report with Lucee's externalize-strings setting (externalizeStringGte) on: the same lines as with it off, on a real Lucee in Docker.
# Usage: test/externalize/run.sh [image]   (default lucee/lucee:7.1, 5.3 or later; the bundle; needs docker, jq and the jar: gradle dist)
#   GTE=<n> the setting (default 10; -1 is off). The expected output is the same for every value.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")
jar="${LIBS_DIR:-${repo}/build/libs}/lucee-coverage.jar"
[ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
gte="${GTE:-10}"
name="${NAME_PREFIX:-lucee-coverage-externalize}-$$"
config=$(mktemp)
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}" "${config}.gte"' EXIT
. "${repo}/test/lib/config.sh"
bundle_args "${image}" "${jar}" "${config}"
# the setting goes in the same file: .CFConfig.json (Lucee 6 and later), the <compiler> element of lucee-server.xml (Lucee 5)
if jq -e . "${config}" > /dev/null 2>&1; then
  jq --arg gte "${gte}" '. + {externalizeStringGte: $gte}' "${config}" > "${config}.gte"
elif grep -q '<compiler' "${config}"; then
  sed "s#<compiler#<compiler externalize-string-gte=\"${gte}\"#" "${config}" > "${config}.gte"
else
  sed "s#</cfLuceeConfiguration>#<compiler externalize-string-gte=\"${gte}\"/></cfLuceeConfiguration>#" "${config}" > "${config}.gte"
fi
cat "${config}.gte" > "${config}"
chmod 644 "${config}"
port=$(shuf -i 20000-29999 -n 1)
docker run -d --cpus 2 --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${repo}/test/externalize:/var/www/test/externalize:ro" -v "${repo}/cfml:/var/www/cfml:ro" "${BUNDLE_ARGS[@]}" "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
actual=$(curl -s -m 600 "http://127.0.0.1:${port}/test/externalize/run.cfm")
echo "${actual}"
wanted=Yes; [ "${gte}" -gt 0 ] || wanted=No
if echo "${actual}" | grep -q "^FAIL" || [ "$(echo "${actual}" | grep -c "^PASS")" != 5 ] || ! echo "${actual}" | grep -qx "externalized ${wanted}"; then
  echo "externalize: FAILED"; exit 1
fi
echo "externalize: ok"
