#!/bin/bash
# Installs the coverage bundle in a stopped CommandBox server and turns Lucee's execution log on.
# Usage: install-bundle.sh [--uninstall] [server name or json]   (default: the server of the current directory)
# Lucee reads the log from its config at startup: run it between two server starts (the first start creates the config).
# Finds the jar next to this script's parent folder (the release zip) or in build/libs (a checkout).
#
# Lucee 6 and later keep their config in .CFConfig.json, which is merged (needs jq); Lucee 5 keeps it in
# lucee-server.xml, where an <execution-log> element is written.
#
# A config file is never rewritten without a copy of it next to it (<file>.bak-<UTC timestamp>), and what the script did is printed. A server that
# already has an execution log (Lucee's own console one, a debugging one) has it replaced by the recorder's: the script says so.
# --uninstall takes the recorder's execution log out of the current config (backed up first) and puts back the execution log of the newest backup
# that does not itself hold the recorder, if it had one. Nothing else is taken from a backup: what changed since the install stays. The jar is
# removed last. The config files are written into, not replaced: they keep their owner and permissions.
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
class="io.github.xdecock.luceecoverage.LineRecorder"
uninstall=0
if [ "${1:-}" = "--uninstall" ]; then uninstall=1; shift; fi
jar="${here}/lucee-coverage.jar"
[ -f "${jar}" ] || jar="${here}/build/libs/lucee-coverage.jar"
if [ "${uninstall}" = 0 ]; then
  [ -f "${jar}" ] || { echo "ERROR: lucee-coverage.jar not found in ${here} or ${here}/build/libs" >&2; exit 1; }
fi

# ${args[@]+...}: an empty array is an unbound variable for bash older than 4.4 under set -u
args=()
[ -n "${1:-}" ] && args=("name=$1")
server_home=$(box server info ${args[@]+"${args[@]}"} property=serverHomeDirectory)
context="${server_home}/WEB-INF/lucee-server/context"
bundles="${server_home}/WEB-INF/lucee-server/bundles"

