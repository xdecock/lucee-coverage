#!/bin/bash
# The argument defaults of the agent started with defaults=all (the literal ones are probed too, through the gate on a real call), in Docker: one container
# a scenario and an engine, the page statements/defaults.cfm. Two scenarios, whose listing must be the same on every engine:
#  real: calls that need a default and calls that do not, then a metadata walk and dumps (statements/expected-defaults-all-real.txt): a literal default has
#        0 hits when no call needed it, hits when one did; the walk and the dumps add none.
#  walk: nothing is called, only getMetaData and dump (expected-defaults-all-walk.txt): every default line is 0.
# Both say that capabilities().quirks has no default-arguments-unlogged (the execution probe saw the literal control default logged). The default mode (expression
# defaults only, quirk present) is checked by statements.sh.
# SHARED_URL (with a trailing /): a server already running (test/shared/run.sh): no container is started or removed; each scenario asks the exported shared_restart function for a new JVM with the
# options of this script and wiped pages, so that what one scenario records does not reach the other (without that function the script fails).
# Usage: [UPDATE=1] test/branches/defaults.sh [tag ...]   (default: 5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0; needs docker and the agent: gradle dist)
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
. "${repo}/test/lib/images.sh"
agent="${repo}/build/libs/lucee-coverage-agent.jar"
[ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
tags=("$@"); [ ${#tags[@]} -gt 0 ] || tags=(5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0)
difffile=$(mktemp)
names=(); trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done; rm -f "${difffile}"' EXIT
failed=0; first=1
opts="-Xmx768m -javaagent:/agent/lucee-coverage-agent.jar=defaults=all"
for tag in "${tags[@]}"; do
  image="lucee/lucee:${tag}"; case "${tag}" in *[:/]*) image="${tag}";; esac; tag=$(lucee_tag "${tag}"); image=$(lucee_image "${image}")
  for scenario in real walk; do
    # the JVM of a scenario is its own: what one records does not reach the other
    if [ -n "${SHARED_URL:-}" ]; then
      shared_restart "${opts}" wipe force noprobe || { echo "FAIL: ${tag} ${scenario}: no new JVM from the shared server"; failed=1; continue; }
      base="${SHARED_URL}"
    else
    name="${NAME_PREFIX:-lucee-coverage-defaults}-$$-${#names[@]}"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1); base="http://127.0.0.1:${port}/"
    docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -e LUCEE_JAVA_OPTS="${opts}" \
      -v "$(dirname "${agent}"):/agent:ro" -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "${image}" > /dev/null
    for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
    fi
    actual=$(curl -s -m 120 "${base}statements/defaults.cfm?scenario=${scenario}")
    [ -n "${SHARED_URL:-}" ] || docker rm -f "${name}" > /dev/null
    expected="${here}/statements/expected-defaults-all-${scenario}.txt"
    if grep -q 'lucee-err' <<< "${actual}" || ! grep -q '^quirk ' <<< "${actual}"; then
      echo "FAIL: ${tag} ${scenario}: the page failed: $(sed -n '/>Message</,/<\/td>/p' <<< "${actual}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)${actual:0:100}"; failed=1; continue
    fi
    if [ "${first}" = 1 ] && [ "${UPDATE:-}" = 1 ]; then printf '%s\n' "${actual}" > "${expected}"; echo "defaults: ${expected#${here}/} rewritten from ${tag}"; fi
    if diff <(printf '%s\n' "${actual}") "${expected}" > "${difffile}"; then
      echo "${tag}: defaults=all ${scenario}: the lines and the quirk are the expected ones"
    else
      echo "FAIL: ${tag}: defaults=all ${scenario}: differs from ${expected#${here}/} (< actual, > expected)"; head -30 "${difffile}"; failed=1
    fi
  done
  first=0
done
exit "${failed}"
