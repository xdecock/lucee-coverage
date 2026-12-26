#!/bin/bash
# Proves that the Java analysis (BranchAnalysis) gives the answers of the CFML one (Decisions, Branches, Expressions, Spans,
# StringExpressions: the reference) on a Lucee 7.0.1.100+ (astFromPath with positions) in Docker with the agent started with "expressions": compare.cfm measures every
# file of a corpus, analyses it with both, and prints one line per file, DIFFERENT with both answers when they are not the same.
# SHARED_URL (with a trailing /): a server already running with =expressions, 1 GB and the /fx mounts of this script (test/shared/run.sh): the corpora are asked of that one JVM.
# Usage: test/branches/equivalence/run.sh [image] [testbox-dir]   (needs docker and the agent: gradle dist; the optional directory is a
# checkout that holds a "system" folder of .cfc/.cfm files, a bigger corpus). Exit status 1 when any file differs.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../../.." && pwd)
image="${1:-lucee/lucee:7.1}"
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
tb="${2:-}"
agent="${repo}/build/libs/lucee-coverage-agent.jar"
[ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
corpora=(branches expressions edge cr traits astquirks); [ -z "${tb}" ] || corpora+=(testbox)
if [ -n "${CORPORA:-}" ]; then corpora=(${CORPORA}); else corpora+=("branches&nsc=1"); fi # e.g. CORPORA="traits astquirks": only those
names=(); trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done' EXIT
failed=0
for corpus in "${corpora[@]}"; do
  if [ -n "${SHARED_URL:-}" ]; then base="${SHARED_URL}"; else
  name="${NAME_PREFIX:-lucee-coverage-equivalence}-$$-${#names[@]}"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1); base="http://127.0.0.1:${port}/"
  mounts=(-v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" -v "${repo}/test/branches:/fx/branches:ro" -v "${repo}/test/branches/expressions:/fx/expressions:ro" -v "${here}/edge:/fx/edge:ro" -v "$(dirname "${agent}"):/agent:ro")
  [ -z "${tb}" ] || mounts+=(-v "${tb}:/fx/tb:ro")
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -e LUCEE_JAVA_OPTS="-Xmx1g -javaagent:/agent/lucee-coverage-agent.jar=expressions" "${mounts[@]}" "${image}" > /dev/null
  for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
  fi
  page=$(curl -s -m 800 "${base}compare.cfm?corpus=${corpus}&timing=1")
  [ -n "${SHARED_URL:-}" ] || docker rm -f "${name}" > /dev/null
  if grep -q 'lucee-err' <<< "${page}"; then echo "FAIL ${corpus}: a page failed: $(sed -n '/>Message</,/<\/td>/p' <<< "${page}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)"; failed=1; continue; fi
  grep -E 'DIFFERENT|^cfml:|^java:|^unanalysed|^skipped' <<< "${page}" | cut -c1-1500 || true
  grep -E '^(SUMMARY|TIMING)' <<< "${page}"
  grep -q 'different=0$' <<< "$(grep ^SUMMARY <<< "${page}")" || failed=1
done
exit "${failed}"
