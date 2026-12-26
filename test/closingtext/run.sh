#!/bin/bash
# Checks the agent's closingtext patch (a literal text that starts with </ gets a line, see docs/agent.md) on a real Lucee in Docker: the pages of src/
# write the same output with it as without any agent, and the line report is expected-on.txt with it, expected-off.txt without it.
# Usage: [MODE=none|agent|off|bundle] test/closingtext/run.sh [image]   (default lucee/lucee:7.1, 5.3 or later; needs docker and the jars: gradle dist).
#   none   no agent, no recorder: what stock Lucee writes, the reference for the output (no line report)
#   agent  the agent; off   the agent with closingtext=off; bundle  the bundle (it cannot rewrite Lucee's classes: as off)
# Without MODE (and without SHARED_URL) the four run one after the other, each in a container of its own. OUTPUT_DIR keeps the reference between runs
# (test/shared/run.sh gives it, and SHARED_URL: the server already running in MODE). UPDATE=1 writes the expected files instead of comparing.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image="${1:-lucee/lucee:7.1}"
if [ -z "${MODE:-}" ]; then
  own=$(mktemp -d); trap 'rm -rf "${own}"' EXIT
  for m in none agent off bundle; do OUTPUT_DIR="${own}" MODE="${m}" bash "${BASH_SOURCE[0]}" "${image}"; done
  exit 0
fi
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")
mode="${MODE}"
out="${OUTPUT_DIR:?OUTPUT_DIR is where the output of the MODE=none run is kept}"
mkdir -p "${out}"
config=$(mktemp)
. "${repo}/test/lib/config.sh"
shared="${SHARED_URL:-}"
name="${NAME_PREFIX:-lucee-coverage-closingtext}-$$"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
port=$(shuf -i 20000-29999 -n 1)
if [ -n "${shared}" ]; then
  base="${shared}"
else
  libs="${LIBS_DIR:-${repo}/build/libs}"
  case "${mode}" in
    none) extra=() ;;
    bundle) bundle_args "${image}" "${libs}/lucee-coverage.jar" "${config}"; extra=("${BUNDLE_ARGS[@]}") ;;
    agent|off) opts=""; [ "${mode}" = agent ] || opts="=closingtext=off"
      extra=(-e "LUCEE_JAVA_OPTS=-Xmx512m -javaagent:/agent/lucee-coverage-agent.jar${opts}" -v "${libs}:/agent:ro") ;;
    *) echo "ERROR: unknown MODE ${mode}" >&2; exit 1 ;;
  esac
  docker run -d --cpus 2 --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${repo}/cfml:/var/www/cfml:ro" \
    -v "${here}:/var/www/test/closingtext:ro" "${extra[@]}" "${image}" > /dev/null
  for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
  base="http://127.0.0.1:${port}/test/closingtext/"
fi
actual=$(curl -s -m 600 "${base}run.cfm")
outputs=$(grep '^OUTPUT ' <<< "${actual}" || true)
lines=$(grep '^LINES ' <<< "${actual}" || true)
fail() { echo "${actual}"; echo "closingtext (${mode}): FAILED: $1"; exit 1; }
! grep -q '^ERROR' <<< "${actual}" || fail "a page failed"
[ "$(grep -c '^OUTPUT ' <<< "${outputs}")" = 6 ] || fail "six pages expected"
if [ "${mode}" = none ]; then
  printf '%s\n' "${outputs}" > "${out}/output.txt"
else
  [ -f "${out}/output.txt" ] || fail "no reference output: run MODE=none first"
  diff <(printf '%s\n' "${outputs}") "${out}/output.txt" || fail "the output is not the one of Lucee without the agent"
  expected="${here}/expected-off.txt"; [ "${mode}" != agent ] || expected="${here}/expected-on.txt"
  if [ "${UPDATE:-}" = 1 ]; then printf '%s\n' "${lines}" > "${expected}"; else diff <(printf '%s\n' "${lines}") "${expected}" || fail "the line report"; fi
fi
echo "PASS closingtext (${mode})"
