#!/bin/bash
# The fixtures of expressions/ on every engine: each runs with the agent (-javaagent=expressions), records them and exports offsets.json
# with the counts of the jumps, then a Lucee 7.1 analyses each export against the sources: the branches inside expressions must be
# the ones of expressions/expected.txt on 7.1 and later; on the engines before, whose compiled try is not the one 7.1's parse models (see docs/agent.md), the
# statements that have it are left out, and what is listed must still be the expected figures (on 5.3 to 6.1, or the figures of the engine's own expected-compiler listing)
# (the analysis needs the parser of 7.0.0.296+, the counting does not).
# expressions.sh runs the analysis in each engine itself (Lucee 5.3 to 7.0.0.295 parse with their compiler); this one checks that what an engine exports is counted right.
# test/shared/run.sh does the two halves apart, as engines.sh does (SHARED_URL of test/branches/expressions on a running engine started with the agent =expressions and COLLECT_DIR to
# export; SHARED_URL of the same folder on a Lucee 7.1 with the agent =expressions and <dir> as /exports, and ANALYSE_DIR, to analyse).
# Usage: test/branches/expressions-engines.sh [lucee/lucee tag ...]   (default: 5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0; needs docker and the agent: gradle dist)
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
. "${repo}/test/lib/images.sh"
agent="${repo}/build/libs/lucee-coverage-agent.jar"
[ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
tags=("$@")
[ ${#tags[@]} -gt 0 ] || tags=(5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0)
collect="${COLLECT_DIR:-}"; analyse="${ANALYSE_DIR:-}"
if [ -n "${collect}${analyse}" ]; then work="${collect:-${analyse}}"; mkdir -p "${work}"; else work=$(mktemp -d); fi
names=()
cleanup() { for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done; [ -n "${collect}${analyse}" ] || rm -rf "${work}"; }
trap cleanup EXIT

# the Lucee version an export says; a file that is not one JSON document with a "lucee" gives an error and nothing
lucee_version() { jq -r -s 'if length == 1 then .[0].lucee // error("no \"lucee\" in the export") else error("not one JSON document") end' "$1"; }
wait_for() { for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:$1/" && return 0; sleep 2; done; return 1; }
start() { # start <name> <image> <extra docker args...>: prints the port
  local name=$1 image=$2; shift 2
  local port; port=$(shuf -i 20000-29999 -n 1)
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${here}/expressions:/var/www:ro" -v "${here}:/checks:ro" "$@" "${image}" > /dev/null && echo "${port}"
}

failed=0
declare -A exported
for tag in "${tags[@]}"; do
  if [ -n "${analyse}" ]; then exported[${tag}]=$(lucee_version "${work}/${tag}.json") || { printf '%-6s FAIL: the export %s.json cannot be read\n' "${tag}" "${tag}"; failed=1; }; continue; fi
  printf '%-6s ' "${tag}"
  if [ -n "${SHARED_URL:-}" ]; then base="${SHARED_URL}"; else
  name="expressions-${tag//[^0-9a-z]/-}-$$"; names+=("${name}")
  port=$(start "${name}" "$(lucee_image "lucee/lucee:${tag}")" -e LUCEE_JAVA_OPTS="-Xmx512m -javaagent:/agent/lucee-coverage-agent.jar=expressions" -v "$(dirname "${agent}"):/agent:ro") && wait_for "${port}" \
    || { echo "FAIL: did not start"; failed=1; continue; }
  base="http://127.0.0.1:${port}/"
  fi
  code=$(curl -s -m 120 "${base}export.cfm" -o "${work}/${tag}.json" -w '%{http_code}')
  if [ "${code}" != 200 ] || ! jq -e -s 'length == 1' "${work}/${tag}.json" > /dev/null 2>&1; then
    echo "FAIL: the export answered HTTP ${code}: $(sed -n '/>Message</,/<\/td>/p' "${work}/${tag}.json" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)"; failed=1; continue
  fi
  exported[${tag}]=$(lucee_version "${work}/${tag}.json") || { echo "FAIL: the export cannot be read"; failed=1; continue; }
  jumps=$(jq '[.files[] | .jumps // [] | length] | add // 0' "${work}/${tag}.json")
  echo "exported (Lucee ${exported[${tag}]}, ${jumps} jumps counted)"
  [ -n "${SHARED_URL:-}" ] || docker rm -f "${name}" > /dev/null
done
[ -z "${collect}" ] || exit "${failed}"

echo "--- analysing the exports on Lucee 7.1"
if [ -n "${analyse}" ]; then abase="${SHARED_URL}"; else
name="expressions-analyser-$$"; names+=("${name}")
port=$(start "${name}" "$(lucee_image 7.1)" -e LUCEE_JAVA_OPTS="-Xmx512m -javaagent:/agent/lucee-coverage-agent.jar=expressions" -v "$(dirname "${agent}"):/agent:ro" -v "${work}:/exports:ro") && wait_for "${port}" || { echo "FAIL: the analyser did not start"; exit 1; }
abase="http://127.0.0.1:${port}/"
fi
for tag in "${tags[@]}"; do
  [ -n "${exported[${tag}]:-}" ] || continue
  actual=$(curl -s -m 120 "${abase}join.cfm?export=${EXPORTS_MOUNT:-/exports}/${tag}.json")
  if grep -q 'lucee-err' <<< "${actual}"; then
    printf '%-6s Lucee %-14s FAIL: the analysis failed: %s\n' "${tag}" "${exported[${tag}]}" "$(sed -n '/>Message</,/<\/td>/p' <<< "${actual}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)"; failed=1; continue
  fi
  if diff <(echo "${actual}") "${here}/expressions/expected.txt" > "${work}/${tag}.diff"; then
    printf '%-6s Lucee %-14s the branches inside expressions are the expected ones\n' "${tag}" "${exported[${tag}]}"
    continue
  fi
  # Not the same listing: that is fine for an engine whose compiled code has jumps the model does not know (a statement with
  # one is left out, see docs/agent.md), but never with another figure: every decision it lists must be in expected.txt as is (see below for 5.3 to 6.1).
  tagged() { awk '/^== /{file=$2} /^(ternary|and|or|elvis) line /{print file " " $0}' "$1" | LC_ALL=C sort; } # a decision with its file
  echo "${actual}" > "${work}/${tag}.txt"
  # (a function of StaticAccess.cfc that the engine cannot run, a static access before Lucee 6.1 / 6.2, was not executed: its decision says reached=0, which is a fact, not a figure)
  # Lucee 5.3 to 6.1 do not give all the figures of 7.1 (Lucee 5 throws on what a left side of ?: throws; a static access to a Java class fails before 6.2): there a figure may also be the
  # one recorded for that engine in its own listing, expected-compiler-<series>.txt (what expressions.sh checks in the engine). Exact lines, each as many times as the listing that has it most.
  allowed=$(tagged "${here}/expressions/expected.txt"); listings="expressions/expected.txt"
  series=$(cut -d. -f1,2 <<< "${exported[${tag}]}")
  case "${series}" in
    5.3|5.4|6.0|6.1)
      own="expressions/expected-compiler-${series}.txt"
      [ -f "${here}/${own}" ] || { printf '%-6s Lucee %-14s FAIL: no %s\n' "${tag}" "${exported[${tag}]}" "${own}"; failed=1; continue; }
      allowed=$(LC_ALL=C comm <(printf '%s\n' "${allowed}") <(tagged "${here}/${own}") | sed 's/^\t*//'); listings="${listings} or ${own}" ;;
  esac
  wrong=$(LC_ALL=C comm -23 <(tagged "${work}/${tag}.txt") <(printf '%s\n' "${allowed}") | grep -v '^src/StaticAccess.cfc .* reached=0 ' || true)
  found=$(tagged "${work}/${tag}.txt" | wc -l); total=$(tagged "${here}/expressions/expected.txt" | wc -l)
  if [ -n "${wrong}" ]; then
    printf '%-6s Lucee %-14s FAIL: figures of the export %s.json that are not in %s:\n%s\n' "${tag}" "${exported[${tag}]}" "${tag}" "${listings}" "${wrong}" | head -20; failed=1
  elif [ "${found}" -eq 0 ]; then
    printf '%-6s Lucee %-14s FAIL: nothing measured\n' "${tag}" "${exported[${tag}]}"; failed=1
  else
    printf '%-6s Lucee %-14s %s of %s decisions measured, none with another figure, the others left out\n' "${tag}" "${exported[${tag}]}" "${found}" "${total}"
  fi
done
exit "${failed}"
