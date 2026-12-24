. "$(dirname "${BASH_SOURCE[0]}")/images.sh"   # lucee_image: the image is pinned here too, whatever the caller passes
# Sourced by the suites that run the bundle (no -javaagent) in a Docker image: prepares the execution log configuration the way the image reads it.
#   bundle_args IMAGE JAR CONFIG_FILE   fills the array BUNDLE_ARGS with the `docker run` arguments that mount the jar and the configuration; CONFIG_FILE is a
#                                       scratch file the caller owns (and removes): it receives the modified COPY of the image's configuration.
# - Lucee 6 and later (the image has a generated .CFConfig.json): lucee-config.json is merged over it (jq). It is merged, not mounted in its place: the image lists its
#   extensions there (on Lucee 8 the pdf, compress and mail ones that define cfdocument, cfzip and cfmail), and a file without the list leaves those tags undefined.
# - Lucee 5 (only lucee-server.xml, .CFConfig.json is ignored): the same <execution-log> element bin/install-bundle.sh writes is inserted in a copy of that file.
# Needs docker; jq for the JSON case. Lucee reads the log from its config at startup, so the container is created with the mounts (no restart).
bundle_args() {
  local image="$1" jar="$2" config="$3" repo tmp ctx=/opt/lucee/server/lucee-server/context cname
  repo=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)
  tmp=$(mktemp); cname="${NAME_PREFIX:-lucee-coverage}-cfg-$$-${RANDOM}"
  docker create --name "${cname}" "$(lucee_image "${image}")" > /dev/null
  if docker cp "${cname}:${ctx}/.CFConfig.json" "${tmp}" 2> /dev/null; then
    command -v jq > /dev/null || { docker rm -f "${cname}" > /dev/null; rm -f "${tmp}"; echo "ERROR: jq not found (needed to merge lucee-config.json into the image's config)" >&2; return 1; }
    jq -s '.[0] * .[1]' "${tmp}" "${repo}/lucee-config.json" > "${config}"
    BUNDLE_ARGS=(-v "${jar}:/opt/lucee/server/lucee-server/bundles/lucee-coverage.jar:ro" -v "${config}:${ctx}/.CFConfig.json")
  elif docker cp "${cname}:${ctx}/lucee-server.xml" "${tmp}" 2> /dev/null; then
    sed -e 's#<execution-log[^>]*/>##' \
        -e 's#</cfLuceeConfiguration>#<execution-log class="io.github.xdecock.luceecoverage.LineRecorder" bundle-name="io.github.xdecock.luceecoverage" enabled="true"/></cfLuceeConfiguration>#' "${tmp}" > "${config}"
    grep -q 'io.github.xdecock.luceecoverage.LineRecorder' "${config}" || { docker rm -f "${cname}" > /dev/null; rm -f "${tmp}"; echo "ERROR: could not add the execution log to the lucee-server.xml of ${image}" >&2; return 1; }
    BUNDLE_ARGS=(-v "${jar}:/opt/lucee/server/lucee-server/bundles/lucee-coverage.jar:ro" -v "${config}:${ctx}/lucee-server.xml")
  else
    docker rm -f "${cname}" > /dev/null; rm -f "${tmp}"
    echo "ERROR: ${image} has neither ${ctx}/.CFConfig.json nor ${ctx}/lucee-server.xml to configure" >&2; return 1
  fi
  docker rm -f "${cname}" > /dev/null; rm -f "${tmp}"
}
