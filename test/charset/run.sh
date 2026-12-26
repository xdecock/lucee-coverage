#!/bin/bash
# Sources that are not read as UTF-8 (the server's template charset, a pageencoding): the lines of the run and of the offline report of its
# offsets.json are the ones of the files, with the bundle and with the agent (whose probe of an argument default counts characters too).
# Mode utf16: with the agent's =expressions, UTF-16 sources (both byte orders with a mark, and on Lucee 6+ without one under a UTF-16LE template charset)
# keep the hits of the arms of their branches.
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
# utf16_sources <app> <charset>: the sources of the utf16 mode. Under a UTF-16LE template charset the files of the fixture and of the library get a
# UTF-8 byte order mark, which wins over it, and NoMark.cfc is a source without a mark. Lucee 5 cannot load a component there (its own base component
# has no mark), so it gets the two marked sources only, under the template charset of the other modes.
utf16_sources() {
  local f
  if [ "$2" = UTF-16LE ]; then
    for f in "$1/Application.cfc" "$1/utf16.cfm" "$1"/cfml/*; do
      { printf '\xef\xbb\xbf'; cat "${f}"; } > "$1/marked" && mv "$1/marked" "${f}"
    done
  fi
  rm "$1"/src/*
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
    mkdir -p "${app}/out" && cp -r "${here}/src" "${here}/Application.cfc" "${here}/run.cfm" "${here}/utf16.cfm" "${app}/" && cp -r "${repo}/cfml" "${app}/cfml"
    chmod -R a+rwX "${app}"
    charset=windows-1252; page=run.cfm; options=""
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
    name="${NAME_PREFIX:-lucee-coverage-charset}-${tag//./-}-${mode}-$$"
    port=$(shuf -i 20000-29999 -n 1)
    docker run -d --name "${name}" --cpus 2 -e LUCEE_TEMPLATE_CHARSET=${charset} -p "127.0.0.1:${port}:8888" "${args[@]}" -v "${app}:/var/www" "${image}" > /dev/null
    for _ in $(seq 120); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
    curl -s -m 180 "http://127.0.0.1:${port}/${page}?out=/var/www/out" > "${work}/actual.txt"
    ok=1
    expected="${here}/expected-${mode}.txt"
    if [ "${mode}" = utf16 ] && [ "${charset}" != UTF-16LE ]; then grep -v "^NoMark" "${expected}" > "${work}/expected.txt"; expected="${work}/expected.txt"; fi
    diff -B "${work}/actual.txt" "${expected}" || { echo "${what}: FAIL: the lines of the run"; ok=0; }
    rm -rf "${work}/run" && docker cp "${name}:/var/www/out/." "${work}/run"
    docker rm -f "${name}" > /dev/null; name=""
    # no offline report under a UTF-16 template charset: offsets-to-report.sh starts its Lucee with it, and its own page is not in UTF-16
    if [ "${ok}" = 1 ] && [ "${mode}" != utf16 ]; then
      sed "s#/var/www#${app}#g" "${work}/run/offsets.json" > "${work}/offsets.json"
      if "${repo}/bin/offsets-to-report.sh" "${work}/offsets.json" "${work}/offline-${tag}-${mode}" --root "${app}" > "${work}/offline.log" 2>&1; then
        # the offline report must have the lines and the branches of the run's
        for f in cobertura.xml summary.txt; do
          diff <(sed -e "s/timestamp=\"[0-9]*\"//" -e "s#/var/www#${app}#g" "${work}/run/${f}" | sort) <(sed 's/timestamp="[0-9]*"//' "${work}/offline-${tag}-${mode}/${f}" | sort) || { echo "${what}: FAIL: ${f} differs offline"; ok=0; }
        done
      else
        cat "${work}/offline.log"; echo "${what}: FAIL: offsets-to-report"; ok=0
      fi
      # reported by a server whose default is UTF-8 (the export's templateCharset taken away): server.cfm, recorded as windows-1252, is read
      # otherwise there, so its branches are left out and its lines stay; the files that both engines read alike are analysed
      sed 's/,"templateCharset":"[^"]*"//;s/"templateCharset":"[^"]*",//' "${work}/offsets.json" > "${work}/utf8.json"
      if "${repo}/bin/offsets-to-report.sh" "${work}/utf8.json" "${work}/utf8-${tag}-${mode}" --root "${app}" > "${work}/utf8.log" 2>&1; then
        left=$(grep '^BRANCHES NOT ANALYSED' "${work}/utf8-${tag}-${mode}/summary.txt")
        [ "${left}" = "BRANCHES NOT ANALYSED src/server.cfm: recorded as windows-1252, this engine reads it as UTF-8: the offsets may not be those of this reading" ] \
          || { echo "${what}: FAIL: branches not analysed on a UTF-8 server: ${left:-none}"; ok=0; }
        diff <(grep -o '<line number="[0-9]*" hits="[0-9]*"' "${work}/offline-${tag}-${mode}/cobertura.xml") <(grep -o '<line number="[0-9]*" hits="[0-9]*"' "${work}/utf8-${tag}-${mode}/cobertura.xml") \
          || { echo "${what}: FAIL: the lines differ on a UTF-8 server"; ok=0; }
      else
        cat "${work}/utf8.log"; echo "${what}: FAIL: offsets-to-report on a UTF-8 server"; ok=0
      fi
    fi
    if [ "${ok}" = 1 ]; then echo "${what}: ok"; else failed=1; fi
  done
done
exit "${failed}"
