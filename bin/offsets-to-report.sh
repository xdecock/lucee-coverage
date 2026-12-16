#!/bin/bash
# Writes cobertura.xml, summary.txt and index.html from an offsets.json, in a throwaway Lucee 7.1 in Docker: for a recording made
# where the execution log could not be used (see docs/usage.md, "When the execution log is not yours to take").
# Usage: bin/offsets-to-report.sh <offsets.json> <output dir> [--no-branches]
# The sources must be at the "path" of the export (the same checkout, mounted read-only at the same place). With branches the figures
# of every decision are written too; the export of an agent started with "expressions" adds the ones inside expressions.
# Exits with 2 (after writing the report) when a source is not the one that was recorded (CRC-32 of the export) or is not there.
# Needs docker and python3. Set IMAGE to use another Lucee 7.0.0.296+ image (default lucee/lucee:7.1).
set -euo pipefail
export_file="${1:?usage: offsets-to-report.sh <offsets.json> <output dir> [--no-branches]}"
out="${2:?usage: offsets-to-report.sh <offsets.json> <output dir> [--no-branches]}"
branches=1; [ "${3:-}" = "--no-branches" ] && branches=0
here=$(cd "$(dirname "$0")" && pwd)
[ -f "${export_file}" ] || { echo "ERROR: ${export_file} not found" >&2; exit 1; }
cfml="${here}/../cfml"; [ -d "${cfml}" ] || { echo "ERROR: ${cfml} not found" >&2; exit 1; }
mkdir -p "${out}"
export_dir=$(cd "$(dirname "${export_file}")" && pwd); export_name=$(basename "${export_file}")
out=$(cd "${out}" && pwd)
# the root of the project and the folders that hold the sources, as the export recorded them
read -r root < <(python3 -c "import json,sys; print(json.load(open(sys.argv[1]))['root'])" "${export_dir}/${export_name}")
mounts=(); declare -A seen
while read -r dir; do
  [ -n "${seen[${dir}]:-}" ] && continue; seen[${dir}]=1
  [ -d "${dir}" ] || { echo "ERROR: ${dir} (the sources of the export) does not exist here" >&2; exit 1; }
  mounts+=(-v "${dir}:${dir}:ro")
done < <(python3 -c "import json,sys,os; print('\n'.join(sorted({os.path.dirname(f['path']) for f in json.load(open(sys.argv[1]))['files'].values()})))" "${export_dir}/${export_name}")
name="lucee-coverage-offsets-$$"; port=$(shuf -i 20000-29999 -n 1)
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true' EXIT
docker run -d --name "${name}" -p "${port}:8888" --user root \
  -v "${cfml}:/cfml:ro" -v "${here}/offsets-to-report:/var/www:ro" \
  -v "${export_dir}/${export_name}:/in/offsets.json:ro" -v "${out}:/out" "${mounts[@]}" "${IMAGE:-lucee/lucee:7.1}" > /dev/null
for _ in $(seq 90); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
answer=$(curl -s -m 600 --get --data-urlencode "root=${root}" --data-urlencode "branches=${branches}" "http://127.0.0.1:${port}/index.cfm")
case "${answer}" in
  ok*) docker exec "${name}" chown -R "$(id -u):$(id -g)" /out # written by root in the container: give it back
       echo "${answer#ok }"; echo "written to ${out}"
       # a source that is not the recorded one (or not there) is left out of the report: say so, and fail
       skipped=$(python3 -c "import json,sys; print(len(json.loads(sys.argv[1])['skipped']))" "${answer#ok }")
       if [ "${skipped}" != 0 ]; then
         echo "WARNING: ${skipped} file(s) left out, see the SKIPPED lines of ${out}/summary.txt: the sources are not the ones that were recorded" >&2; exit 2
       fi ;;
  *) echo "${answer}" | grep -q lucee-err && echo "ERROR: $(sed -n '/>Message</,/<\/td>/p' <<< "${answer}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)" >&2 || echo "${answer}" >&2; exit 1 ;;
esac
