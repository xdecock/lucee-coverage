#!/bin/bash
# Runs inside the CommandBox container (see run.sh): installs the module zip and checks it on one engine.
# Usage: inner.sh <module zip> <engine> [javaVersion]
set -uo pipefail
zip=$1; engine=$2; java=${3:-}
here=$(cd "$(dirname "$0")" && pwd)
fail=0
ok() { echo "  ok   $1"; }
ko() { echo "  FAIL $1"; fail=1; }
# check <label> <haystack> <needle>: needle is a fixed string
has() { if grep -qF -- "$3" <<< "$2"; then ok "$1"; else ko "$1 (no [$3] in: ${2:0:400})"; fi; }
hasnt() { if grep -qF -- "$3" <<< "$2"; then ko "$1 (found [$3] in: ${2:0:400})"; else ok "$1"; fi; }

# a clean CommandBox starts in single server mode, where every start reuses the one server of the machine
box config set server.singleServerMode=false > /dev/null 2>&1
box version | head -1
box install --system "${zip}" --force 2>&1 | tail -3
module=$(find /usr/local/lib/CommandBox -type d -name commandbox-lucee-coverage -path '*modules*' | head -1)
[ -f "${module}/lib/lucee-coverage-agent.jar" ] && ok "module installed with its agent jar" || { ko "module not installed"; exit 1; }
[ -f "${module}/lib/cfml/Coverage.cfc" ] && ok "module carries cfml/" || ko "no cfml/ in the module"

