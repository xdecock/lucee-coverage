#!/bin/bash
# Checks the branches inside expressions (ternary, && and ||, ?:) that the Java agent started with the "expressions" argument
# counts, in Docker: expressions/expected.txt lists them for fixtures called with known arguments.
# Usage: [UPDATE=1] test/branches/expressions.sh [image ...]   (default lucee/lucee:5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0; needs docker, curl, jq and the agent: gradle dist)
# Lucee 7.1 and 8.0 give exactly expected.txt (and expected-api.txt). The others have a listing of their own, found by what the engine says it is
# (run.cfm?engine=1, from capabilities()), never by a version cutoff in this script:
#  - limits has "ternary-spans" (Lucee 7.0.x before 7.1.2.130, LDEV-5977: the AST has no alternate of its own for a ternary): their ternaries carry
#    no spans and the statements whose ternary holds && / || / ?: are reported as not measured, the safe answer: expected-ternary-spans.txt;
#  - parser "compiler" (Lucee 5.3 to 7.0.0.295, which have no astFromPath, and 7.0.0.296 to 7.0.1.50, whose astFromPath tree has no usable positions: the sources
#    are parsed by the engine's compiler, see docs/java-analysis.md; a version is never tested here, the engine says it): the decisions are
#    those of 7.1 except the statements that carry the jumps of a try with a finally, which are not measured (a return in the try of a
#    try / finally has one more jump there than on 7.1), and the fixtures an engine cannot run (a static access, ::, is parsed by Lucee 6.1 and
#    later, and to a Java class by 6.2 and later: the decision of such a function says reached=0 there). 5.3, 5.4 and 6.0 give the same
#    listing: expected-compiler-pre-6.1.txt, 6.1: expected-compiler-6.1.txt, 6.2: expected-compiler-6.2.txt, 7.0: expected-compiler-7.0.txt (the compiled code of
#    7.0.0.294, 296, 297, 395, 7.0.1.0 and 7.0.1.50 has the same jumps: engines-70x.sh runs it on those builds, given as the image it built); the API answers: expected-api-compiler.txt.
# SHARED_URL (with a trailing /): a server already running with =expressions and test/branches/expressions as its folder (test/shared/run.sh): the pages are asked of it (one JVM for all of them).
# UPDATE=1 rewrites the expected files of each kind of engine from the first image of that kind: read the diff before committing it.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
agent="${repo}/build/libs/lucee-coverage-agent.jar"
[ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
images=("$@"); [ ${#images[@]} -gt 0 ] || images=(lucee/lucee:7.1 lucee/lucee:8.0)
names=(); trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done' EXIT
work=$(mktemp -d); trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done; rm -rf "${work}"' EXIT
failed=0; declare -A updated

# fetch <image> <outfile> <page>...: the pages in one container, in order; the answer of the first goes to <outfile>, of the next ones to <outfile>.1 ...
# (the pages that record the fixtures need a JVM each: the API is asked in a container of its own, before and after measure())
fetch() {
  local image=$1 out=$2 name port i=0 base; shift 2
  if [ -n "${SHARED_URL:-}" ]; then base="${SHARED_URL}"; else
  name="${NAME_PREFIX:-lucee-coverage-expressions}-$$-${#names[@]}"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1)
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -e LUCEE_JAVA_OPTS="-Xmx512m -javaagent:/agent/lucee-coverage-agent.jar=expressions" \
    -v "$(dirname "${agent}"):/agent:ro" -v "${repo}/cfml:/cfml:ro" -v "${here}/expressions:/var/www:ro" -v "${here}:/checks:ro" "${image}" > /dev/null
  for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
  base="http://127.0.0.1:${port}/"
  fi
  for page in "$@"; do
    curl -s -m 200 "${base}${page}" -o "$([ "${i}" = 0 ] && echo "${out}" || echo "${out}.${i}")"; i=$((i + 1))
  done
  [ -n "${SHARED_URL:-}" ] || docker rm -f "${name}" > /dev/null
}
message() { sed -n '/>Message</,/<\/td>/p' "$1" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300; }

for image in "${images[@]}"; do
  tag="${image##*:}"; w="${work}/${tag}"
  # one JVM answers the engine, the listing and the API (the API twice: before and after measure(), see api.cfm)
  fetch "${image}" "${w}.engine" "run.cfm?engine=1" "run.cfm"; mv "${w}.engine.1" "${w}.run"
  fetch "${image}" "${w}.api" "api.cfm"
  fetch "${image}" "${w}.apiAfter" "api.cfm?after=measure"
  if ! jq -e -s 'length == 1' "${w}.engine" > /dev/null 2>&1; then
    echo "FAIL: ${image}: the engine did not answer: $(message "${w}.engine")"; failed=1; continue
  fi
  if grep -q 'lucee-err' "${w}.run" "${w}.api" "${w}.apiAfter"; then
    echo "FAIL: ${image}: the page failed: $(message "$(grep -l lucee-err "${w}.run" "${w}.api" "${w}.apiAfter" | head -1)")"; failed=1; continue
  fi
  # what the engine says it is decides which listing is the expected one
  read -r suffix apiSuffix kind <<< "$(jq -r '
    if (has("parser") and (.limits | type) == "array") | not then error("the engine does not say its parser and limits")
    elif .parser == "compiler" then "-compiler-" + (if .series == "5.3" or .series == "5.4" or .series == "6.0" then "pre-6.1" else .series end) + " -compiler compiler"
    elif .limits | index("ternary-spans") then "-ternary-spans -ternary-spans ternary-spans"
    else "- - exact" end' "${w}.engine")"
  [ "${suffix}" = "-" ] && suffix="" && apiSuffix=""
  expectedListing="${here}/expressions/expected${suffix}.txt"; expectedApi="${here}/expressions/expected-api${apiSuffix}.txt"
  # the listing and the API are read as the old script did: the shell drops the trailing newlines
  actual=$(cat "${w}.run"); api=$(cat "${w}.api"); apiAfter=$(cat "${w}.apiAfter")
  if [ "${UPDATE:-}" = 1 ] && [ -z "${updated[${kind}-${suffix}]:-}" ]; then
    updated["${kind}-${suffix}"]=1
    printf '%s\n' "${actual}" > "${expectedListing}"; printf '%s\n' "${api}" > "${expectedApi}"
    echo "expressions: ${expectedListing#${here}/} and ${expectedApi#${here}/} rewritten from ${image}"
  fi
  first=0
  if [ "${api}" != "${apiAfter}" ]; then
    echo "FAIL: ${image}: the API answers differently after measure() and analyzeBranches()"; diff <(printf '%s\n' "${api}") <(printf '%s\n' "${apiAfter}") | head -20; failed=1
  fi
  if [ "${UPDATE:-}" = 1 ] && [ "${image}" = "${images[0]}" ]; then printf '%s\n' "${api}" > "${expectedApi}"; fi
  if ! diff <(printf '%s\n' "${api}") "${expectedApi}" > /tmp/expressions-api-diff.$$; then
    echo "FAIL: ${image}: the API answers are not ${expectedApi#${here}/expressions/}"; head -40 /tmp/expressions-api-diff.$$; failed=1
  fi
  rm -f /tmp/expressions-api-diff.$$
  if diff <(printf '%s\n' "${actual}") "${expectedListing}" > /tmp/expressions-diff.$$; then
    echo "${image}: the branches inside expressions are the expected ones${suffix:+ (limit ternary-spans: ${expectedListing#${here}/expressions/})}"
  else
    echo "FAIL: ${image}"; head -40 /tmp/expressions-diff.$$; failed=1
  fi
  rm -f /tmp/expressions-diff.$$
done
exit "${failed}"
