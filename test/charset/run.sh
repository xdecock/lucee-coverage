#!/bin/bash
# Sources that are not read as UTF-8 (the server's template charset, a pageencoding): the lines of the run and of the offline report of its
# offsets.json are the ones of the files, with the bundle and with the agent (whose probe of an argument default counts characters too).
# Mode utf16: with the agent's =expressions, UTF-16 sources (both byte orders with a mark, and on Lucee 6+ without one under a UTF-16LE template charset)
# keep the hits of the arms of their branches.
# Then a server whose template charset is UTF-8 reports the run's offsets.json (reported.cfm): same decisions, lines, columns and reports.
# Usage: test/charset/run.sh [lucee tag ...]   (default: 6.2; needs docker, curl, jq and the jars: gradle dist)
#   MODES="bundle agent utf16" (default all three)
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
. "${repo}/test/lib/images.sh"
. "${repo}/test/lib/config.sh"
libs="${LIBS_DIR:-${repo}/build/libs}"
for jar in lucee-coverage.jar lucee-coverage-agent.jar; do
  [ -f "${libs}/${jar}" ] || { echo "ERROR: ${libs}/${jar} not found: run gradle dist" >&2; exit 1; }
done
tags=("$@")
[ ${#tags[@]} -gt 0 ] || tags=(6.2)
work=$(mktemp -d)
name=""
trap '[ -z "${name}" ] || docker rm -f "${name}" > /dev/null 2>&1; rm -rf "${work}"' EXIT
failed=0
# start <charset>: a Lucee serving ${app} on 127.0.0.1:${port} with that template charset (image and args are those of the loop)
start() {
  name="${NAME_PREFIX:-lucee-coverage-charset}-${tag//./-}-${mode}-$$"
  port=$(shuf -i 20000-29999 -n 1)
  docker run -d --name "${name}" --cpus 2 -e LUCEE_TEMPLATE_CHARSET="$1" -p "127.0.0.1:${port}:8888" "${args[@]}" -v "${app}:/var/www" "${image}" > /dev/null
  for _ in $(seq 120); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
}
# utf16_sources <app> <charset>: the sources of the utf16 mode. Under a UTF-16LE template charset the files of the fixture and of the library get a
# UTF-8 byte order mark, which wins over it, and NoMark.cfc is a source without a mark. Lucee 5 cannot load a component there (its own base component
# has no mark), so it gets the two marked sources only, under the template charset of the other modes.
utf16_sources() {
  local f
  if [ "$2" = UTF-16LE ]; then
    for f in "$1/Application.cfc" "$1/utf16.cfm" "$1/dump.cfm" "$1"/cfml/*; do
      { printf '\xef\xbb\xbf'; cat "${f}"; } > "$1/marked" && mv "$1/marked" "${f}"
    done
  fi
  rm -r "${1:?}"/src/*
  { printf '\xfe\xff'; iconv -f UTF-8 -t UTF-16BE "${here}/utf16/Subject.cfc"; } > "$1/src/BigEndian.cfc"
  { printf '\xff\xfe'; iconv -f UTF-8 -t UTF-16LE "${here}/utf16/Subject.cfc"; } > "$1/src/LittleEndian.cfc"
  [ "$2" != UTF-16LE ] || iconv -f UTF-8 -t UTF-16LE "${here}/utf16/Subject.cfc" > "$1/src/NoMark.cfc"
  chmod -R a+rwX "$1"
}

for tag in "${tags[@]}"; do
  image=$(lucee_image "lucee/lucee:${tag}")
  for mode in ${MODES:-bundle agent utf16}; do
    what="${tag} ${mode}"
    # the export says /var/www, where the project is served: it is rewritten to the folder offsets-to-report.sh is given
    app="${work}/${tag}-${mode}"
    mkdir -p "${app}/out/reported-auto" "${app}/out/reported-cfml" && cp -r "${here}/src" "${here}/broken" "${here}/Application.cfc" "${here}/run.cfm" "${here}/utf16.cfm" "${here}/reported.cfm" "${here}/dump.cfm" "${app}/" && cp -r "${repo}/cfml" "${app}/cfml"
    chmod -R a+rwX "${app}"
    charset=windows-1252; page=run.cfm; options=""
    [ "${mode}" != agent ] || options="=expressions"
    if [ "${mode}" = utf16 ]; then
      page=utf16.cfm; options="=expressions"
      [[ "${tag}" = 5.* ]] || charset=UTF-16LE
      utf16_sources "${app}" "${charset}"
    fi
    if [ "${mode}" != bundle ]; then
      args=(-e "LUCEE_JAVA_OPTS=-Xmx768m -javaagent:/agent/lucee-coverage-agent.jar${options}" -v "${libs}/lucee-coverage-agent.jar:/agent/lucee-coverage-agent.jar:ro")
    else
      bundle_args "${image}" "${libs}/lucee-coverage.jar" "${work}/config" || exit 1
      chmod 644 "${work}/config"
      args=("${BUNDLE_ARGS[@]}")
    fi
    start "${charset}"
    curl -s -m 180 "http://127.0.0.1:${port}/${page}?out=/var/www/out" > "${work}/actual.txt"
    ok=1
    expected="${here}/expected-${mode}.txt"
    if [ "${mode}" = utf16 ] && [ "${charset}" != UTF-16LE ]; then grep -v "^NoMark" "${expected}" > "${work}/expected.txt"; expected="${work}/expected.txt"; fi
    diff -B "${work}/actual.txt" "${expected}" || { echo "${what}: FAIL: the lines of the run"; ok=0; }
    # one folder per tag and mode: nothing of an earlier one to remove
    run="${work}/run-${tag}-${mode}"
    docker cp "${name}:/var/www/out/." "${run}"
    docker rm -f "${name}" > /dev/null; name=""
    # the export reported by a server whose template charset is UTF-8: every file is analysed as recorded, and no copy of one stays
    start UTF-8
    curl -s -m 180 "http://127.0.0.1:${port}/reported.cfm?out=/var/www/out" > "${work}/reported.txt"
    reported="${work}/reported-${tag}-${mode}"
    docker cp "${name}:/var/www/out/." "${reported}"
    docker rm -f "${name}" > /dev/null; name=""
    grep -q '^auto: ' "${work}/reported.txt" && ! grep . "${work}/reported.txt" | grep -qv ': not analysed 0, copies left 0$' \
      || { echo "${what}: FAIL: reported on a UTF-8 server:"; head -c 2000 "${work}/reported.txt"; echo; ok=0; }
    for analysis in $(sed -n 's/^\([a-z]*\): not analysed.*/\1/p' "${work}/reported.txt"); do
      cmp -s "${run}/decisions.txt" "${reported}/decisions-${analysis}.txt" \
        || { echo "${what}: FAIL: decisions differ on a UTF-8 server (${analysis})"; diff "${run}/decisions.txt" "${reported}/decisions-${analysis}.txt" | cut -c1-300 | head -20; ok=0; }
      for f in cobertura.xml summary.txt; do
        diff <(sed 's/timestamp="[0-9]*"//' "${run}/${f}" | sort) <(sed 's/timestamp="[0-9]*"//' "${reported}/reported-${analysis}/${f}" | sort) \
          || { echo "${what}: FAIL: ${f} differs on a UTF-8 server (${analysis})"; ok=0; }
      done
    done
    # no offline report under a UTF-16 template charset: offsets-to-report.sh starts its Lucee with it, and its own page is not in UTF-16
    if [ "${ok}" = 1 ] && [ "${mode}" != utf16 ]; then
      sed "s#/var/www#${app}#g" "${run}/offsets.json" > "${work}/offsets.json"
      # and the same export with no templateCharset: offsets-to-report.sh then starts a UTF-8 Lucee
      sed 's/,"templateCharset":"[^"]*"//;s/"templateCharset":"[^"]*",//' "${work}/offsets.json" > "${work}/utf8.json"
      for export in offsets utf8; do
        if "${repo}/bin/offsets-to-report.sh" "${work}/${export}.json" "${work}/${export}-${tag}-${mode}" --root "${app}" > "${work}/${export}.log" 2>&1; then
          # the offline report must have the lines and the branches of the run's
          for f in cobertura.xml summary.txt; do
            diff <(sed -e "s/timestamp=\"[0-9]*\"//" -e "s#/var/www#${app}#g" "${run}/${f}" | sort) <(sed 's/timestamp="[0-9]*"//' "${work}/${export}-${tag}-${mode}/${f}" | sort) || { echo "${what}: FAIL: ${f} differs offline (${export}.json)"; ok=0; }
          done
        else
          cat "${work}/${export}.log"; echo "${what}: FAIL: offsets-to-report (${export}.json)"; ok=0
        fi
      done
    fi
    if [ "${ok}" = 1 ]; then echo "${what}: ok"; else failed=1; fi
  done
done
exit "${failed}"
