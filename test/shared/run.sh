#!/bin/bash
# The suites of the matrix that differ only by the JVM options, on ONE Lucee container per engine, the JVM restarted in place between the groups (and inside a group when a suite wants a fresh JVM):
#   none          execprobe none (boot, caps and concurrent each in a fresh JVM); closingtext (the reference output)
#   nopseudo      preagent (its runs: no agent, pseudoconstructor=off, agent for the page of before the agent and its recompile): execprobe nopseudo runs in the second
#   agent         execprobe agent; closingtext; branches/statements, filehits, per-request, branches/stale, multimapping; offsets-corpus (plain: the collecting half)
#   nofresh       execprobe nofresh
#   closingtext=off  closingtext
#   expressions   execprobe expressions; multimapping; branches/expressions (the listing of the engine kind: the engine says which); equivalence (1.5 GB); expressions-engines and offsets-corpus (collecting halves)
#   defaults=all  branches/defaults (real and walk, a JVM each: the script asks for them itself)
#   bundle        execprobe bundle; closingtext; recorder; branches; filehits; branches/stale; multimapping; engines (the collecting half)
# The suites that compare engines (engines.sh, expressions-engines.sh, offsets-corpus.sh) are cut in two: each engine exports what it produced into EXPORTS_DIR (above); the comparisons run once, in the
# Lucee 7.1 container (this one when the image is 7.1; else one more container that only compares, at the end): the analysis of the exports on 7.1, the SHA-256 of the offsets against the 7.1 ones.
# Usage: [EXPORTS_DIR=<dir>] test/shared/run.sh [image ...]   (default lucee/lucee:7.1; with several images each runs in a container of its own, one after the other, 7.1 last; EXPORTS_DIR keeps the exports for a later run; needs docker, jq and the jars: gradle dist).
# GIT_SHA=<commit>: what the manifest says when git cannot read the checkout (a `git archive`); without either, --compare refuses the exports.
# NAME_PREFIX names the container, LOGS_DIR keeps the output of each suite. Exit status 1 when a suite failed.
# How: each suite folder is a Tomcat context of its own (docBase /var/www/<suite>, context files in a mounted folder), so expandPath("/") and the Application.cfc of a suite are what they are when it has the
# server to itself; the suites get SHARED_URL (their own script then starts, waits for and removes nothing). The container runs a loop around catalina.sh with its JVM options read from a mounted file
# (/opts/current), so a restart is: new options, kill the JVM (never `catalina.sh stop`: the JVM then lingers ~70 s), the loop starts it again. Before each start the loop empties every cfclasses folder of
# Lucee (the compiled pages, web and server: the first compile of a group is a first compile) except, when the restart asks to keep, the pages of the preagent context: preagent.sh needs its four runs on one
# class cache (it asks for the restarts itself, through the exported shared_restart). What a container cannot change after creation, the execution log, is a mounted host file: the image's own configuration
# in the agent groups, the one test/lib/config.sh makes (bundle_args) in the bundle group, rewritten in place at the switch.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
# --no-compare: do not compare the exports of the engines (a later `--compare` does, on the exports of all the runs: CI runs one job per engine, then one for the comparisons)
# --compare: only compare what EXPORTS_DIR holds, in a Lucee 7.1 container; this is the sink of the fan-out, and it is strict: EXPECTED_ENGINES (default: the eight of the CI matrix) must all have exported
#   (engines, expressions and offsets), with a manifest each (git sha and jar hashes the same in all), and the 7.1 reference must be among them, or it exits 1 naming what is missing
while [ "${1:-}" = --no-compare ] || [ "${1:-}" = --compare ]; do
  if [ "$1" = --no-compare ]; then export SHARED_NO_COMPARE=1; else export SHARED_CHILD=1 SHARED_ANALYSE_ONLY=1 SHARED_COMPARE=1; set -- lucee/lucee:7.1; fi
  shift