# backup <file>: copies it to <file>.bak-<UTC timestamp> (a counter when that name is taken) and says where
backup() {
  local f=$1 b n=1
  b="${f}.bak-$(date -u +%Y%m%dT%H%M%SZ)"
  while [ -e "${b}" ]; do b="${f}.bak-$(date -u +%Y%m%dT%H%M%SZ)-${n}"; n=$((n+1)); done
  cp -p "${f}" "${b}"
  echo "backup of ${f}: ${b}"
}
# holds_recorder <file>: whether its execution log is the recorder's (a .json file that cannot be read counts as holding it)
holds_recorder() {
  case "$1" in
    *.json*) ! jq -e --arg c "${class}" '.executionLog.class != $c' "$1" > /dev/null 2>&1 ;;
    *) grep -q "${class}" "$1" ;;
  esac
}
# newest_clean_backup <file>: the newest <file>.bak-* that does not hold the recorder (timestamps sort as text)
newest_clean_backup() {
  local LC_ALL=C list i
  list=("$1".bak-*) # a glob, sorted: the path may hold spaces
  for ((i = ${#list[@]} - 1; i >= 0; i--)); do
    [ -f "${list[i]}" ] || continue
    holds_recorder "${list[i]}" || { echo "${list[i]}"; return 0; }
  done
  return 1
}

if [ "${uninstall}" = 1 ]; then
  for cfg in "${context}/.CFConfig.json" "${context}/lucee-server.xml"; do
    [ -f "${cfg}" ] || continue
    grep -q "${class}" "${cfg}" || { echo "${cfg}: no recorder in it, left as it is"; continue; }
    b=$(newest_clean_backup "${cfg}") || b=""
    if [ "${cfg##*.}" = json ]; then
      command -v jq > /dev/null || { echo "ERROR: jq is needed to edit ${cfg}" >&2; exit 1; }
      ours=$(jq --arg c "${class}" '.executionLog.class == $c' "${cfg}")
      [ "${ours}" = true ] || { echo "${cfg}: the execution log is not the recorder's, left as it is"; continue; }
      previous=null
      [ -z "${b}" ] || previous=$(jq -c '.executionLog' "${b}")
      new=$(mktemp)
      jq --argjson p "${previous}" 'if $p == null then del(.executionLog) else .executionLog = $p end' "${cfg}" > "${new}"
      backup "${cfg}"
      cat "${new}" > "${cfg}"; rm -f "${new}"
      if [ "${previous}" = null ]; then echo "removed only the executionLog entry of the recorder from ${cfg}"
      else echo "put back the executionLog of ${b} in ${cfg}"; fi
    else
      element='<execution-log[^>]*(/>|>[[:space:]]*</execution-log>)'
      current=$(grep -oE "${element}" "${cfg}" | grep -F "${class}" | head -n 1) || current=""
      [ -n "${current}" ] || { echo "ERROR: ${cfg} names the recorder in a shape this script does not rewrite: edit it by hand" >&2; exit 1; }
      previous=""
      if [ -n "${b}" ] && grep -q '<execution-log' "${b}"; then
        previous=$(grep -oE "${element}" "${b}" | head -n 1) || previous=""
        [ -n "${previous}" ] || { echo "ERROR: the execution-log element of ${b} has a shape this script does not rewrite: edit ${cfg} by hand" >&2; exit 1; }
      fi
      content=$(cat "${cfg}"; printf x); content=${content%x}
      backup "${cfg}"
      printf '%s' "${content%%"${current}"*}${previous}${content#*"${current}"}" > "${cfg}"
      if [ -z "${previous}" ]; then echo "removed only the execution-log element of the recorder from ${cfg}"
      else echo "put back the execution-log element of ${b} in ${cfg}"; fi
    fi
  done
  # last: when a config could not be put back (the script stopped above), the jar it names is still there
  rm -f "${bundles}/lucee-coverage.jar" && echo "removed ${bundles}/lucee-coverage.jar"
  echo "lucee-coverage uninstalled from ${server_home}"
  exit 0
fi

cp "${jar}" "${bundles}/"
echo "copied ${jar} to ${bundles}/"

if [ -f "${context}/.CFConfig.json" ]; then
  command -v jq > /dev/null || { echo "ERROR: jq is needed to merge the Lucee 6 config" >&2; exit 1; }
  cfg="${context}/.CFConfig.json"
  existing=$(jq -c '.executionLog // empty' "${cfg}")
  if [ -n "${existing}" ] && ! grep -qF "${class}" <<< "${existing}"; then
    echo "WARNING: ${cfg} already has an execution log, it is replaced by the recorder's: ${existing}" >&2
  fi
  # Merge, don't replace: -Dlucee.base.config would drop the extensions and datasources already configured.
  merged=$(mktemp)
  jq -s '.[0] * .[1]' "${cfg}" "${here}/lucee-config.json" > "${merged}"
  # an object replaces a different one key by key: the arguments of a previous execution log would stay in the merge, so the entry is set whole
  jq --slurpfile n "${here}/lucee-config.json" '.executionLog = $n[0].executionLog' "${merged}" > "${merged}.2" && mv "${merged}.2" "${merged}"
  backup "${cfg}"
  cp "${merged}" "${cfg}"
  rm -f "${merged}"
  echo "merged ${here}/lucee-config.json into ${cfg}"
elif [ -f "${context}/lucee-server.xml" ]; then
  xml="${context}/lucee-server.xml"
  element="<execution-log class=\"${class}\" bundle-name=\"io.github.xdecock.luceecoverage\" enabled=\"true\"/>"
  new=$(mktemp)
  sed -e 's#<execution-log[^>]*/>##' -e "s#</cfLuceeConfiguration>#${element}</cfLuceeConfiguration>#" "${xml}" > "${new}"
  grep -q "${class}" "${new}" || { rm -f "${new}"; echo "ERROR: could not add the execution log to ${xml}: file left as it is" >&2; exit 1; }
  # an <execution-log> that is not a self-closing element (with children) is not removed by the line above: two logs would be configured
  if [ "$(grep -o '<execution-log' "${new}" | wc -l)" != 1 ]; then
    rm -f "${new}"; echo "ERROR: ${xml} has an execution-log element of a shape this script does not rewrite: edit it by hand; file left as it is" >&2; exit 1
  fi
  old=$(grep -o '<execution-log[^>]*/>' "${xml}" | grep -vF "${class}" || true)
  [ -z "${old}" ] || echo "WARNING: ${xml} already has an execution log, it is replaced by the recorder's: ${old}" >&2
  backup "${xml}"
  cp "${new}" "${xml}"; rm -f "${new}"
  echo "wrote the recorder's execution-log element into ${xml}"
else
  echo "ERROR: neither ${context}/.CFConfig.json nor lucee-server.xml found: start the server once before installing" >&2
  exit 1
fi
echo "lucee-coverage installed in ${server_home}"
