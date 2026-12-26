#!/bin/bash
# Runs the execution probe (cfml/ExecQuirks.cfc) on an engine image and prints what it found, in Docker: one container, the pages of run.cfm.
# Usage: test/execprobe/run.sh <image> <mode> <scenario>...   mode: agent | expressions (agent with =expressions) | nopseudo (agent with =pseudoconstructor=off) | nofresh (agent with =freshlabels=off) | bundle | none (no recorder)
#   e.g. test/execprobe/run.sh lucee/lucee:7.1 agent boot live stopped
# SHARED_URL=http://host:port/<folder>/ asks a server already running in that mode (test/shared/run.sh) instead of starting a container (the image and the mode are then only printed).
# CHECK=1 compares the answers with test/execprobe/expected-<engine major.minor>.txt (check.cfm, on the same server: the quirk words, the probe's answers, no timings), RECORD=1 writes them there; a mode and its
# scenarios "boot" "caps" and "concurrent" want a fresh JVM each (boot first in the list, caps and concurrent alone).
# Needs docker, curl, jq and the jars of gradle dist. The container is named ${NAME_PREFIX:-lucee-coverage-execprobe}-$$ and removed on exit.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
image=$1; mode=$2; shift 2
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
name="${NAME_PREFIX:-lucee-coverage-execprobe}-$$"
config=$(mktemp)
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -f "${config}"' EXIT
port=$(shuf -i 20000-29999 -n 1)
args=()
base="${SHARED_URL:-http://127.0.0.1:${port}/}"
[ -n "${SHARED_URL:-}" ] || case "${mode}" in
  agent|expressions|nopseudo|nofresh)
    opt="-javaagent:/agent/lucee-coverage-agent.jar"; [ "${mode}" = expressions ] && opt="${opt}=expressions"; [ "${mode}" = nopseudo ] && opt="${opt}=pseudoconstructor=off"; [ "${mode}" = nofresh ] && opt="${opt}=freshlabels=off"
    args=(-e "LUCEE_JAVA_OPTS=-Xmx512m ${opt}" -v "${repo}/build/libs:/agent:ro") ;;
  bundle)
    . "${repo}/test/lib/config.sh"; bundle_args "${image}" "${repo}/build/libs/lucee-coverage.jar" "${config}"; args=("${BUNDLE_ARGS[@]}") ;;
  none) ;;
  *) echo "unknown mode ${mode}" >&2; exit 1 ;;
esac
if [ -z "${SHARED_URL:-}" ]; then
docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "${args[@]}" "${image}" > /dev/null
for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
fi
answers() {
  for s in "$@"; do
    echo "== ${image} ${mode} ${s}"
    # the whole answer is kept first: jq eats the start of a page that is not JSON, and a `|| cat` after it would print only the rest
    local body json
    body=$(curl -s -m 300 "${base}run.cfm?scenario=${s}")
    if json=$(jq . 2> /dev/null <<< "${body}"); then printf '%s\n' "${json}"; else printf '%s\n' "${body}"; fi
  done
}
# check_answers: the answers (stdin) are compared with expected-<series>.txt by check.cfm, on the server that gave them; with RECORD=1 the page gives back the new file, written here
check_answers() {
  local reply status head file sections
  reply=$(curl -s -m 300 -H 'Content-Type: text/plain; charset=utf-8' --data-binary @- "${base}check.cfm$([ "${RECORD:-}" = 1 ] && echo '?record=1')")
  # what the page says, between its first and last marker: anything else (an error page, a cut answer) is a failure
  if [[ ! "${reply}" =~ CHECK-EXIT\ ([01])$'\n'(.*)CHECK-END$ ]]; then
    echo "execprobe check: the check page did not answer: $(sed 's/<[^>]*>//g' <<< "${reply}" | tr -s ' \t\n' ' ' | cut -c1-300)"; return 1
  fi
  status=${BASH_REMATCH[1]}; reply=${BASH_REMATCH[2]}
  if [[ "${reply}" =~ ^CHECK-FILE\ (expected-[0-9]+\.[0-9]+\.txt)\ ([0-9]+)$'\n' ]]; then
    file=${BASH_REMATCH[1]}; sections=${BASH_REMATCH[2]}
    printf '%s' "${reply#*$'\n'}" > "${here}/${file}"
    echo "execprobe: ${sections} sections recorded in test/execprobe/${file}"
  else
    printf '%s' "${reply}"
  fi
  return "${status}"
}
if [ "${CHECK:-}" = 1 ] || [ "${RECORD:-}" = 1 ]; then
  out=$(answers "$@"); printf '%s\n' "${out}"
  check_answers <<< "${out}"
else
  answers "$@"
fi