done
images=("$@"); [ ${#images[@]} -gt 0 ] || images=(lucee/lucee:7.1)
reference=lucee/lucee:7.1   # compared as given, before pinning
[ -z "${SHARED_ANALYSE_ONLY:-}" ] || [ -n "${EXPORTS_DIR:-}" ] || { echo "ERROR: --compare needs EXPORTS_DIR" >&2; exit 1; }
if [ -z "${SHARED_CHILD:-}" ]; then
  # One run per image, the reference (7.1) last. What the engines produce for the comparisons (engines.sh, expressions-engines.sh, offsets-corpus.sh) is collected in EXPORTS_DIR by each run; the
  # comparison is done once, by the Lucee 7.1 run (its own container, when 7.1 is in the list) or, when it is not, by a Lucee 7.1 container that only compares (one more container, at the end).
  own=""; [ -n "${EXPORTS_DIR:-}" ] || { EXPORTS_DIR=$(mktemp -d); own=1; }   # EXPORTS_DIR=<dir> keeps them: a later run (another engine) then compares with them
  export EXPORTS_DIR
  rc=0; ordered=(); has_ref=""
  for i in "${images[@]}"; do [ "${i}" = "${reference}" ] && has_ref=1 || ordered+=("${i}"); done
  [ -z "${has_ref}" ] || ordered+=("${reference}")
  for i in "${ordered[@]}"; do SHARED_CHILD=1 "${BASH_SOURCE[0]}" "${i}" || rc=1; done
  [ -n "${has_ref}" ] || [ -n "${SHARED_NO_COMPARE:-}" ] || SHARED_CHILD=1 SHARED_ANALYSE_ONLY=1 "${BASH_SOURCE[0]}" "${reference}" || rc=1
  [ -z "${own}" ] || rm -rf "${EXPORTS_DIR}"
  exit "${rc}"
fi
. "${repo}/test/lib/images.sh"
image="${images[0]}"; tag=$(lucee_tag "${image}"); pinned=$(lucee_image "${image}")   # image: what the children are given (they pin it themselves); pinned: what this script runs
mkdir -p "${EXPORTS_DIR}/engines" "${EXPORTS_DIR}/expressions" "${EXPORTS_DIR}/offsets"
libs="${LIBS_DIR:-${repo}/build/libs}"
for j in lucee-coverage.jar lucee-coverage-agent.jar; do [ -f "${libs}/${j}" ] || { echo "ERROR: ${libs}/${j} not found: run gradle dist" >&2; exit 1; }; done
name="${NAME_PREFIX:-lucee-coverage-shared}-$$"
work=$(mktemp -d); mkdir -p "${work}/opts" "${work}/ctx"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -rf "${work}"' EXIT
. "${repo}/test/lib/config.sh"
. "${repo}/test/lib/lucee61.sh"
# the configuration of the bundle group (merged copy, ${work}/bundle) and of the agent groups (the image's own file, ${work}/plain), mounted from ${work}/config
bundle_args "${image}" "${libs}/lucee-coverage.jar" "${work}/bundle" || exit 1
target="${BUNDLE_ARGS[3]#*:}"; mounts=("${BUNDLE_ARGS[0]}" "${BUNDLE_ARGS[1]}")
docker create --name "${name}" "${pinned}" > /dev/null && docker cp "${name}:${target}" "${work}/plain" && docker rm -f "${name}" > /dev/null || exit 1
cp "${work}/plain" "${work}/config"; echo plain > "${work}/config_mode"
# Lucee 5 and 6 refuse two web contexts with the same configuration directory (the image's web.xml gives /opt/lucee/web/ to the servlet): the copy of web.xml that is mounted has one directory per context
docker create --name "${name}" "${pinned}" > /dev/null && docker cp "${name}:/usr/local/tomcat/conf/web.xml" "${work}/web.xml" && docker rm -f "${name}" > /dev/null || exit 1
sed -i 's#<param-value>/opt/lucee/web/</param-value>#<param-value>/opt/lucee/web/{web-context-label}/</param-value>#' "${work}/web.xml"
# one context per suite folder
declare -A folder=([branches]=branches [filehits]=filehits [per-request]=per-request [recorder]=recorder [execprobe]=execprobe [preagent]=branches/preagent [offsets-corpus]=branches/offsets-corpus
  [multimapping]=multimapping [closingtext]=closingtext [expressions]=branches/expressions [equivalence]=branches/equivalence)
for s in "${!folder[@]}"; do echo "<Context docBase=\"/var/www/${s}\"><JarScanner scanClassPath=\"false\"/></Context>" > "${work}/ctx/${s}.xml"; done
cat > "${work}/opts/loop.sh" <<'LOOP'
while :; do
  . /opts/current
  for d in $(find /opt/lucee -type d -name cfclasses); do
    if [ -f /opts/keep ]; then find "$d" -mindepth 1 -maxdepth 1 ! -name '*preagent*' -exec rm -rf {} +; else rm -rf "$d"/*; fi
  done
  catalina.sh run
done
LOOP
agent="-javaagent:/agent/lucee-coverage-agent.jar"
opts_none="-Xmx768m"; opts_nopseudo="-Xmx768m ${agent}=pseudoconstructor=off"; opts_agent="-Xmx1500m ${agent}"; opts_nofresh="-Xmx768m ${agent}=freshlabels=off"; opts_noclosing="-Xmx768m ${agent}=closingtext=off"
opts_expr="-Xmx1500m ${agent}=expressions"
echo "export LUCEE_JAVA_OPTS='${opts_none}'" > "${work}/opts/current"; echo "${opts_none}" > "${work}/cur_opts"
echo 1 > "${work}/jvms"; : > "${work}/summary"; : > "${work}/failed"; echo "1 ${SECONDS}" > "${work}/jvm_start"
port=$(shuf -i 20000-29999 -n 1); base="http://127.0.0.1:${port}"
fx=(-v "${repo}/test/branches:/checks:ro" -v "${repo}/test/branches:/fx/branches:ro" -v "${repo}/test/branches/expressions:/fx/expressions:ro" -v "${repo}/test/branches/equivalence/edge:/fx/edge:ro"
  -v "${EXPORTS_DIR}/engines:/exports:ro" -v "${EXPORTS_DIR}/expressions:/exports-expressions:ro" -v "${EXPORTS_DIR}/offsets:/exports-offsets:ro"
  -v "${repo}/test/branches:/corpus/0:ro" -v "${repo}/test/branches/statements:/corpus/1:ro" -v "${repo}/test/branches/expressions:/corpus/2:ro" -v "${repo}/test/branches/equivalence/edge:/corpus/3:ro")
suite_mounts=(); for s in "${!folder[@]}"; do suite_mounts+=(-v "${repo}/test/${folder[$s]}:/var/www/${s}:ro"); done   # an array, not an unquoted $(...): a path with spaces stays one argument
# the Maven files the image lacks (8.0: what cfdocument needs), so that Lucee does not ask Maven Central for them: test/lib/mvn-prefetch.sh
mvn_dir="${MVN_PREFETCH_DIR:-${XDG_CACHE_HOME:-${HOME}/.cache}/lucee-coverage/mvn}"; mvn_mounts=()
if folders=$("${repo}/test/lib/mvn-prefetch.sh" "${tag}" "${mvn_dir}"); then
  for d in ${folders}; do mvn_mounts+=(-v "${mvn_dir}/${d}:/opt/lucee/server/lucee-server/mvn/${d}:ro"); done
else echo "WARNING: Lucee will download the missing Maven files itself" >&2; fi
docker run -d --cpus "${SHARED_CPUS:-2}" --name "${name}" -p "127.0.0.1:${port}:8888" "${mounts[0]}" "${mounts[1]}" -v "${work}/config:${target}" \
  -v "${repo}/cfml:/var/cfml:ro" -v "${repo}/cfml:/cfml:ro" -v "${libs}:/agent:ro" -v "${work}/opts:/opts:ro" -v "${work}/ctx:/usr/local/tomcat/conf/Catalina/127.0.0.1:ro" -v "${work}/web.xml:/usr/local/tomcat/conf/web.xml:ro" "${fx[@]}" \
  "${suite_mounts[@]}" "${mvn_mounts[@]}" \
  --tmpfs /var/www/filehits/gen:exec,mode=1777 --tmpfs /var/www/multimapping/gen:exec,mode=1777 \
  --entrypoint sh "${pinned}" -c '. /opts/loop.sh' > /dev/null || exit 1
# Up: Tomcat answers. What is asked for is a static file that is not there, never "/": the ROOT context is the image's /var/www, whose index.cfm the recorder of the bundle would count, at any time
# afterwards when the first request outlives the timeout of curl (execprobe then finds more entries than it expects).
wait_up() { for _ in $(seq 90); do curl -s -o /dev/null -m 5 "${base}/not-there.txt" && return 0; sleep 1; done; echo "ERROR: the server did not come up" >&2; return 1; }

# suite LABEL FOLDER ENV... COMMAND...: one suite on the running JVM; its line goes to ${work}/summary (a file: preagent.sh calls shared_restart in a subshell)
suite() {
  local label="$1" dir="$2"; shift 2
  local log="${work}/${label}.log" t=$SECONDS verdict
  env SHARED_URL="${base}/${dir}/" "$@" > "${log}" 2>&1; local rc=$?
  local again=""
  if [ "${tag}" = 6.1 ] && lucee61_truncated_class "${log}"; then   # once, in a new JVM: the suites count what the recorder holds (test/lib/lucee61.sh)
    cat "${log}"; echo "${label}: ${LUCEE61_NOTICE}"; again=", retried"
    shared_restart "$(cat "${work}/cur_opts")" wipe force noprobe || return 1
    env SHARED_URL="${base}/${dir}/" "$@" > "${log}" 2>&1; rc=$?
  fi
  # execprobe only prints (its scenarios that need a recorder answer with an error page where there is none); the others fail on an error page too
  if [ "${rc}" = 0 ] && grep -q '^SKIP' "${log}" && ! grep -q '^PASS' "${log}"; then verdict=SKIP; elif [ "${rc}" = 0 ] && { [ "${dir}" = execprobe ] || ! grep -q 'lucee-err' "${log}"; }; then verdict=ok; else verdict=FAIL; echo 1 > "${work}/failed"; cat "${log}"; fi
  [ -n "${LOGS_DIR:-}" ] && mkdir -p "${LOGS_DIR}" && cp "${log}" "${LOGS_DIR}/${label}.log"
  printf '%-24s JVM %s  %-5s %4ss  (%s PASS%s)\n' "${label}" "$(cat "${work}/jvms")" "${verdict}" "$((SECONDS - t))" "$(grep -c '^PASS' "${log}")" "${again}" >> "${work}/summary"
}
# probe_mode MODE OPTS wipe|keep: the execution probe in one mode. Its scenarios boot (first thing a fresh JVM does), caps and concurrent each want a fresh JVM, so: a restart, boot to twice,
# a restart, caps, a restart, concurrent. Each answer is compared with test/execprobe/expected-<engine>.txt (CHECK=1, see check.cfm).
probe_mode() {
  suite "execprobe-$1" execprobe env CHECK=1 bash -c 'for set in "boot live stopped requests static force twice" caps concurrent; do
      shared_restart "$1" "$2" force noprobe || exit 1; bash "$3/test/execprobe/run.sh" "$4" "$5" $set || rc=1; done; exit ${rc:-0}' _ "$2" "$3" "${repo}" "${image}" "$1"
}
# shared_restart OPTS wipe|keep [force]: a JVM with these options (nothing when it already runs with them, unless forced); keep: the pages of preagent stay. Exported for preagent.sh,
# which asks for the restarts of its runs: a JVM started with pseudoconstructor=off is the one of execprobe nopseudo, so that probe runs in it (and keeps the pages of preagent).
shared_restart() {
  [ "$1" = "$(cat "${work}/cur_opts")" ] && [ "${3:-}" != force ] && return 0
  echo "export LUCEE_JAVA_OPTS='$1'" > "${work}/opts/current"; echo "$1" > "${work}/cur_opts"
  if [ "$2" = keep ]; then touch "${work}/opts/keep"; else rm -f "${work}/opts/keep"; fi
  docker exec "${SHARED_NAME}" pkill -TERM -f org.apache.catalina.startup.Bootstrap
  for i in $(seq 20); do docker exec "${SHARED_NAME}" pgrep -f org.apache.catalina.startup.Bootstrap > /dev/null 2>&1 || break
    [ "${i}" = 20 ] && docker exec "${SHARED_NAME}" pkill -KILL -f org.apache.catalina.startup.Bootstrap; sleep 0.5; done
  wait_up || return 1
  echo $(( $(cat "${work}/jvms") + 1 )) > "${work}/jvms"
  case "$1" in *pseudoconstructor=off*) [ "${4:-}" = noprobe ] || probe_mode nopseudo "$1" keep >&2;; esac
}
# group MODE OPTS: the probe of the mode in JVMs of its own (see probe_mode), then a new JVM for the suites of the mode
group() { probe_mode "$1" "$2" wipe; shared_restart "$2" wipe force noprobe || exit 1; }
export -f shared_restart wait_up probe_mode suite lucee61_truncated_class
export SHARED_NAME="${name}" work base repo image tag LUCEE61_NOTICE XMX=768m

total_start=$SECONDS
wait_up || exit 1
ex="${EXPORTS_DIR}"
if [ -n "${SHARED_COMPARE:-}" ]; then
  bash "${here}/exports.sh" check "${ex}" ${EXPECTED_ENGINES:-5.3 5.4 6.0 6.1 6.2 7.0 7.1 8.0} | tee "${work}/exports-check.log"
  if [ "${PIPESTATUS[0]}" != 0 ]; then echo 1 > "${work}/failed"; printf '%-24s       FAIL  (%s)\n' exports-check "$(grep -c -E '^(MISSING|MANIFEST)' "${work}/exports-check.log") problems, see above" >> "${work}/summary"; fi
fi
if [ -z "${SHARED_ANALYSE_ONLY:-}" ]; then
group none "${opts_none}"                                                         # no agent, no recorder configured
suite closingtext-none closingtext MODE=none OUTPUT_DIR="${work}/closingtext" bash "${repo}/test/closingtext/run.sh" "${image}"   # what stock Lucee writes: the reference
# preagent (the class cache of the engine, 7.0 and later: docs/agent.md) and equivalence (astFromPath with positions, 7.0.1.100 and later) are scoped to the 7.x and 8.x engines by their own headers
major=$(sed -n 's/^\([0-9]*\)\..*/\1/p' <<< "${tag}")
only7() { if [ "${major:-0}" -ge 7 ]; then "$@"; else printf '%-24s JVM %s  SKIP  (needs Lucee 7.0 or later)\n' "${2}" "$(cat "${work}/jvms")" >> "${work}/summary"; fi; }
only7 suite preagent preagent bash "${repo}/test/branches/preagent.sh" "${tag}"   # its runs: none, nopseudo (execprobe nopseudo in it), agent (on, recompile)
[ "${major:-0}" -ge 7 ] || group nopseudo "${opts_nopseudo}"   # execprobe nopseudo runs in a JVM of preagent's; where preagent is skipped it gets its own
group agent "${opts_agent}"
suite closingtext-agent closingtext MODE=agent OUTPUT_DIR="${work}/closingtext" bash "${repo}/test/closingtext/run.sh" "${image}"
suite statements-agent branches bash "${repo}/test/branches/statements.sh" "${image}"
suite filehits-agent filehits MODE=agent bash "${repo}/test/filehits/run.sh" "${image}"
suite per-request-agent per-request MODE=agent bash "${repo}/test/per-request/run.sh" "${image}"
suite stale-agent branches MODE=agent bash "${repo}/test/branches/stale.sh" "${image}"
suite multimapping-agent multimapping MODE=agent bash "${repo}/test/multimapping/run.sh" "${image}"
suite offsets-plain offsets-corpus MODES=plain COLLECT_DIR="${ex}/offsets" bash "${repo}/test/branches/offsets-corpus.sh" "${tag}"
group nofresh "${opts_nofresh}"
shared_restart "${opts_noclosing}" wipe force noprobe || exit 1
suite closingtext-off closingtext MODE=off OUTPUT_DIR="${work}/closingtext" bash "${repo}/test/closingtext/run.sh" "${image}"
group expressions "${opts_expr}"
suite multimapping-expr multimapping MODE=expressions bash "${repo}/test/multimapping/run.sh" "${image}"
suite chain-expressions branches MODE=expressions bash "${repo}/test/branches/chain.sh" "${image}"
suite notprobed-expr branches MODE=expressions bash "${repo}/test/branches/notprobed.sh" "${image}"
suite expressions expressions bash "${repo}/test/branches/expressions.sh" "${image}"
only7 suite equivalence equivalence bash "${repo}/test/branches/equivalence/run.sh" "${image}"
suite expressions-export expressions COLLECT_DIR="${ex}/expressions" bash "${repo}/test/branches/expressions-engines.sh" "${tag}"
suite offsets-expr offsets-corpus MODES=expressions COLLECT_DIR="${ex}/offsets" bash "${repo}/test/branches/offsets-corpus.sh" "${tag}"
suite defaults-all branches bash "${repo}/test/branches/defaults.sh" "${image}"
cat "${work}/bundle" > "${work}/config"; echo bundle > "${work}/config_mode"
group bundle "${opts_none}"                                                       # the execution log of the bundle, no agent
suite closingtext-bundle closingtext MODE=bundle OUTPUT_DIR="${work}/closingtext" bash "${repo}/test/closingtext/run.sh" "${image}"
suite recorder-bundle recorder bash "${repo}/test/recorder/run.sh" "${image}"
suite branches-bundle branches bash "${repo}/test/branches/run.sh" "${image}"
suite filehits-bundle filehits MODE=bundle bash "${repo}/test/filehits/run.sh" "${image}"
suite stale-bundle branches bash "${repo}/test/branches/stale.sh" "${image}"
suite chain-bundle branches MODE=bundle bash "${repo}/test/branches/chain.sh" "${image}"
suite multimapping-bundle multimapping MODE=bundle bash "${repo}/test/multimapping/run.sh" "${image}"
suite engines-export branches COLLECT_DIR="${ex}/engines" bash "${repo}/test/branches/engines.sh" "${tag}"
fi
if [ -z "${SHARED_ANALYSE_ONLY:-}" ]; then   # what this engine exported, and what it ran with
  lucee=$(curl -s -m 60 "${base}/execprobe/run.cfm?scenario=static" | jq -e -r -s 'if length == 1 then .[0].engine // "unknown" else error("not one document") end' 2> /dev/null || echo unknown)
  bash "${here}/exports.sh" write "${ex}" "${tag}" "${image}" "$(git -C "${repo}" rev-parse HEAD 2> /dev/null || echo "${GIT_SHA:-unknown}")" "${libs}/lucee-coverage-agent.jar" "${libs}/lucee-coverage.jar" "${lucee}"
fi
# the comparisons, on the Lucee 7.1 reference, of what every engine of EXPORTS_DIR exported (this container when it is the 7.1 one; the run of another engine leaves them to the 7.1 container)
if [ "${tag}" = 7.1 ] && [ -z "${SHARED_NO_COMPARE:-}" ]; then
  tags_into() { mapfile -t "$1" < <(tags_of "${@:2}"); }   # tags_into <array> <dir> <ext>: one tag per element, no word splitting
  tags_of() { for f in "$1"/*.$2; do [ -e "$f" ] && basename "${f%.$2}"; done | sort -u; }
  if [ ! -e "${ex}/offsets/7.1.plain.fixtures.txt" ]; then
    if [ -n "${SHARED_COMPARE:-}" ]; then printf '%-24s       FAIL  (no Lucee 7.1 reference in EXPORTS_DIR)\n' offsets-compare >> "${work}/summary"; echo 1 > "${work}/failed"
    else [ -z "$(tags_of "${ex}/offsets" plain.fixtures.txt)" ] || printf '%-24s       SKIP  (no Lucee 7.1 reference in EXPORTS_DIR: run 7.1 with the same EXPORTS_DIR)\n' offsets-compare >> "${work}/summary"; fi
  else tags_into t_offsets "${ex}/offsets" plain.fixtures.txt; suite offsets-compare offsets-corpus ANALYSE_DIR="${ex}/offsets" bash "${repo}/test/branches/offsets-corpus.sh" "${t_offsets[@]}"
  fi
  tags_into t_expr "${ex}/expressions" json
  if [ ${#t_expr[@]} -gt 0 ]; then
    shared_restart "${opts_expr}" wipe force noprobe
    suite expressions-engines expressions ANALYSE_DIR="${ex}/expressions" EXPORTS_MOUNT=/exports-expressions bash "${repo}/test/branches/expressions-engines.sh" "${t_expr[@]}"
  fi
  tags_into t_eng "${ex}/engines" json
  if [ ${#t_eng[@]} -gt 0 ]; then
    cat "${work}/plain" > "${work}/config"; echo plain > "${work}/config_mode"
    shared_restart "${opts_none}" wipe force noprobe
    suite engines-analysis branches ANALYSE_DIR="${ex}/engines" bash "${repo}/test/branches/engines.sh" "${t_eng[@]}"
  fi
fi
cat "${work}/summary"
failed=$(cat "${work}/failed"); echo "total $((SECONDS - total_start))s on ${image}, one container, $(cat "${work}/jvms") JVM starts: $([ -z "${failed}" ] && echo ok || echo FAILED)"
[ -z "${failed}" ]
