#!/bin/bash
# The agent on the Lucee 7.0.x builds that used to break it, one container per build, with the agent jar as it is built (no argument, no option):
#   - 7.0.0.294 to 7.0.2.97 generate a class to call every Java object from CFML (lucee.invoc.wrap.v4.*) that cannot see the agent's classes unless
#     the agent adds them to org.osgi.framework.bootdelegation (docs/agent.md): the recorder must be "ok", not "blocked";
#   - 7.0.0.294 has no astFromPath, and 7.0.0.296 to 7.0.1.50 have an astFromPath tree without usable positions: the branches of all of them come from
#     the engine's own compiler (capabilities().parser "compiler", offsets true, the only limit is try-finally-return); 7.0.1.100 and later have the AST (parser "astFromPath", with the
#     limit "ternary-spans"; every build here also has the limit "try-finally-return" and the quirks of a Lucee before 7.1.2.81). With the agent started with =expressions (test/branches/expressions.sh, run here on the image of each build that is parsed by the
#     compiler; SKIP_EXPRESSIONS=1 leaves it and statements.sh out) the decisions inside expressions are those of expressions/expected-compiler-7.0.txt;
#   - -Dlucee.dynamic.invocation=true (Lucee 7.0.2.98 on, LDEV-6107) brings the generated classes back on any build: the boot delegation must still work.
# For each build: the agent loads, capabilities() says what the engine can do (recorder ok, analysis java, partialLines, spans, offsets, branches,
# expressionsReason), the lines of Calc.cfc are recorded (the hits of its if) and branches() lists its two decisions with their counts, or none.
# Usage: test/branches/engines-70x.sh [build ...]    a build is a version, optionally followed by :<java options> (the default is the table below)
# Needs docker, curl and the agent: gradle dist. The Lucee jars are fetched from https://cdn.lucee.org (the name of a 7.0.x pre-release
# there ends in -SNAPSHOT or -RC: both are tried) and kept in $LUCEE_JARS_DIR (default ~/.cache/lucee-coverage/jars, one folder per build:
# <version>/lucee.jar; put a jar there to run offline). Every jar is checked against the SHA-256 in the table below, in the cache as well as after a download: a mismatch fails the run. A build that cannot be obtained is SKIPPED with a message, and the script still exits 0
# unless REQUIRE_ALL=1 (CI uses it only for the builds it asks for). Container and image names start with ${NAME_PREFIX:-lucee-coverage-70x}.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
. "${repo}/test/lib/images.sh"
agent="${repo}/build/libs/lucee-coverage-agent.jar"
# VERIFY_ONLY=1: only fetch the jars and check their SHA-256 (no docker, no agent); NO_DOWNLOAD=1: only the jars already in the cache (CI: the ones that were checked)
[ "${VERIFY_ONLY:-}" = 1 ] || [ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
cache="${LUCEE_JARS_DIR:-${XDG_CACHE_HOME:-${HOME}/.cache}/lucee-coverage/jars}"
prefix="${NAME_PREFIX:-lucee-coverage-70x}"
builds=("$@")
[ ${#builds[@]} -gt 0 ] || builds=(7.0.0.294 7.0.0.296 7.0.0.395 7.0.1.50 7.0.1.100 7.0.2.97 7.0.2.98 7.0.2.106:-Dlucee.dynamic.invocation=true)
mkdir -p "${cache}"
names=(); images=(); work=$(mktemp -d)
trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done; for i in "${images[@]}"; do docker rmi "$i" > /dev/null 2>&1; done; rm -rf "${work}"' EXIT

# The SHA-256 of each jar (the files of cdn.lucee.org, pre-release builds included): a jar, downloaded or already in the cache, that does not hash to this is NOT used and fails the run.
# A build that is not in the table is refused too (ALLOW_UNPINNED=1 runs it anyway, for a build being investigated). To add a build: download it once, check it, add its hash here.
declare -A SHA256=(
  [7.0.0.294-SNAPSHOT]=aaf0377abf1b8af2b4a22af5bc5d707548ab0b32dd8f1340f99737c7cf06be09
  [7.0.0.296-SNAPSHOT]=d3d676f73fac974a8ede3c9ef9c827cc1c855fd8e975810b7c63d11739ada081
  [7.0.0.297-SNAPSHOT]=9577e413f24264179f7e974ba418433e7a18011eabf0ab3f3a320447ec636fea
  [7.0.0.395]=1f94b59d68f4b114978aec0169c28d6feea037b250ee78e364c8cf87e73dd301
  [7.0.1.0-SNAPSHOT]=5e673764038939f4061365886cd3c2fd157f809fc77a3cf40dfc1b8b9c099bd7
  [7.0.1.50-SNAPSHOT]=a8e69a35935db0df2991f623ee140358a5b11933816fbb5994dee7314b79e0a1
  [7.0.1.100]=206e1b915b481b6774ded90daa7fd9b5c24c44eba47d6decc43e875349d3a668
  [7.0.2.97-SNAPSHOT]=868246afb2a6ece33ba62c6c8116f18eb0ab499d54404b2282a457997cf9572f
  [7.0.2.98-SNAPSHOT]=1eba3fc171ef1e572db86b871537ff9c1ccf39c0852d2a2a4df62d36138afba5
  [7.0.2.106]=e2bccb3989bdfbe24f2a7f58a4efef0f324ba402a2153e4279a707640bbdc878
)
# verify <folder> <jar>: 0 when the jar is the pinned one
verify() {
  local want=${SHA256[$1]:-} got
  if [ -z "${want}" ]; then
    [ "${ALLOW_UNPINNED:-}" = 1 ] && return 0
    echo "ERROR: $1 has no SHA-256 in the table of $(basename "$0"): not used (ALLOW_UNPINNED=1 to run it anyway)" >&2; return 1
  fi
  got=$(sha256sum "$2" | cut -d' ' -f1)
  [ "${got}" = "${want}" ] || { echo "ERROR: $2 has SHA-256 ${got}, expected ${want}: not used" >&2; return 1; }
}

# fetch <version>: puts the jar in the cache and prints the folder name (version plus suffix) it is in; returns 1 when it cannot be had, 2 when a jar does not match its SHA-256
fetch() {
  local v=$1 suffix dir
  for suffix in "" -SNAPSHOT -RC; do
    dir="${cache}/${v}${suffix}"
    if [ -s "${dir}/lucee.jar" ]; then verify "${v}${suffix}" "${dir}/lucee.jar" || return 2; echo "${v}${suffix}"; return 0; fi
  done
  [ "${NO_DOWNLOAD:-}" != 1 ] || return 1
  for suffix in "" -SNAPSHOT -RC; do
    dir="${cache}/${v}${suffix}"; mkdir -p "${dir}"
    if curl -sfL --retry 2 -m 600 -o "${dir}/lucee.jar.part" "https://cdn.lucee.org/lucee-${v}${suffix}.jar" && [ "$(head -c 2 "${dir}/lucee.jar.part")" = PK ]; then
      verify "${v}${suffix}" "${dir}/lucee.jar.part" || { rm -rf "${dir}"; return 2; }
      mv "${dir}/lucee.jar.part" "${dir}/lucee.jar"; echo "${v}${suffix}"; return 0
    fi
    rm -rf "${dir}"
  done
  return 1
}
wait_for() { for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:$1/" && return 0; sleep 2; done; return 1; }
# judge <port> <curl field arguments>...: verdict.cfm, on that server, judges the answer of run.cfm; prints the verdict line, fails when the page did not give one
judge() {
  local reply
  reply=$(curl -s -m 120 "http://127.0.0.1:$1/verdict.cfm?check=engine" "${@:2}")
  [[ "${reply}" =~ ^(lucee\ |WRONG\ )(.*)$'\n'VERDICT-END$ ]] || return 1
  printf '%s\n' "${BASH_REMATCH[1]}${BASH_REMATCH[2]}"
}

# the rules, by build (a table, not a version cutoff: it says which builds were looked at): branches, then the expected expressionsReason, then the parser
rule() {
  case "$1" in
    7.0.0.294|7.0.0.296|7.0.0.297|7.0.0.395|7.0.1.0|7.0.1.50) echo "true agent-not-started-with-expressions compiler";;  # the engine's compiler (no astFromPath, or one without positions)
    *) echo "true agent-not-started-with-expressions astFromPath";;                                                        # 7.0.1.100 and later
  esac
}

failed=0; ran=0; skipped=0
for build in "${builds[@]}"; do
  version=${build%%:*}; options=""; [ "${build}" = "${version}" ] || options=${build#*:}
  label="${version}${options:+ ${options}}"
  folder=$(fetch "${version}"); frc=$?
  if [ "${frc}" = 2 ]; then echo "FAIL: ${label}: the jar does not match its pinned SHA-256 (or the build is not pinned)"; failed=1; continue; fi
  [ "${frc}" = 0 ] || {
    echo "SKIPPED ${label}: the jar is not in ${cache}/${version}[-SNAPSHOT|-RC]/lucee.jar and cannot be fetched from cdn.lucee.org"
    skipped=$((skipped + 1)); [ "${REQUIRE_ALL:-}" = 1 ] && failed=1; continue
  }
  if [ "${VERIFY_ONLY:-}" = 1 ]; then echo "verified ${label}: ${folder}"; ran=$((ran + 1)); continue; fi
  image="${prefix}-img-$$:${folder,,}"; images+=("${image}")
  ctx="${work}/${folder}"; mkdir -p "${ctx}"; ln "${cache}/${folder}/lucee.jar" "${ctx}/lucee.jar" 2> /dev/null || cp "${cache}/${folder}/lucee.jar" "${ctx}/lucee.jar"
  # a 7.0.x image carries the patch of its own build and a config: the jar replaces the engine, so those go
  printf 'FROM %s\nRUN rm -rf /opt/lucee/server/lucee-server/patches/* /opt/lucee/server/lucee-server/felix-cache /opt/lucee/server/lucee-server/context/.CFConfig.json\nCOPY lucee.jar /usr/local/tomcat/lucee/lucee.jar\n' "$(lucee_image 7.0)" \
    | docker build -q -t "${image}" -f - "${ctx}" > /dev/null || { echo "FAIL: ${label}: the image did not build"; failed=1; continue; }
  rm -rf "${ctx}"
  name="${prefix}-$$-${#names[@]}"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1)
  docker run -d --name "${name}" -p "127.0.0.1:${port}:8888" -e LUCEE_JAVA_OPTS="-Xmx768m -javaagent:/agent/lucee-coverage-agent.jar ${options}" \
    -v "$(dirname "${agent}"):/agent:ro" -v "${repo}/cfml:/cfml:ro" -v "${here}:/var/www:ro" "${image}" > /dev/null
  wait_for "${port}" || { echo "FAIL: ${label}: the server did not start"; failed=1; continue; }
  page=$(curl -s -m 180 "http://127.0.0.1:${port}/engines-70x/run.cfm")
  ran=$((ran + 1))
  read -r branches reason parser <<< "$(rule "${version}")"
  verdict=$(judge "${port}" --data-urlencode "page=${page}" --data-urlencode "branches=${branches}" --data-urlencode "reason=${reason}" --data-urlencode "version=${version}" --data-urlencode "parser=${parser}") \
    || verdict="WRONG the page could not be judged"
  docker rm -f "${name}" > /dev/null
  case "${verdict}" in
    *WRONG*) echo "FAIL: ${label}: ${verdict}"; echo "      page: ${page:0:600}"; failed=1;;
    *) echo "ok    ${label}: ${verdict}: the agent loads, the recorder is ok, the page is recorded, branches=${branches}, parser=${parser}"
       # the builds that parse with the compiler, on the image just built: the decisions of the statements (statements.sh: the listing of 7.1) and, with the agent
       # started with =expressions (another JVM), the decisions inside expressions (expressions.sh)
       if [ "${parser}" = compiler ] && [ -z "${options}" ] && [ "${SKIP_EXPRESSIONS:-}" != 1 ]; then
         NAME_PREFIX="${prefix}-st" bash "${here}/statements.sh" "${image}" || { echo "FAIL: ${label}: statements.sh"; failed=1; }
         NAME_PREFIX="${prefix}-expr" bash "${here}/expressions.sh" "${image}" || { echo "FAIL: ${label}: expressions.sh"; failed=1; }
       fi
       # per-request coverage, on every build: 7.0.0.294 to 297 give the page context no usable getMethod() (Requests.holderOf)
       if [ -z "${options}" ] && [ "${SKIP_PER_REQUEST:-}" != 1 ]; then
         NAME_PREFIX="${prefix}-pr" bash "${repo}/test/per-request/run.sh" "${image}" || { echo "FAIL: ${label}: per-request/run.sh"; failed=1; }
       fi;;
  esac
done
echo "engines-70x: ${ran} run, ${skipped} skipped"
[ "${ran}" -gt 0 ] || { echo "engines-70x: nothing ran"; [ "${REQUIRE_ALL:-}" = 1 ] && failed=1; }
exit "${failed}"
