#!/bin/bash
# bin/install-bundle.sh on sample server homes in a temp dir (box is a stub on PATH): a backup before every rewrite, the warning when an existing
# execution log is replaced, --uninstall restoring the newest backup (or removing only the recorder's entry when there is none).
# Usage: test/install-bundle/run.sh   (needs bash, jq)
set -uo pipefail
repo=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d); trap 'rm -rf "${work}"' EXIT
fail=0
ok() { echo "  ok   $1"; }
ko() { echo "  FAIL $1"; fail=1; }
check() { if eval "$2"; then ok "$1"; else ko "$1"; fi; }

# a release-like layout: bin/install-bundle.sh, lucee-coverage.jar, lucee-config.json
mkdir -p "${work}/rel/bin" "${work}/stub"
cp "${repo}/bin/install-bundle.sh" "${work}/rel/bin/"; cp "${repo}/lucee-config.json" "${work}/rel/"; echo jar > "${work}/rel/lucee-coverage.jar"
cat > "${work}/stub/box" <<STUB
#!/bin/bash
echo "\${SERVER_HOME}"
STUB
chmod +x "${work}/stub/box"
install() { SERVER_HOME="$1" PATH="${work}/stub:${PATH}" bash "${work}/rel/bin/install-bundle.sh" "${@:2}" 2>&1; }
newhome() { h="${work}/$1"; mkdir -p "${h}/WEB-INF/lucee-server/context" "${h}/WEB-INF/lucee-server/bundles"; ctx="${h}/WEB-INF/lucee-server/context"; }

echo "== Lucee 6 (.CFConfig.json) with a console execution log of the user"
newhome j1
echo '{"datasources":{"db":{"class":"x"}},"executionLog":{"class":"lucee.runtime.engine.ConsoleExecutionLog","enabled":true,"arguments":{"unit":"milli"}}}' > "${ctx}/.CFConfig.json"
orig=$(cat "${ctx}/.CFConfig.json")
out=$(install "${h}")
check "the jar is copied" '[ -f "${h}/WEB-INF/lucee-server/bundles/lucee-coverage.jar" ]'
check "a backup .bak-<UTC timestamp> is written, with the original content" '[ "$(cat "${ctx}"/.CFConfig.json.bak-[0-9]*Z)" = "${orig}" ]'
check "it says where the backup is" 'grep -q "backup of .*\.CFConfig\.json\.bak-" <<< "${out}"'
check "it warns that an execution log is replaced" 'grep -q "WARNING: .*already has an execution log" <<< "${out}"'
check "the recorder is configured" '[ "$(jq -r .executionLog.class "${ctx}/.CFConfig.json")" = io.github.xdecock.luceecoverage.LineRecorder ]'
check "the other settings are kept" '[ "$(jq -r .datasources.db.class "${ctx}/.CFConfig.json")" = x ]'
out=$(install "${h}")
check "a second install does not warn (the log is ours)" '! grep -q WARNING <<< "${out}"'
check "a second install makes a second backup, none overwritten" '[ "$(ls "${ctx}"/.CFConfig.json.bak-* | wc -l)" = 2 ]'
out=$(install "${h}" --uninstall)
check "uninstall puts back the execution log of the newest backup without the recorder" '[ "$(jq -S . "${ctx}/.CFConfig.json")" = "$(jq -S . <<< "${orig}")" ]'
check "uninstall removes the jar" '[ ! -e "${h}/WEB-INF/lucee-server/bundles/lucee-coverage.jar" ]'

echo "== Lucee 6, no execution log, backups deleted: uninstall removes only the entry"
newhome j2
echo '{"datasources":{"db":{"class":"x"}}}' > "${ctx}/.CFConfig.json"
install "${h}" > /dev/null; rm -f "${ctx}"/.CFConfig.json.bak-*
out=$(install "${h}" --uninstall)
check "the recorder's entry is gone, the rest stays" '[ "$(jq -c . "${ctx}/.CFConfig.json")" = "{\"datasources\":{\"db\":{\"class\":\"x\"}}}" ]'
check "it says what it did" 'grep -q "removed only the executionLog entry" <<< "${out}"'
echo "== an executionLog of another class is not removed without a backup"
newhome j3
echo '{"executionLog":{"class":"other.Log","note":"io.github.xdecock.luceecoverage.LineRecorder"}}' > "${ctx}/.CFConfig.json"
install "${h}" --uninstall > /dev/null
check "left alone" '[ "$(jq -r .executionLog.class "${ctx}/.CFConfig.json")" = other.Log ]'

