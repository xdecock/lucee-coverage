#!/bin/bash
# Installs the release in a fresh Lucee, runs the fixture app and checks the reports.
# Usage: [MODE=bundle|agent] test/integration.sh <unzipped release dir>   (needs box and jq; CI runs it in a CommandBox image)
# MODE=bundle (default) installs the OSGi bundle; MODE=agent starts the server with -javaagent and no Lucee configuration;
# MODE=agent-include is the agent told to instrument only the fixtures' src folder (the vendor folder must not be).
set -euo pipefail
dist=$(cd "${1:?usage: integration.sh <unzipped release dir>}" && pwd)
here=$(cd "$(dirname "$0")" && pwd)
out="${here}/out"
rm -rf "${out}" && mkdir -p "${out}"
export LUCEE_COVERAGE_HOME="${dist}"
cd "${here}/fixtures"

# TestBox is installed (and patched) before the first start so that both scenarios share one server.
box install testbox@"${TESTBOX_VERSION:-7.2.2}" --force > "${out}/testbox-install.log" 2>&1
bash "${dist}/bin/patch-testbox.sh" testbox

server=(name=lucee-coverage-test cfengine="${LUCEE_ENGINE:-lucee@6.2.3}" openbrowser=false trayEnable=false port=8123)
if [ "${MODE:-bundle}" = agent ] || [ "${MODE:-bundle}" = agent-include ]; then
  # Nothing is installed in the server: the agent turns the execution log on by itself.
  agent="-javaagent:${dist}/lucee-coverage-agent.jar"
  [ "${MODE}" = agent-include ] && agent="${agent}=include=${here}/fixtures/src"
  server+=("jvmArgs=${agent}")
else
  # The first start creates the server config the bundle is merged into; the log is read at startup.
  box server start "${server[@]}" > "${out}/start1.log" 2>&1
  box server stop name=lucee-coverage-test > /dev/null
  bash "${dist}/bin/install-bundle.sh" lucee-coverage-test
fi
box server start "${server[@]}" > "${out}/start2.log" 2>&1
trap 'box server stop name=lucee-coverage-test > /dev/null 2>&1 || true' EXIT

status=$(curl -s -m 300 -o "${out}/response.json" -w '%{http_code}' "http://127.0.0.1:8123/run.cfm?outputDir=${out}/coverage")
if [ "${status}" != "200" ]; then
  echo "ERROR: run.cfm answered HTTP ${status}:"; cat "${out}/response.json"; exit 1
fi
MODE="${MODE:-bundle}" bash "${here}/check.sh" "${out}"

if [ "${SKIP_TESTBOX:-}" = 1 ]; then
  echo "--- TestBox generator: skipped (SKIP_TESTBOX=1)"
  exit 0
fi
echo "--- TestBox generator"
status=$(curl -s -m 300 -o "${out}/testbox.txt" -w '%{http_code}' "http://127.0.0.1:8123/testbox.cfm?outputDir=${out}/testbox-coverage")
if [ "${status}" != "200" ]; then
  echo "ERROR: testbox.cfm answered HTTP ${status}:"; cat "${out}/testbox.txt"; exit 1
fi
bash "${here}/check-testbox.sh" "${out}"
