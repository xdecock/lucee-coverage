#!/bin/bash
# Installs the coverage bundle in a stopped CommandBox server and turns Lucee's execution log on.
# Usage: install-bundle.sh [server name or json]   (default: the server of the current directory)
# Lucee reads the log from its config at startup: run it between two server starts (the first start creates the config).
# Finds the jar next to this script's parent folder (the release zip) or in build/libs (a checkout).
#
# Lucee 6 and later keep their config in .CFConfig.json, which is merged (needs jq); Lucee 5 keeps it in
# lucee-server.xml, where an <execution-log> element is written.
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
jar="${here}/lucee-coverage.jar"
[ -f "${jar}" ] || jar="${here}/build/libs/lucee-coverage.jar"
[ -f "${jar}" ] || { echo "ERROR: lucee-coverage.jar not found in ${here} or ${here}/build/libs" >&2; exit 1; }

# ${args[@]+...}: an empty array is an unbound variable for bash older than 4.4 under set -u
args=()
[ -n "${1:-}" ] && args=("name=$1")
server_home=$(box server info ${args[@]+"${args[@]}"} property=serverHomeDirectory)
context="${server_home}/WEB-INF/lucee-server/context"
cp "${jar}" "${server_home}/WEB-INF/lucee-server/bundles/"

if [ -f "${context}/.CFConfig.json" ]; then
  command -v jq > /dev/null || { echo "ERROR: jq is needed to merge the Lucee 6 config" >&2; exit 1; }
  # Merge, don't replace: -Dlucee.base.config would drop the extensions and datasources already configured.
  merged=$(mktemp)
  jq -s '.[0] * .[1]' "${context}/.CFConfig.json" "${here}/lucee-config.json" > "${merged}"
  cp "${merged}" "${context}/.CFConfig.json"
  rm -f "${merged}"
elif [ -f "${context}/lucee-server.xml" ]; then
  xml="${context}/lucee-server.xml"
  element='<execution-log class="io.github.xdecock.luceecoverage.LineRecorder" bundle-name="io.github.xdecock.luceecoverage" enabled="true"/>'
  sed -i -e 's#<execution-log[^>]*/>##' -e "s#</cfLuceeConfiguration>#${element}</cfLuceeConfiguration>#" "${xml}"
  grep -q "io.github.xdecock.luceecoverage.LineRecorder" "${xml}" || { echo "ERROR: could not add the execution log to ${xml}" >&2; exit 1; }
else
  echo "ERROR: neither ${context}/.CFConfig.json nor lucee-server.xml found: start the server once before installing" >&2
  exit 1
fi
echo "lucee-coverage installed in ${server_home}"
