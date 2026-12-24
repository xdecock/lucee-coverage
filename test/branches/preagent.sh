#!/bin/bash
# The "not-instrumented" rule for a page compiled before the agent (Lucee's class cache keeps it), on Lucee 7.1 by default: four runs on one class cache,
# without the agent (it compiles the pages), with the agent, with the agent started with pseudoconstructor=off, and with the agent again for the recompile
# (the last one rewrites a cached class): a page whose only statements are in a static block is not-instrumented, then recompile() and a new class
# initialisation give its static lines real hits. A component that has nothing but
# statements outside its functions or in a static block is not-instrumented for the first agent (it logs them, the cached class does not) and is nothing to report for the
# second one (it never logs them); a component with nothing Lucee logs (an import, an empty static block, an empty function) is never reported.
# With SHARED_URL (a server already running, test/shared/run.sh) no container is started: run() asks the exported shared_restart function for a JVM with the options of that run,
# wiping the compiled pages before the first run only (the class cache must stay from one run to the next).
# Usage: test/branches/preagent.sh [lucee tag ...]   (default 7.1; needs docker and the agent: gradle dist)
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
agent="${repo}/build/libs/lucee-coverage-agent.jar"
[ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
tags=("$@"); [ ${#tags[@]} -gt 0 ] || tags=(7.1)
expected_on='pseudoConstructorLogged=true
PseudoOnly: lines [] not measured: line 1 not-instrumented
TagOnly: lines [] not measured: line 1 not-instrumented
Func: lines [] not measured: line 1 not-instrumented
Hollow: lines []
StaticOnly: lines [] not measured: line 1 not-instrumented'
expected_off='pseudoConstructorLogged=false
PseudoOnly: lines []
TagOnly: lines []
Func: lines [] not measured: line 1 not-instrumented
Hollow: lines []
StaticOnly: lines []'
expected_recompile='before recompile: lines [] not measured: line 1 not-instrumented
recompiled=true
after recompile: lines [4=1 5=1]'
names=(); volumes=()
trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done; for v in "${volumes[@]}"; do docker volume rm "$v" > /dev/null 2>&1; done' EXIT
failed=0
run() { # run <tag> <agent options or "none"> <query> <wipe|keep: the compiled pages before this run> -> the page
  local name="${NAME_PREFIX:-lucee-coverage-preagent}-$$-${#names[@]}" port opts out
  opts="-Xmx${XMX:-512m}"; [ "$2" = none ] || opts="${opts} -javaagent:/agent/lucee-coverage-agent.jar$2"
  if [ -n "${SHARED_URL:-}" ]; then
    shared_restart "${opts}" "$4" || return 1
    out=$(curl -s -m 120 "${SHARED_URL}run.cfm$3")
  else
  names+=("${name}"); port=$(shuf -i 20000-29999 -n 1)
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -e LUCEE_JAVA_OPTS="${opts}" -v "${volume}:/opt/lucee/server/lucee-server/context/cfclasses" \
    -v "$(dirname "${agent}"):/agent:ro" -v "${repo}/cfml:/cfml:ro" -v "${here}/preagent:/var/www:ro" "lucee/lucee:$1" > /dev/null
  for _ in $(seq 60); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
  out=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm$3")
  docker rm -f "${name}" > /dev/null
  fi
  if grep -q 'lucee-err' <<< "${out}"; then
    echo "FAIL: the page failed: $(sed -n '/>Message</,/<\/td>/p' <<< "${out}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)" >&2; return 1
  fi
  printf '%s' "${out}"
}
for tag in "${tags[@]}"; do
  volume="${NAME_PREFIX:-lucee-coverage-preagent}-$$-${tag}"; volumes+=("${volume}")
  # the volume keeps the class cache of Lucee from one run to the next
  [ -n "${SHARED_URL:-}" ] || docker volume create "${volume}" > /dev/null
  first=$(run "${tag}" none "?phase=compile" wipe) || { failed=1; continue; }
  [ "${first}" = compiled ] || { echo "FAIL: ${tag}: the pages were not compiled without the agent: ${first:0:200}"; failed=1; continue; }
  off=$(run "${tag}" "=pseudoconstructor=off" "" keep) || { failed=1; continue; }
  on=$(run "${tag}" "" "" keep) || { failed=1; continue; }
  # the runs with the plain agent are consecutive (on, then recompile): a shared server then keeps one JVM for both; neither changes the class cache, except the last
  # last: it recompiles StaticOnly, so the class cache no longer holds the page compiled before the agent
  rec=$(run "${tag}" "" "?phase=recompile" keep) || { failed=1; continue; }
  diff <(printf '%s\n' "${on}") <(printf '%s\n' "${expected_on}") > "/tmp/preagent-diff.$$" || { echo "FAIL: ${tag}: with the agent (< actual, > expected)"; cat "/tmp/preagent-diff.$$"; failed=1; continue; }
  diff <(printf '%s\n' "${off}") <(printf '%s\n' "${expected_off}") > "/tmp/preagent-diff.$$" || { echo "FAIL: ${tag}: with pseudoconstructor=off (< actual, > expected)"; cat "/tmp/preagent-diff.$$"; failed=1; continue; }
  diff <(printf '%s\n' "${rec}") <(printf '%s\n' "${expected_recompile}") > "/tmp/preagent-diff.$$" || { echo "FAIL: ${tag}: recompile of a page compiled before the agent (< actual, > expected)"; cat "/tmp/preagent-diff.$$"; failed=1; continue; }
  echo "${tag}: a page compiled before the agent is not-instrumented when it has a statement the agent logs, and only then"
done
rm -f "/tmp/preagent-diff.$$"
exit "${failed}"