n=0
# fresh <server.json extra, e.g. ,"luceecoverage":{...}>: a new app folder with its own server.json, the current directory
fresh() {
  n=$((n+1)); name="cbm-t${n}"
  dir=/work/${name}; rm -rf "${dir}"; mkdir -p "${dir}"; cp -r "${here}/app/." "${dir}/"; cd "${dir}"
  echo "{\"name\":\"${name}\",\"app\":{\"cfengine\":\"${engine}\"},\"web\":{\"http\":{\"port\":8123},\"host\":\"127.0.0.1\"},\"openBrowser\":false,\"trayEnable\":false${1:-}}" > server.json
}
# verbose: the messages of the module (a job log) are shown; the job log wraps long lines, so the wrapping is removed before looking for a phrase
start() { startlog=$(box server start verbose=true ${java:+javaVersion=${java}} 2>&1 | sed -z 's/\n *| *//g'); }
probe() { curl -s -m 300 http://127.0.0.1:8123/probe.cfm; }
stop() { box server stop > /dev/null 2>&1; }
serverconfig() { find /usr/local/lib/CommandBox/server -path "*${name}*" -name .CFConfig.json | head -1; }

echo "== 1 enable not set: no agent"
fresh ',"jvm":{"args":"-Dcbm.marker=kept"}'; start; p=$(probe)
has "server up" "${p}" "\"ARGS\""; hasnt "no -javaagent" "${p}" "-javaagent"; has "the user's JVM argument kept" "${p}" "-Dcbm.marker=kept"
hasnt "no /luceecoverage mapping written" "$(cat "$(serverconfig)")" "luceecoverage"
stop

echo "== 2 enable=false: no agent"
fresh ',"luceecoverage":{"enable":false}'; start; p=$(probe); hasnt "no -javaagent" "${p}" "-javaagent"; stop

echo "== 3 enable=true: agent added after the user's arguments, mapping and smoke test"
fresh ',"jvm":{"args":"-Dcbm.marker=kept -Xmx384m"},"luceecoverage":{"enable":true}'; start; p=$(probe)
has "-javaagent present" "${p}" "-javaagent:${module}/lib/lucee-coverage-agent.jar"
has "the user's JVM arguments kept" "${p}" "-Dcbm.marker=kept"; has "-Xmx384m kept" "${p}" "-Xmx384m"
has "/luceecoverage resolves to the module's cfml/" "${p}" "\"MAPPING\":\"${module}/lib/cfml\""
has "Coverage.cfc loaded through the mapping" "${p}" '"SMOKE":true'
has "the agent is the recorder" "${p}" '"RECORDER":"ok"'
has "statements of Calc.cfc counted" "${p}" '"LINES":{"3":'
has "the start says what it did" "${startlog}" "added -javaagent"
echo "== 3b second start of the same server (mapping already there)"
stop; start; p=$(probe); has "-javaagent present" "${p}" "-javaagent:"; has "smoke test" "${p}" '"SMOKE":true'
hasnt "the mapping is not announced again" "${startlog}" "mapped /luceecoverage"
stop

echo "== 4 the user's own /luceecoverage mapping in .cfconfig.json wins"
fresh ',"luceecoverage":{"enable":true}'
mkdir -p /work/own/cfml; echo 'component { function init() {} function capabilities() { return { own = true }; } }' > /work/own/cfml/Coverage.cfc
echo '{"CFMappings":{"/luceecoverage":{"physical":"/work/own/cfml","primary":"physical","inspectTemplate":"once"}}}' > .cfconfig.json
start; p=$(probe); has "the user's mapping is the one in use" "${p}" '"MAPPING":"/work/own/cfml"'; has "-javaagent still added" "${p}" "-javaagent:"
stop

echo "== 5 cfmlMapping=false: agent, no mapping"
fresh ',"luceecoverage":{"enable":true,"cfmlMapping":false}'; start; p=$(probe); has "-javaagent present" "${p}" "-javaagent:"; hasnt "no mapping" "$(cat "$(serverconfig)")" "luceecoverage"; stop

echo "== 6 a server that already has an execution log (Lucee's console one): the agent takes over"
fresh ',"luceecoverage":{"enable":true}'
echo '{"executionLog":{"class":"lucee.runtime.engine.ConsoleExecutionLog","enabled":true,"arguments":{"unit":"milli","min-time":"0"}}}' > .cfconfig.json
start; p=$(probe); has "-javaagent present" "${p}" "-javaagent:"; has "smoke test" "${p}" '"SMOKE":true'; has "statements counted" "${p}" '"LINES":{"3":'
stop

echo "== 7 server.defaults: enable for every server"
box config set server.defaults.luceecoverage.enable=true > /dev/null 2>&1
fresh ''; start; p=$(probe); has "-javaagent present" "${p}" "-javaagent:"; stop
box config set server.defaults.luceecoverage.enable=false > /dev/null 2>&1

echo "== 7b the module says it is a development tool, and the config file is backed up before it is rewritten"
fresh ',"luceecoverage":{"enable":true}'; start; p=$(probe)
has "the start warns: development tool" "${startlog}" "DEVELOPMENT TOOL"
has "the agent line carries the warning" "${startlog}" "added -javaagent"
has "the mapping line carries the warning" "${startlog}" "mapped /luceecoverage"
stop
echo "== 7c include/exclude/options with a quote, a line break or a NUL are refused (they would end the quoted -javaagent argument)"
for field in include exclude options; do
  fresh ",\"luceecoverage\":{\"enable\":true,\"${field}\":\"/a\\\" -Dcbm.injected=yes \"}"; start
  has "${field}: a double quote is refused with a clear message" "${startlog}" "must not contain a double quote"
  stop
done
fresh ",\"luceecoverage\":{\"enable\":true,\"options\":\"x\\ny\"}"; start
has "options: a line break is refused" "${startlog}" "must not contain a double quote, a line break or a NUL"
stop
fresh ",\"luceecoverage\":{\"enable\":true,\"include\":\"/a\\u0000b\"}"; start
has "include: a NUL is refused" "${startlog}" "must not contain a double quote, a line break or a NUL"
stop

echo "== 7d the config file is copied before the mapping is written (a config with a datasource of the user's)"
fresh ',"luceecoverage":{"enable":true}'
echo '{"datasources":{"cbmdb":{"class":"org.h2.Driver","bundleName":"org.lucee.h2","bundleVersion":"2.1.214.0","connectionString":"jdbc:h2:mem:cbm","username":"sa","password":""}}}' > .cfconfig.json
start; probe > /dev/null
cfg=$(serverconfig); bak=$(ls "${cfg}".bak-* 2> /dev/null | head -1)
[ -n "${bak}" ] && ok "a .bak-<UTC timestamp> copy of the server config exists" || ko "no backup next to ${cfg}"
hasnt "the backup is the config as it was before the mapping" "$(cat "${bak:-/dev/null}" 2> /dev/null)" "luceecoverage"
has "the start says where the copy is" "${startlog}" "copied to"
stop

echo "== 7e luceecoverage cleanup removes the module's mapping and its marker, nothing else"
marker=$(box server info name="${name}" property=customServerFolder 2> /dev/null | tail -1)/.luceecoverage-mapping
[ -f "${marker}" ] && ok "the marker file exists" || ko "no marker file"
# comment marks inside a value: written into the server's config (CommandBox's own import of a .cfconfig.json strips them), cleanup must rewrite the file and keep them
sed -i 's|jdbc:h2:mem:cbm|&;X=/*kept-block*/;Y=//kept-line|' "$(serverconfig)"
has "a value with comment marks is in the config" "$(cat "$(serverconfig)")" "kept-block"
cleanlog=$(box luceecoverage cleanup 2>&1 | sed -z 's/\n *| *//g')
has "cleanup says it removed the mapping" "${cleanlog}" "removed the [/luceecoverage] mapping"
hasnt "the server config no longer maps /luceecoverage" "$(cat "$(serverconfig)")" "luceecoverage"
[ ! -e "${marker}" ] && ok "the marker file is gone" || ko "the marker file is still there"
has "the user's own settings in the config are kept" "$(cat "$(serverconfig)")" "cbmdb"
has "a comment mark inside a value is kept" "$(cat "$(serverconfig)")" "kept-block"
has "a // inside a value is kept" "$(cat "$(serverconfig)")" "kept-line"
cleanlog=$(box luceecoverage cleanup 2>&1 | sed -z 's/\n *| *//g')
has "a second cleanup has nothing to do" "${cleanlog}" "nothing to clean"
echo "== 7f cleanup never removes a mapping of the user's, even with a marker"
fresh ',"luceecoverage":{"enable":true}'
mkdir -p /work/own2/cfml; echo '{"CFMappings":{"/luceecoverage":{"physical":"/work/own2/cfml","primary":"physical","inspectTemplate":"once"}}}' > .cfconfig.json
start; probe > /dev/null
marker=$(box server info name="${name}" property=customServerFolder 2> /dev/null | tail -1)/.luceecoverage-mapping
[ ! -e "${marker}" ] && ok "no marker: the module wrote nothing over the user's mapping" || ko "a marker exists next to the user's mapping"
echo "/work/not-the-users" > "${marker}"   # a marker that does not describe the user's mapping
cleanlog=$(box luceecoverage cleanup 2>&1 | sed -z 's/\n *| *//g')
has "cleanup says the mapping is not the module's" "${cleanlog}" "left as it is"
has "the user's mapping is still configured" "$(cat "$(serverconfig)")" "/work/own2/cfml"
stop
echo "== 7g the marker stays when cleanup cannot tell that the mapping is gone"
: > "${marker}"
cleanlog=$(box luceecoverage cleanup 2>&1 | sed -z 's/\n *| *//g')
has "cleanup says the marker is kept" "${cleanlog}" "is kept"
[ -e "${marker}" ] && ok "the marker file is still there" || ko "the marker file is gone"
rm -f "${marker}"

echo "== 8 a CommandBox without the cfconfig module: the module still loads, the agent is added, the missing mapping is said"
mv /usr/local/lib/CommandBox/cfml/modules/commandbox-cfconfig /work/cfconfig-away || ko "cfconfig module not found at the expected path"
box install --system "${zip}" --force > /work/nocfconfig-install.log 2>&1
hasnt "the module is not refused" "$(cat /work/nocfconfig-install.log)" "failed to load"
fresh ',"luceecoverage":{"enable":true}'; start; p=$(probe)
has "-javaagent present" "${p}" "-javaagent:"
has "the recorder works" "${p}" '"RECORDER":"ok"'
has "a clear message about the mapping" "${startlog}" "commandbox-cfconfig module is not available"
stop
mv /work/cfconfig-away /usr/local/lib/CommandBox/cfml/modules/commandbox-cfconfig

echo
[ "${fail}" = 0 ] && echo "PASS ${engine}" || echo "FAILED ${engine}"
exit "${fail}"
