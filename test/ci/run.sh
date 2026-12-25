#!/bin/bash
# The CI helpers, without network or docker: .github/scripts/upload-release-assets.sh against a stub gh (a release is a folder), and the
# VERIFY_ONLY mode of test/branches/engines-70x.sh against a cache of wrong jars. Usage: test/ci/run.sh
set -uo pipefail
repo=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d); trap 'rm -rf "${work}"' EXIT
fail=0
check() { if eval "$2"; then echo "  ok   $1"; else echo "  FAIL $1"; fail=1; fi; }
mkdir -p "${work}/bin" "${work}/files"
cat > "${work}/bin/gh" <<'STUB'
#!/bin/bash
# release view|create|upload|download; the release is the folder ${RELEASE}; every write is logged
verb=$2; shift 3
case "${verb}" in
  view) [ -d "${RELEASE}" ] || exit 1; case "$*" in *--json*) ls "${RELEASE}";; esac ;;
  create|upload) [ "${verb}" = upload ] || mkdir -p "${RELEASE}"
    for a in "$@"; do [ -f "$a" ] || continue; [ ! -e "${RELEASE}/$(basename "$a")" ] || exit 1; cp "$a" "${RELEASE}/"; echo "${verb} $(basename "$a")" >> "${RELEASE}.log"; done ;;
  download) while [ $# -gt 0 ]; do case "$1" in --pattern) p=$2;; --dir) d=$2;; esac; shift; done; cp "${RELEASE}/$p" "$d/" ;;
esac
STUB
chmod +x "${work}/bin/gh"
echo 1 > "${work}/files/one"; echo 2 > "${work}/files/two"
export RELEASE="${work}/release"
upload() { rm -f "${RELEASE}.log"; PATH="${work}/bin:${PATH}" bash "${repo}/.github/scripts/upload-release-assets.sh" v1.0.0 o/r "${work}/files/one" "${work}/files/two" > "${work}/out" 2>&1; rc=$?; }
echo "== release assets"
upload; check "no release: created with every asset" '[ "${rc}" = 0 ] && [ "$(cat "${RELEASE}.log")" = "$(printf "create one\ncreate two")" ]'
upload; check "run again: nothing to upload" '[ "${rc}" = 0 ] && [ ! -e "${RELEASE}.log" ]'
rm "${RELEASE}/two"; upload; check "partly uploaded: only the missing one" '[ "${rc}" = 0 ] && [ "$(cat "${RELEASE}.log")" = "upload two" ]'
rm "${RELEASE}/two"; echo other > "${RELEASE}/one"; upload
check "a different asset: fails, nothing uploaded or overwritten" '[ "${rc}" != 0 ] && [ ! -e "${RELEASE}.log" ] && [ "$(cat "${RELEASE}/one")" = other ] && grep -q "different one" "${work}/out"'

echo "== the jars of the 7.0.x builds are checked by themselves"
verify() { out=$(LUCEE_JARS_DIR="${work}/jars" VERIFY_ONLY=1 NO_DOWNLOAD=1 bash "${repo}/test/branches/engines-70x.sh" 7.0.1.100 2>&1); rc=$?; }
verify; check "a jar that is not there is skipped" '[ "${rc}" = 0 ] && grep -q SKIPPED <<< "${out}"'
mkdir -p "${work}/jars/7.0.1.100"; echo PKwrong > "${work}/jars/7.0.1.100/lucee.jar"
verify; check "a jar with another SHA-256 fails" '[ "${rc}" != 0 ] && grep -q "expected 206e1b91" <<< "${out}"'
[ "${fail}" = 0 ] && echo PASS || echo FAILED
exit "${fail}"
