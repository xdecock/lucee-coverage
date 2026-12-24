#!/bin/bash
# The branches of the statements, from Lucee 5.3 on, with the agent (no "expressions" argument) and the API of Coverage.cfc: capabilities(), lines(),
# branches(), getBranchesNotMeasured() on the fixtures of test/branches/src and test/branches/statements/src. The listing must be statements/expected.txt on
# every engine, whether its sources are parsed by astFromPath (Lucee 7.0.1.100+) or by the engine's own compiler (Lucee before, and 7.0.0.296 to 7.0.1.50 whose astFromPath has no positions; capabilities().parser says which, see docs/java-analysis.md), and capabilities() must say what the engine can do.
# Usage: [UPDATE=1] test/branches/statements.sh [tag ...]   (default: 5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0; a tag is the one of the lucee/lucee image, or a whole image name when it has a ":" or a "/"; needs docker, curl, jq and the agent: gradle dist)
# SHARED_URL=http://host:port/<folder>/ runs the same checks on an agent server that is already running (test/shared/run.sh), with test/branches as that folder.
# UPDATE=1 rewrites statements/expected.txt from the first tag: read the diff before committing it (expected-7.0.txt is the listing of Lucee 7.0, see below).
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
agent="${repo}/build/libs/lucee-coverage-agent.jar"
[ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
tags=("$@"); [ ${#tags[@]} -gt 0 ] || tags=(5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0)
# verdict <check> <curl field arguments>...: verdict.cfm, on the server under test, judges its answers; prints the verdict line, fails when the page did not give one
verdict() {
  local reply
  reply=$(curl -s -m 120 "${base}verdict.cfm?check=$1" "${@:2}")
  [[ "${reply}" =~ ^(lucee\ |WRONG\ )(.*)$'\n'VERDICT-END$ ]] || return 1
  printf '%s\n' "${BASH_REMATCH[1]}${BASH_REMATCH[2]}"
}
names=(); trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done' EXIT
failed=0; first=1
for tag in "${tags[@]}"; do
  image="lucee/lucee:${tag}"; case "${tag}" in *[:/]*) image="${tag}"; tag="${tag##*[:/]}";; esac
  if [ -n "${SHARED_URL:-}" ]; then base="${SHARED_URL}"  # an agent server already running (test/shared/run.sh): nothing to start, wait for or remove
  else
  name="${NAME_PREFIX:-lucee-coverage-statements}-$$-${#names[@]}"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1); base="http://127.0.0.1:${port}/"
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -e LUCEE_JAVA_OPTS="-Xmx768m -javaagent:/agent/lucee-coverage-agent.jar" \
    -v "$(dirname "${agent}"):/agent:ro" -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "${image}" > /dev/null
  for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
  fi
  actual=$(curl -s -m 120 "${base}statements/run.cfm")
  caps=$(curl -s -m 120 "${base}statements/run.cfm?capabilities=1")
  offs=$(curl -s -m 120 "${base}statements/run.cfm?offsets=1")
  probe=$(curl -s -m 120 "${base}statements/run.cfm?astprobe=1")
  # the server judges its own answers, before it is removed (a failure is reported below)
  judged=0
  if grep -q '^begin: ' <<< "${actual}"; then judgement=$(verdict blocked --data-urlencode "actual=${actual}") || judged=1
  else judgement=$(verdict capabilities --data-urlencode "caps=${caps}" --data-urlencode "probe=${probe}") || judged=1; fi
  [ -n "${SHARED_URL:-}" ] || docker rm -f "${name}" > /dev/null
  if grep -q 'lucee-err' <<< "${actual}${caps}${offs}${probe}"; then
    echo "FAIL: ${tag}: the page failed: $(sed -n '/>Message</,/<\/td>/p' <<< "${actual}${caps}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)"; failed=1; continue
  fi
  if [ "${first}" = 1 ] && [ "${UPDATE:-}" = 1 ]; then printf '%s\n' "${actual}" > "${here}/statements/expected.txt"; echo "statements: expected.txt rewritten from ${tag}"; fi
  first=0
  # an engine whose pages cannot load the recorder (an agent jar without the boot delegation, on Lucee 7.0.0.294 to 7.0.2.97): nothing is recorded, begin() says so and capabilities() too
  if grep -q '^begin: ' <<< "${actual}"; then
    blocked=${judgement}; [ "${judged}" = 0 ] || { echo "FAIL: ${tag}: the answer of a blocked recorder is not JSON: ${actual:0:200}"; failed=1; continue; }
    case "${blocked}" in *WRONG*) echo "FAIL: ${tag}: ${blocked}"; failed=1;; *) echo "${tag}: ${blocked}";; esac
    continue
  fi
  # what capabilities() says
  verdict=${judgement}; [ "${judged}" = 0 ] || { echo "FAIL: ${tag}: capabilities() is not JSON: ${caps:0:200}"; failed=1; continue; }
  case "${verdict}" in *WRONG*) echo "FAIL: ${tag}: capabilities(): ${verdict}"; failed=1; continue;; esac
  # Lucee 7.0 (parser astFromPath: 7.0.1.100 on) gives a do-while a position that 7.1 does not: the arms of an if whose body is a do { } while are exact there, so it has a listing of its own
  # (7.0.0.296 to 7.0.1.50 have an astFromPath too, but their tree has no positions: capabilities().parser says "compiler" and they have the listing of 7.1, as the engines before)
  expected="${here}/statements/expected.txt"
  series=$(jq -r 'if .parser == "astFromPath" then .lucee | split(".") | .[0:2] | join(".") else "" end' <<< "${caps}")
  [ -n "${series}" ] && [ -f "${here}/statements/expected-${series}.txt" ] && expected="${here}/statements/expected-${series}.txt"
  if diff <(printf '%s\n' "${actual}") "${expected}" > "/tmp/statements-diff.$$"; then
    echo "${tag}: ${verdict}: the decisions and the counts of the statements are the expected ones"
  else
    echo "FAIL: ${tag}: ${verdict}: the decisions differ from ${expected#${here}/} (< actual, > expected)"; head -40 "/tmp/statements-diff.$$"; failed=1
  fi
  rm -f "/tmp/statements-diff.$$"
  # the conditions (where the tested expression of a decision is) and the offsets of every span and condition: the listing of the engines that have offsets, nothing where capabilities().offsets is false
  if [ "$(tail -1 <<< "${offs}" | cut -c1-19)" != "TOTAL offsets=false" ]; then
    wantOffsets="${here}/statements/expected-offsets.txt"
    [ -f "${here}/statements/expected-offsets-${series}.txt" ] && wantOffsets="${here}/statements/expected-offsets-${series}.txt"
    if [ "${first_offsets:-1}" = 1 ] && [ "${UPDATE:-}" = 1 ] && [ "${series}" != 7.0 ]; then printf '%s\n' "${offs}" > "${here}/statements/expected-offsets.txt"; echo "statements: expected-offsets.txt rewritten from ${tag}"; first_offsets=0; fi
    if diff <(printf '%s\n' "${offs}") "${wantOffsets}" > "/tmp/statements-diff.$$"; then
      echo "${tag}: the conditions and the offsets are the expected ones ($(tail -1 <<< "${offs}"))"
    else
      echo "FAIL: ${tag}: the conditions differ from ${wantOffsets#${here}/} (< actual, > expected)"; head -40 "/tmp/statements-diff.$$"; failed=1
    fi
    rm -f "/tmp/statements-diff.$$"
  elif [ "$(tail -1 <<< "${offs}")" = "TOTAL offsets=false spans=0 conditions=0 points=0 problems=0" ]; then
    echo "${tag}: no offsets, no conditions (capabilities().offsets false)"
  else
    echo "FAIL: ${tag}: an engine without offsets gave: $(tail -3 <<< "${offs}" | cut -c1-300)"; failed=1
  fi
done
exit "${failed}"
