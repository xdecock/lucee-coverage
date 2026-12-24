#!/bin/bash
# bin/offsets-to-report.sh with docker stubbed on PATH: what it mounts is the caller's root (--root, default the current directory) and never a path the
# export chooses; the roots it refuses; how it reads the answer of the page. jq is a stub that must not be called.
# Usage: test/offsets-to-report/run.sh   (needs bash)
set -uo pipefail
repo=$(cd "$(dirname "$0")/../.." && pwd)
script="${repo}/bin/offsets-to-report.sh"
work=$(cd "$(mktemp -d)" && pwd -P); trap 'rm -rf "${work}"' EXIT
mkdir -p "${work}/bin" "${work}/proj/src" "${work}/outside" "${work}/out" "${work}/home/me"
echo x > "${work}/proj/src/a.cfc"; echo secret > "${work}/outside/s.cfc"
ln -s "${work}/outside" "${work}/proj/link"; ln -s "${work}/proj" "${work}/projlink"; ln -s / "${work}/slashlink"
calls="${work}/docker-calls"
# one line per argument; the page answers ${ANSWER}
cat > "${work}/bin/docker" <<STUB
#!/bin/bash
printf '%s\n' "\$@" >> "${calls}"
case "\$*" in *index.cfm*) printf '%s\n' "\${ANSWER:-ok skipped=0 outside=0 files=1}" ;; esac
STUB
printf '#!/bin/bash\ntouch "%s"\nexit 1\n' "${work}/parser-called" > "${work}/bin/jq"
chmod +x "${work}"/bin/*
fail=0
check() { if eval "$2"; then echo "  ok   $1"; else echo "  FAIL $1 (rc=${rc:-}, output: ${output:0:300}; mounts: $(mounts | tr '\n' ' '))"; fail=1; fi; }
# run <cwd> <arguments>...: the output in ${output}, the exit code in ${rc}
run() { rm -f "${calls}"; output=$(cd "$1" && PATH="${work}/bin:${PATH}" bash "${script}" "${@:2}" 2>&1); rc=$?; }
mounts() { [ -f "${calls}" ] && awk 'p == "-v" { print } { p = $0 }' "${calls}"; }
# the mounts a run must have, and no other, for the root $1 and the export $2
expected() {
  printf '%s\n' "${repo}/bin/../cfml:/cfml:ro" "${repo}/bin/offsets-to-report:/opt/luceecoverage-page:ro" "$2:/in/offsets.json:ro" "$1:$1:ro"
}
# export <name> <root> <path>: writes ${work}/<name>.json
export_of() { printf '{"root":"%s","files":{"f":{"path":"%s","crc32":"0"}}}\n' "$2" "$3" > "${work}/$1.json"; }

echo "== hostile exports: only the caller's root is mounted"
export_of outside "${work}/outside" "${work}/outside/s.cfc"
export_of slash   "/"               "/etc/passwd"
export_of dotdot  "${work}/proj"    "${work}/proj/../outside/s.cfc"
export_of symlink "${work}/proj"    "${work}/proj/link/s.cfc"
export_of newline "${work}/proj"    "${work}/proj/src
${work}/outside/a.cfc"
for e in outside slash dotdot symlink newline; do
  run "${work}" "${work}/$e.json" "${work}/out" --root "${work}/proj"
  check "${e}" '[ "$(mounts)" = "$(expected "${work}/proj" "${work}/${e}.json")" ]'
done
check "no network, no port, the image pinned by digest" 'grep -qx -- "--network" "${calls}" && grep -qx none "${calls}" && ! grep -qx -- "-p" "${calls}" && grep -qE "^lucee/lucee:7.1@sha256:[0-9a-f]{64}$" "${calls}"'
check "the page gets the caller's root, not the export's" 'grep -qx "COVERAGE_ROOT=${work}/proj" "${calls}" && grep -qx "COVERAGE_BRANCHES=1" "${calls}"'

echo "== the root"
export_of normal "${work}/proj" "${work}/proj/src/a.cfc"
run "${work}/proj" "${work}/normal.json" "${work}/out"
check "default: the current directory" '[ "${rc}" = 0 ] && [ "$(mounts)" = "$(expected "${work}/proj" "${work}/normal.json")" ]'
run "${work}" "${work}/normal.json" "${work}/out" --root "${work}/projlink" --no-branches
check "a link is resolved before it is mounted; --no-branches" '[ "$(mounts)" = "$(expected "${work}/proj" "${work}/normal.json")" ] && grep -qx "COVERAGE_BRANCHES=0" "${calls}"'
refused() { # <label> <message fragment> <root>
  run "${work}" "${work}/normal.json" "${work}/out" --root "$3"
  check "$1" '[ "${rc}" = 1 ] && [ ! -e "${calls}" ] && grep -qF -- "'"$2"'" <<< "${output}"'
}
refused "/ is refused" "refusing to mount" /
refused "a link to / is refused" "refusing to mount" "${work}/slashlink"
HOME="${work}/home/me" refused "the home folder is refused" "refusing to mount" "${work}/home/me"
HOME="${work}/home/me" refused "a folder that holds the home folder is refused" "refusing to mount" "${work}/home"
mkdir -p "${work}/a:b" "${work}/n
l"
refused "a ':' in the name is refused" "control character" "${work}/a:b"
refused "a newline in the name is refused" "control character" "${work}/n
l"
ln -s "${work}/a:b" "${work}/tocolon"
refused "a link to a name with ':' is refused" "control character" "${work}/tocolon"
refused "a root that is not there is refused" "is not a folder" "${work}/missing"

echo "== the answer of the page"
ANSWER=$'ok skipped=0 outside=0 files=2\nTotal coverage: 50.00%' run "${work}/proj" "${work}/normal.json" "${work}/out"
check "the summary is printed, exit 0" '[ "${rc}" = 0 ] && grep -qx "Total coverage: 50.00%" <<< "${output}" && ! grep -q "^ok " <<< "${output}"'
check "the reports are copied out, the output folder is neither mounted nor chowned" 'grep -qx cp "${calls}" && grep -qE "^lucee-coverage-offsets-[0-9]+:/out/\.$" "${calls}" && ! grep -qx chown "${calls}" && ! mounts | grep -q ":/out"'
ANSWER="ok skipped=1 outside=0 files=2" run "${work}/proj" "${work}/normal.json" "${work}/out"
check "a file left out: exit 2" '[ "${rc}" = 2 ] && grep -q "1 file(s) left out" <<< "${output}"'
ANSWER="ok skipped=3 outside=3 files=0" run "${work}/proj" "${work}/normal.json" "${work}/out"
check "nothing under the root: says to pass --root, exit 2" '[ "${rc}" = 2 ] && grep -q "nothing to report.*--root" <<< "${output}"'
ANSWER="ERROR: broken" run "${work}/proj" "${work}/normal.json" "${work}/out"
check "an error: exit 1" '[ "${rc}" = 1 ] && grep -q "ERROR: broken" <<< "${output}"'
IMAGE=my/lucee:dev run "${work}/proj" "${work}/normal.json" "${work}/out"
check "IMAGE replaces the pinned image" 'grep -qx "my/lucee:dev" "${calls}"'
check "jq was not called" '[ ! -e "${work}/parser-called" ]'
[ "${fail}" = 0 ] && echo PASS || echo FAILED
exit "${fail}"
