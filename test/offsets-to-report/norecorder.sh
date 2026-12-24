#!/bin/bash
# bin/offsets-to-report.sh on a real Lucee that has no recorder (neither the bundle nor the agent): the reports are built from the export alone,
# with and without branch figures. Usage: test/offsets-to-report/norecorder.sh [image]   (default lucee/lucee:7.1; needs docker and jq)
set -uo pipefail
repo=$(cd "$(dirname "$0")/../.." && pwd)
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${1:-lucee/lucee:7.1}")
work=$(mktemp -d); trap 'rm -rf "${work}"' EXIT
mkdir -p "${work}/proj/src"
printf 'component {\n\tfunction f( x ) {\n\t\tif ( x ) {\n\t\t\treturn 1;\n\t\t}\n\t\treturn 0;\n\t}\n}\n' > "${work}/proj/src/A.cfc"
# the export a recording would give: the character offsets of the three statements (the source is ASCII) with their hits
offset_of() { local text=$1 before; before=${text%%"$2"*}; echo "${#before}"; }
source=$(< "${work}/proj/src/A.cfc")
jq -n --arg root "${work}/proj" --arg path "${work}/proj/src/A.cfc" --arg a "$(offset_of "${source}" 'if (')" --arg b "$(offset_of "${source}" 'return 1')" --arg c "$(offset_of "${source}" 'return 0')" \
  '{version: 1, root: $root, files: {"src/A.cfc": {path: $path, offsets: {($a): 2, ($b): 2, ($c): 0}}}}' > "${work}/offsets.json"
chmod -R a+rX "${work}"
fail=0
check() { # <label> <out dir> <line the summary must have> <script arguments>...
  local label=$1 out=$2 want=$3; shift 3
  if log=$(IMAGE="${image}" "${repo}/bin/offsets-to-report.sh" "${work}/offsets.json" "${out}" "$@" 2>&1) && grep -qF -- "${want}" "${out}/summary.txt" \
      && grep -qF "2 of 3 executable lines in 1 files" "${out}/summary.txt" && [ -s "${out}/cobertura.xml" ] && [ -s "${out}/index.html" ]; then
    echo "  ok   ${label}"
  else
    echo "  FAIL ${label}: ${log:0:400}"; cat "${out}/summary.txt" 2>/dev/null; fail=1
  fi
}
check "with branches" "${work}/branches" "Branch coverage:" --root "${work}/proj"
check "without branches" "${work}/lines" "Total coverage:" --root "${work}/proj" --no-branches
# Sources under /var/www, where the image keeps its own web root. The host need not have such a folder: a "docker" in front of docker changes, in the
# arguments only, where the root is mounted in the container and the root the page is given; the export names the sources there.
cat > "${work}/docker" <<'SHIM'
#!/bin/bash
args=()
for a in "$@"; do
  [ "${a}" != "${HOST_ROOT}:${HOST_ROOT}:ro" ] || a="${HOST_ROOT}:${SEEN_AS}:ro"
  [ "${a}" != "COVERAGE_ROOT=${HOST_ROOT}" ] || a="COVERAGE_ROOT=${SEEN_AS}"
  args+=("${a}")
done
exec "${REAL_DOCKER}" "${args[@]}"
SHIM
chmod +x "${work}/docker"
cp "${work}/offsets.json" "${work}/offsets.host.json"
for seen in /var/www/proj /var/www; do
  jq --arg from "${work}/proj" --arg to "${seen}" '.root = $to | .files[].path |= ($to + ltrimstr($from))' "${work}/offsets.host.json" > "${work}/offsets.json"
  HOST_ROOT="${work}/proj" SEEN_AS="${seen}" REAL_DOCKER="$(command -v docker)" PATH="${work}:${PATH}" check "a root at ${seen}" "${work}/at${seen//\//-}" "Branch coverage:" --root "${work}/proj"
done
[ "${fail}" = 0 ] && echo PASS || echo FAILED
exit "${fail}"
