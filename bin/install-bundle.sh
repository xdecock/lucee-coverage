#!/bin/bash
# Installs the coverage bundle in a stopped CommandBox server and turns Lucee's execution log on.
# Usage: install-bundle.sh [server name or json]   (default: the server of the current directory)
# Lucee reads the log from its config at startup: run it between two server starts (the first start creates the config).
# Finds the jar next to this script's parent folder (the release zip) or in build/libs (a checkout).
set -euo pipefail
here=$(cd "$(dirname "$0")/.." && pwd)
jar="${here}/lucee-coverage.jar"
[ -f "${jar}" ] || jar="${here}/build/libs/lucee-coverage.jar"
[ -f "${jar}" ] || { echo "ERROR: lucee-coverage.jar not found in ${here} or ${here}/build/libs" >&2; exit 1; }

args=()
[ -n "${1:-}" ] && args=("name=$1")
server_home=$(box server info "${args[@]}" property=serverHomeDirectory)
cp "${jar}" "${server_home}/WEB-INF/lucee-server/bundles/"
lucee_config="${server_home}/WEB-INF/lucee-server/context/.CFConfig.json"
[ -f "${lucee_config}" ] || { echo "ERROR: ${lucee_config} not found: start the server once before installing" >&2; exit 1; }
# Merge, don't replace: -Dlucee.base.config would drop the extensions and datasources already configured.
merged=$(mktemp)
jq -s '.[0] * .[1]' "${lucee_config}" "${here}/lucee-config.json" > "${merged}"
cp "${merged}" "${lucee_config}"
rm -f "${merged}"
echo "lucee-coverage installed in ${server_home}"
