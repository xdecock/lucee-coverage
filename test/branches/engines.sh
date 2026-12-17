#!/bin/bash
# The same fixtures on every engine: each records them and exports offsets.json (Coverage.report with offsets), then a
# Lucee 7.1 analyses each export against the sources (the join of docs/branch-coverage-design.md) and the decisions
# and arm counts must be the ones of expected.txt, whatever engine recorded them.
# Usage: test/branches/engines.sh [lucee/lucee tag ...]   (default: 5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0; needs docker, python3 and the jar: gradle dist)
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
jar="${repo}/build/libs/lucee-coverage.jar"
[ -f "${jar}" ] || { echo "ERROR: ${jar} not found: run gradle dist" >&2; exit 1; }
tags=("$@")
[ ${#tags[@]} -gt 0 ] || tags=(5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0)
work=$(mktemp -d)
names=()
cleanup() { for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done; rm -rf "${work}"; }
trap cleanup EXIT

wait_for() { for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:$1/" && return 0; sleep 2; done; return 1; }
start() { # start <name> <image> <extra docker args...>: prints the port
  local name=$1 image=$2; shift 2
  local port; port=$(shuf -i 20000-29999 -n 1)
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "$@" "${image}" > /dev/null && echo "${port}"
}

# Installs the bundle and the execution log in a started container, like bin/install-bundle.sh does for CommandBox.
install_bundle() {
  local name=$1 ctx=/opt/lucee/server/lucee-server/context
  docker cp "${jar}" "${name}:/opt/lucee/server/lucee-server/bundles/lucee-coverage.jar" || return 1
  if docker exec "${name}" test -f "${ctx}/.CFConfig.json"; then
    docker cp "${name}:${ctx}/.CFConfig.json" "${work}/cfconfig.json" || return 1
    python3 - "${work}/cfconfig.json" "${repo}/lucee-config.json" <<'PY' || return 1
import json, sys
config = json.load(open(sys.argv[1])); config.update(json.load(open(sys.argv[2])))
json.dump(config, open(sys.argv[1], "w"))
PY
    docker cp "${work}/cfconfig.json" "${name}:${ctx}/.CFConfig.json"
  elif docker exec "${name}" test -f "${ctx}/lucee-server.xml"; then
    docker cp "${name}:${ctx}/lucee-server.xml" "${work}/lucee-server.xml" || return 1
    element='<execution-log class="io.github.xdecock.luceecoverage.LineRecorder" bundle-name="io.github.xdecock.luceecoverage" enabled="true"/>'
    sed -i -e 's#<execution-log[^>]*/>##' -e "s#</cfLuceeConfiguration>#${element}</cfLuceeConfiguration>#" "${work}/lucee-server.xml"
    grep -q LineRecorder "${work}/lucee-server.xml" || return 1
    docker cp "${work}/lucee-server.xml" "${name}:${ctx}/lucee-server.xml"
  else
    echo "no Lucee config found in ${name}" >&2; return 1
  fi
}

failed=0
declare -A exported
for tag in "${tags[@]}"; do
  name="branches-${tag//[^0-9a-z]/-}-$$"; names+=("${name}") # not inside start(): it runs in a subshell
  printf '%-6s ' "${tag}"
  port=$(start "${name}" "lucee/lucee:${tag}") && wait_for "${port}" || { echo "FAIL: did not start"; failed=1; continue; }
  install_bundle "${name}" && docker restart "${name}" > /dev/null && wait_for "${port}" || { echo "FAIL: could not install the bundle"; failed=1; continue; }
  version=$(curl -s -m 60 "http://127.0.0.1:${port}/export.cfm" -o "${work}/${tag}.json" -w '%{http_code}')
  if [ "${version}" != 200 ] || ! python3 -c "import json,sys; json.load(open(sys.argv[1]))" "${work}/${tag}.json" 2> /dev/null; then
    echo "FAIL: the export answered HTTP ${version}"; head -c 600 "${work}/${tag}.json"; echo; failed=1; continue
  fi
  exported[${tag}]=$(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['lucee'])" "${work}/${tag}.json")
  echo "exported (Lucee ${exported[${tag}]})"
  docker rm -f "${name}" > /dev/null
done

echo "--- analysing the exports on Lucee 7.1"
name="branches-analyser-$$"; names+=("${name}")
port=$(start "${name}" lucee/lucee:7.1 -v "${work}:/exports:ro") && wait_for "${port}" || { echo "FAIL: the analyser did not start"; exit 1; }
for tag in "${tags[@]}"; do
  [ -n "${exported[${tag}]:-}" ] || continue
  actual=$(curl -s -m 120 "http://127.0.0.1:${port}/join.cfm?export=/exports/${tag}.json")
  if diff <(echo "${actual}") "${here}/expected.txt" > "${work}/${tag}.diff"; then
    printf '%-6s Lucee %-14s the decisions and counts are the expected ones\n' "${tag}" "${exported[${tag}]}"
  else
    printf '%-6s Lucee %-14s FAIL (< analysed, > expected)\n' "${tag}" "${exported[${tag}]}"; cat "${work}/${tag}.diff"; failed=1
  fi
done
exit "${failed}"