echo "== Lucee 5 (lucee-server.xml) with a user execution log"
newhome x1
printf '<cfLuceeConfiguration><execution-log class="my.Log" enabled="true"/><other/></cfLuceeConfiguration>\n' > "${ctx}/lucee-server.xml"
orig=$(cat "${ctx}/lucee-server.xml")
out=$(install "${h}")
check "a backup of the xml holds the original" '[ "$(cat "${ctx}"/lucee-server.xml.bak-[0-9]*Z)" = "${orig}" ]'
check "the warning shows the replaced element" 'grep -q "WARNING: .*my.Log" <<< "${out}"'
check "the recorder is the only execution log" '[ "$(grep -o "<execution-log" "${ctx}/lucee-server.xml" | wc -l)" = 1 ] && grep -q LineRecorder "${ctx}/lucee-server.xml"'
check "the rest of the file is kept" 'grep -q "<other/>" "${ctx}/lucee-server.xml"'
install "${h}" --uninstall > /dev/null
check "uninstall puts the xml's execution log back, once" '[ "$(cat "${ctx}/lucee-server.xml")" = "<cfLuceeConfiguration><other/><execution-log class=\"my.Log\" enabled=\"true\"/></cfLuceeConfiguration>" ]'
echo "== an execution-log element with children is refused, nothing written"
newhome x2
printf '<cfLuceeConfiguration><execution-log class="my.Log"><argument name="a" value="b"/></execution-log></cfLuceeConfiguration>\n' > "${ctx}/lucee-server.xml"
before=$(cat "${ctx}/lucee-server.xml")
out=$(install "${h}"); rc=$?
check "refused with a message" '[ "${rc}" != 0 ] && grep -q "shape this script does not rewrite" <<< "${out}"'
check "file and backups untouched" '[ "$(cat "${ctx}/lucee-server.xml")" = "${before}" ] && ! ls "${ctx}"/lucee-server.xml.bak-* > /dev/null 2>&1'
echo "== Lucee 5 without a backup: uninstall removes only the recorder's element"
newhome x3
printf '<cfLuceeConfiguration><other/></cfLuceeConfiguration>\n' > "${ctx}/lucee-server.xml"
install "${h}" > /dev/null; rm -f "${ctx}"/lucee-server.xml.bak-*
install "${h}" --uninstall > /dev/null
check "no recorder left, the rest stays" '! grep -q LineRecorder "${ctx}/lucee-server.xml" && grep -q "<other/>" "${ctx}/lucee-server.xml"'

echo "== paths with spaces and glob characters"
newhome "my servers [1]/s 1"
echo '{"datasources":{"db":{"class":"x"}}}' > "${ctx}/.CFConfig.json"
orig=$(jq -S . "${ctx}/.CFConfig.json")
install "${h}" > /dev/null; out=$(install "${h}" --uninstall); rc=$?
check "uninstall reads the backup and puts the config back" '[ "${rc}" = 0 ] && [ "$(jq -S . "${ctx}/.CFConfig.json")" = "${orig}" ]'
echo "== changes made after the install survive an uninstall; the file keeps its permissions"
newhome k1
echo '{"datasources":{"db":{"class":"x"}},"executionLog":{"class":"my.Log","enabled":true}}' > "${ctx}/.CFConfig.json"; chmod 640 "${ctx}/.CFConfig.json"
install "${h}" > /dev/null
jq '.datasources.added={"class":"y"}' "${ctx}/.CFConfig.json" > "${work}/t" && cat "${work}/t" > "${ctx}/.CFConfig.json"
before=$(cat "${ctx}/.CFConfig.json"); n=$(ls "${ctx}"/.CFConfig.json.bak-* | wc -l)
out=$(install "${h}" --uninstall)
check "the datasource added after the install is there" '[ "$(jq -r .datasources.added.class "${ctx}/.CFConfig.json")" = y ]'
check "the previous execution log is back" '[ "$(jq -r .executionLog.class "${ctx}/.CFConfig.json")" = my.Log ]'
check "the config before the uninstall was backed up" '[ "$(ls "${ctx}"/.CFConfig.json.bak-* | wc -l)" = $((n+1)) ] && for b in "${ctx}"/.CFConfig.json.bak-*; do [ "$(cat "${b}")" = "${before}" ] && break; false; done'
check "mode 640 is kept" '[ "$(stat -c %a "${ctx}/.CFConfig.json")" = 640 ]'
newhome k2
printf '<cfLuceeConfiguration><execution-log class="my.Log" enabled="true" x="a&amp;b"/><other/></cfLuceeConfiguration>\n' > "${ctx}/lucee-server.xml"; chmod 640 "${ctx}/lucee-server.xml"
install "${h}" > /dev/null
sed 's#<other/>#<other/><datasource name="added"/>#' "${ctx}/lucee-server.xml" > "${work}/t" && cat "${work}/t" > "${ctx}/lucee-server.xml"
install "${h}" --uninstall > /dev/null
check "xml: the later change survives, the previous element is back, mode kept" '[ "$(cat "${ctx}/lucee-server.xml")" = "<cfLuceeConfiguration><other/><datasource name=\"added\"/><execution-log class=\"my.Log\" enabled=\"true\" x=\"a&amp;b\"/></cfLuceeConfiguration>" ] && [ "$(stat -c %a "${ctx}/lucee-server.xml")" = 640 ]'

echo "== a config that cannot be put back: the jar it names stays"
newhome j4
echo '{}' > "${ctx}/.CFConfig.json"; install "${h}" > /dev/null; chmod 400 "${ctx}/.CFConfig.json"
out=$(install "${h}" --uninstall); rc=$?
if [ "$(id -u)" = 0 ]; then echo "  skip (root writes to a read-only file)"; else
check "uninstall fails and the jar is still there" '[ "${rc}" != 0 ] && [ -f "${h}/WEB-INF/lucee-server/bundles/lucee-coverage.jar" ]'; fi

[ "${fail}" = 0 ] && echo PASS || echo FAILED
exit "${fail}"
