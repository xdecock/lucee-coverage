#!/bin/bash
# Writes cobertura.xml, summary.txt and index.html from an offsets.json, in a throwaway Lucee 7.1 in Docker: for a recording made
# where the execution log could not be used (see docs/usage.md, "When the execution log is not yours to take").
# Usage: bin/offsets-to-report.sh <offsets.json> <output dir> [--no-branches] [--root <dir>]
# --root: the folder of the sources (default: the current directory). Give the "root" of the export: the report's paths are relative to it. That folder, and
# no other, is mounted (read-only, at the same place), so it is you, not the export, who says what the container sees. A source of the export that is not
# under it is left out. / , your home folder (and a folder that holds it) and names with a control character or ':' are refused.
# With branches the figures of every decision are written too; the export of an agent started with "expressions" adds the ones inside expressions.
# Exits with 2 (after writing the report) when a source was left out: it is not the one that was recorded (CRC-32 of the export), is not there, or is outside --root.
# Needs docker. Set IMAGE to use another Lucee 7.0.0.296+ image (laid out as the lucee/lucee images are: wget, and Tomcat with its context of /var/www/ in server.xml; default: lucee/lucee:7.1, pinned by digest).
# The container has no network (--network none): the script talks to it with docker exec, so no port is opened and nothing gets out.
set -euo pipefail
usage="usage: offsets-to-report.sh <offsets.json> <output dir> [--no-branches] [--root <dir>]"
export_file="${1:?${usage}}"
out="${2:?${usage}}"
shift 2
branches=1; allowed=.
while [ $# -gt 0 ]; do
  case "$1" in
    --no-branches) branches=0; shift ;;
    --root) allowed="${2:?${usage}}"; shift 2 ;;
    *) echo "${usage}" >&2; exit 1 ;;
  esac
done
die() { echo "ERROR: $*" >&2; exit 1; }
# plain <path>...: these become docker -v arguments, where ':' separates the fields
plain() {
  local p
  for p in "$@"; do [[ "${p}" != *[[:cntrl:]:]* ]] || die "the path $(printf '%q' "${p}") has a control character or ':'"; done
}
here=$(cd "$(dirname "$0")" && pwd)
plain "${export_file}" "${out}" "${here}" "${allowed}"
[ -f "${export_file}" ] || die "${export_file} not found"
cfml="${here}/../cfml"; [ -d "${cfml}" ] || die "${cfml} not found"
[ -d "${allowed}" ] || die "the source root ${allowed} is not a folder"
# the canonical folder (links resolved): what is checked is what is mounted
root=$(CDPATH= cd -P -- "${allowed}" && pwd -P)
home=""; [ -z "${HOME:-}" ] || home=$(CDPATH= cd -P -- "${HOME}" 2> /dev/null && pwd -P) || home="${HOME}"
case "${home}/" in "${root%/}/"*) die "the source root ${root} is your home folder or holds it: refusing to mount it (--root)" ;; esac
[ "${root}" != / ] || die "the source root is /: refusing to mount it (--root)"
export_dir=$(cd "$(dirname "${export_file}")" && pwd); export_name=$(basename "${export_file}")
# the server's template charset of the recording, when it was not UTF-8: the analysis here must read the sources the same way
charset=$(grep -o '"templateCharset":"[A-Za-z0-9._-]*"' "${export_file}" | head -n 1 | cut -d'"' -f4) || charset=""
mkdir -p "${out}"
out=$(cd "${out}" && pwd)
plain "${root}" "${export_dir}/${export_name}" "${out}"
name="lucee-coverage-offsets-$$"
# The digest of test/lib/images.sh, repeated here because a release ships without test/ (test/lib/check-images.sh fails when they differ)
image="${IMAGE:-lucee/lucee:7.1@sha256:b8ca8a11182e88606b868e630581cebc104eed90cd65cf79886eff3d9a0b0330}"
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true' EXIT
# --user root is needed: the lucee/lucee image's Tomcat and Lucee write under /opt/lucee and /usr/local/tomcat, owned by root (checked: started
# as the host uid, Tomcat fails to deploy Lucee and every request is a 404). The container only sees the sources read-only and has no network.
# The output folder is not mounted: the reports are written inside the container and copied out with docker cp, so they belong to whoever runs
# this script and root never writes to (or changes the owner of) anything in that folder.
# The image's web root is /var/www, where sources often are (--root /var/www/app): the page is mounted elsewhere and Tomcat's one context is pointed at it,
# so that the root can be mounted at its own place wherever that is under /var/www.
page=/opt/luceecoverage-page
start="mkdir -p /out && sed -i 's#docBase=\"/var/www/\"#docBase=\"${page}/\"#' /usr/local/tomcat/conf/server.xml && grep -q 'docBase=\"${page}/\"' /usr/local/tomcat/conf/server.xml && exec catalina.sh run; echo 'no context with docBase /var/www/ in server.xml' >&2; exit 1"
docker run -d --name "${name}" --network none --user root -e "COVERAGE_ROOT=${root}" -e "COVERAGE_BRANCHES=${branches}" \
  ${charset:+-e "LUCEE_TEMPLATE_CHARSET=${charset}"} \
  -v "${cfml}:/cfml:ro" -v "${here}/offsets-to-report:${page}:ro" \
  -v "${export_dir}/${export_name}:/in/offsets.json:ro" -v "${root}:${root}:ro" --entrypoint sh "${image}" -c "${start}" > /dev/null
# in the container, with wget (the lucee/lucee image has no curl). Any answer, an error page included (wget's status 8), says the server is up
for _ in $(seq 90); do
  up=0; docker exec "${name}" wget -q -O /dev/null -T 5 -t 1 "http://127.0.0.1:8888/" > /dev/null 2>&1 || up=$?
  [ "${up}" = 0 ] || [ "${up}" = 8 ] && break; sleep 2
done
answer=$(docker exec "${name}" wget -q -O - -T 600 -t 1 --content-on-error "http://127.0.0.1:8888/index.cfm") || true
# the first line is "ok skipped=N outside=N files=N", the rest is the summary (it holds names from the export: control characters are not printed)
first=${answer%%$'\n'*}
if [[ "${first}" =~ ^ok\ skipped=([0-9]+)\ outside=([0-9]+)\ files=([0-9]+)$ ]]; then
  skipped=${BASH_REMATCH[1]}; outside=${BASH_REMATCH[2]}; files=${BASH_REMATCH[3]}
  docker cp "${name}:/out/." "${out}" > /dev/null # the files are created by the caller, not by the root of the container
  sed 1d <<< "${answer}" | LC_ALL=C tr -d '\000-\010\013-\037\177'
  echo "written to ${out}"
  # a source that is not the recorded one (or not there) is left out of the report: say so, and fail
  if [ "${files}" = 0 ] && [ "${outside}" != 0 ]; then
    echo "WARNING: nothing to report: no source of the export is under ${root}. Give the folder of the sources with --root <dir> (the \"root\" of the export)" >&2; exit 2
  fi
  if [ "${skipped}" != 0 ]; then
    echo "WARNING: ${skipped} file(s) left out, see the SKIPPED lines of ${out}/summary.txt: the sources are not the ones that were recorded, or are outside ${root}" >&2; exit 2
  fi
else
  if grep -q lucee-err <<< "${answer}"; then
    echo "ERROR: $(sed -n '/>Message</,/<\/td>/p' <<< "${answer}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)" >&2
  else
    echo "${answer:-ERROR: no answer from the container}" >&2
  fi
  exit 1
fi
