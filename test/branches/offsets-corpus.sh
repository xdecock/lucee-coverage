#!/bin/bash
# The offsets of the spans and conditions on a corpus of real sources, on every engine from Lucee 5.3 (the engines before 7.0.0.296 parse with their own
# compiler, the others with astFromPath): for every span and condition of every decision the text sliced from the source by the offsets must be the text
# under line:column (offsetcheck.cfm), and the SHA-256 of all the offsets of a file must be the one the reference engine (7.1) gives, whatever engine parsed it.
# The corpus is made of the folders of this repository (the fixtures, the statements, the expressions, the edge cases: always) and, when TESTBOX_DIR is the
# ABSOLUTE path of a checkout of TestBox (a folder that holds "system"), of its sources too: about 160 files; CI has no checkout of it and runs the first ones.
# Two modes, each with its own hash: "plain" (the agent without arguments: the conditions of the decisions of the statements) and "expressions" (the agent started
# with =expressions: the spans of the branches inside expressions too; an engine before 7.0.0.296 leaves out the statements that carry the jumps of a try / finally
# there, see expressions.sh, so a file with one can differ from the reference: it is reported, not hidden). MODES="plain" runs one of them.
# Usage: [TESTBOX_DIR=/abs/path/to/testbox] [MODES="plain expressions"] test/branches/offsets-corpus.sh [tag ...]   (default: 5.3 6.2 7.1 8.0; REFERENCE=7.1 is the engine the others are compared with)
# test/shared/run.sh does the two halves apart: SHARED_URL=<url of test/branches/offsets-corpus on a running engine started with the agent (plain, or =expressions with MODES=expressions) and the
# four folders of the corpora as /corpus/0..3> COLLECT_DIR=<dir> test/branches/offsets-corpus.sh <tag> only collects (<dir>/<tag>.<mode>.<label>.txt); ANALYSE_DIR=<dir> test/branches/offsets-corpus.sh <tag> ...
# only compares the files of <dir> (the reference engine's among them).
# Needs docker, curl and the agent: gradle dist (the comparison runs in offsets-corpus/compare.cfm on a Lucee 7.1, also with ANALYSE_DIR). Prints, per corpus and engine, the counts and the hash, and each file that differs or is missing. A file that differs is compared
# row by row (offsets-corpus/compare.cfm): the difference is explained only by what the two engines declare (limits, quirks, astQuirks of capabilities(), carried by the export), else it fails.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
. "${repo}/test/lib/images.sh"
agent="${repo}/build/libs/lucee-coverage-agent.jar"
[ -n "${ANALYSE_DIR:-}" ] || [ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
reference="${REFERENCE:-7.1}"
tags=("$@"); [ ${#tags[@]} -gt 0 ] || tags=(5.3 6.2 7.1 8.0)
[ -n "${COLLECT_DIR:-}" ] || printf "%s\n" "${tags[@]}" | grep -qx "${reference}" || tags=("${reference}" "${tags[@]}")
# corpora: <label>|<root folder>|<source folder under it>
corpora=("fixtures|${here}|src" "statements|${here}/statements|src" "expressions|${here}/expressions|src" "edge|${here}/equivalence/edge|system")
if [ -n "${TESTBOX_DIR:-}" ]; then
  case "${TESTBOX_DIR}" in /*) ;; *) echo "ERROR: TESTBOX_DIR must be an absolute path" >&2; exit 1;; esac
  [ -d "${TESTBOX_DIR}/system" ] || { echo "ERROR: ${TESTBOX_DIR}/system not found" >&2; exit 1; }
  corpora+=("testbox|${TESTBOX_DIR}|system")
fi
modes=(${MODES:-plain expressions})
names=(); keep="${COLLECT_DIR:-${ANALYSE_DIR:-}}"
if [ -n "${keep}" ]; then work="${keep}"; mkdir -p "${work}"; else work=$(mktemp -d); fi
trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done; [ -n "${keep}" ] || rm -rf "${work}"' EXIT
failed=0
for mode in "${modes[@]}"; do
[ -z "${ANALYSE_DIR:-}" ] || break
for tag in "${tags[@]}"; do
  agentArg=""; [ "${mode}" = plain ] || agentArg="=${mode}"
  if [ -n "${SHARED_URL:-}" ]; then base="${SHARED_URL}"; else
  name="${NAME_PREFIX:-lucee-coverage-offsets}-${tag//[^0-9a-z]/-}-${mode}-$$"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1)
  mounts=(); i=0
  for c in "${corpora[@]}"; do IFS='|' read -r label root src <<< "${c}"; mounts+=(-v "${root}:/corpus/${i}:ro"); i=$((i + 1)); done
  docker run -d --cpus "${SHARED_CPUS:-2}" --name "${name}" -p "127.0.0.1:${port}:8888" -e LUCEE_JAVA_OPTS="-Xmx1500m -javaagent:/agent/lucee-coverage-agent.jar${agentArg}" \
    -v "$(dirname "${agent}"):/agent:ro" -v "${repo}/cfml:/cfml:ro" -v "${here}/offsets-corpus:/var/www:ro" -v "${here}:/checks:ro" "${mounts[@]}" "$(lucee_image "lucee/lucee:${tag}")" > /dev/null
  for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
  base="http://127.0.0.1:${port}/"
  fi
  i=0
  for c in "${corpora[@]}"; do
    IFS='|' read -r label root src <<< "${c}"
    curl -s -m 900 "${base}run.cfm?i=${i}&src=${src}" -o "${work}/${tag}.${mode}.${label}.txt"
    i=$((i + 1))
  done
  [ -n "${SHARED_URL:-}" ] || docker rm -f "${name}" > /dev/null
done
done
[ -z "${COLLECT_DIR:-}" ] || exit 0
# the comparison: offsets-corpus/compare.cfm, on the shared server that has <dir> as /exports-offsets (or EXPORTS_MOUNT), else on a Lucee 7.1 of its own with <dir> as /exports
if [ -n "${SHARED_URL:-}" ] && [ -n "${ANALYSE_DIR:-}" ]; then base="${SHARED_URL}"; mounted="${EXPORTS_MOUNT:-/exports-offsets}"
else
  name="${NAME_PREFIX:-lucee-coverage-offsets}-compare-$$"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1); base="http://127.0.0.1:${port}/"; mounted=/exports
  mounts=(); i=0
  for c in "${corpora[@]}"; do IFS='|' read -r label root src <<< "${c}"; mounts+=(-v "${root}:/corpus/${i}:ro"); i=$((i + 1)); done
  docker run -d --cpus "${SHARED_CPUS:-2}" --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${here}/offsets-corpus:/var/www:ro" -v "${here}:/checks:ro" \
    -v "$(cd "${work}" && pwd):/exports:ro" "${mounts[@]}" "$(lucee_image 7.1)" > /dev/null
  for _ in $(seq 90); do curl -s -o /dev/null -m 5 "${base}" && break; sleep 2; done
fi
roots=""; i=0
for c in "${corpora[@]}"; do IFS='|' read -r label root src <<< "${c}"; roots="${roots:+${roots},}${label}=/corpus/${i}"; i=$((i + 1)); done
report=$(curl -s -m 600 -G "${base}compare.cfm" --data-urlencode "exports=${mounted}" --data-urlencode "ref=${reference}" --data-urlencode "modes=${modes[*]}" --data-urlencode "roots=${roots}" --data-urlencode "tags=${tags[*]}")
# the last line says what the comparison found; without it the page did not finish
status=${report##*$'\n'}
if [[ "${status}" =~ ^COMPARE-EXIT\ ([01])$ ]]; then
  [ "${report}" = "${status}" ] || printf '%s\n' "${report%$'\n'*}"
  [ "${BASH_REMATCH[1]}" = 0 ] || failed=1
else
  echo "FAIL: the comparison did not answer: $(sed 's/<[^>]*>//g' <<< "${report}" | tr -s ' \t\n' ' ' | cut -c1-600)"; failed=1
fi
exit "${failed}"
