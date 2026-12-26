#!/bin/bash
# Installs the release in a fresh Lucee, runs the fixture app and checks the reports.
# Usage: [MODE=bundle|agent] test/integration.sh <unzipped release dir>   (needs box and jq; CI runs it in a CommandBox image)
# MODE=bundle (default) installs the OSGi bundle; MODE=agent starts the server with -javaagent and no Lucee configuration;
# MODE=agent-include is the agent told to instrument only the fixtures' src folder (the vendor folder must not be).
set -euo pipefail
dist=$(cd "${1:?usage: integration.sh <unzipped release dir>}" && pwd)
here=$(cd "$(dirname "$0")" && pwd)
. "${here}/lib/lucee61.sh"
if [[ "${LUCEE_ENGINE:-}" = lucee@6.1* ]] && [ -z "${LUCEE61_ATTEMPT:-}" ]; then   # a second run, only for Lucee's own bug (lib/lucee61.sh)
  seen=$(mktemp)
  LUCEE61_ATTEMPT=1 bash "$0" "$@" 2>&1 | tee "${seen}" && exit 0
  lucee61_truncated_class "${seen}" || exit 1
  echo "integration: ${LUCEE61_NOTICE}"
  LUCEE61_ATTEMPT=2 exec bash "$0" "$@"
fi
out="${here}/out"
rm -rf "${out}" && mkdir -p "${out}"
export LUCEE_COVERAGE_HOME="${dist}"
cd "${here}/fixtures"

# TestBox is installed (and patched) before the first start so that both scenarios share one server.
testbox_version="${TESTBOX_VERSION:-7.2.2}"
box install testbox@"${testbox_version}" --force > "${out}/testbox-install.log" 2>&1
# What ForgeBox served is checked, not trusted: `box install` also pulls TestBox's own dependencies (cbstreams, cbMockData, globber) by version range, so the zip alone cannot pin it.
# The pin is the SHA-256 of test/lib/tree-hash.sh over the installed testbox/ folder (names and contents, symlinks and their targets). A mismatch fails the run: look at what changed,
# then update the hash on purpose. Another TestBox version needs its own hash in TESTBOX_TREE_SHA256 (the error below prints it).
# This detects a change of what is measured with; it does not sandbox the install: `box install` has already run, with the packages' own install scripts, when it is checked.
. "${here}/lib/tree-hash.sh"
case "${testbox_version}" in 7.2.2) testbox_pin="d4c9cb39be764c6829fc5c31e9d8dafcefc5012be67b0b692e0e2ae14be0ce28";; *) testbox_pin="";; esac
testbox_pin="${TESTBOX_TREE_SHA256:-${testbox_pin}}"
[ -n "${testbox_pin}" ] || { echo "ERROR: no SHA-256 pinned for TestBox ${testbox_version}: set TESTBOX_TREE_SHA256 (this is what it would be: $(tree_sha256 testbox))" >&2; exit 1; }
testbox_got=$(tree_sha256 testbox)
[ "${testbox_got}" = "${testbox_pin}" ] || { echo "ERROR: the installed TestBox ${testbox_version} hashes to ${testbox_got}, pinned ${testbox_pin}: not used" >&2; exit 1; }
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
