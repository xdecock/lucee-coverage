#!/bin/bash
# Installs the CommandBox module zip in a clean CommandBox (Docker) and checks it on real servers: no agent unless enabled, the user's JVM
# arguments kept, the /luceecoverage mapping (and the user's own winning), a Coverage.cfc smoke test through it, an existing execution log,
# a CommandBox without the cfconfig module. Usage: test/commandbox/run.sh <module zip> [engine ...]   (default: lucee@7.1 lucee@6.2 lucee@8.0)
# The zip comes from `gradle commandboxModule` (build/commandbox/). Containers are named ${NAME_PREFIX:-cbm}-* and removed on exit; nothing is kept.
# The CommandBox image is the one test/docker.sh pins. Lucee 8 needs Java 21.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
zip=$(readlink -f "${1:?usage: run.sh <module zip> [engine ...]}"); shift
[ -f "${zip}" ] || { echo "ERROR: ${zip} not found: run gradle commandboxModule" >&2; exit 1; }
engines=("$@"); [ ${#engines[@]} -gt 0 ] || engines=(lucee@7.1 lucee@6.2 lucee@8.0)
image=ortussolutions/commandbox@sha256:56636a9ff7b35937d115fb4eaed0843213f53081f5aa2a4f186e29cfb59d0963
rc=0
for engine in "${engines[@]}"; do
  java=""; [ "${engine}" = lucee@8.0 ] && java=openjdk21
  name="${NAME_PREFIX:-cbm}-${engine//[@.]/}-$$"
  trap 'docker rm -f "${name}" > /dev/null 2>&1 || true' EXIT
  echo "################ ${engine}${java:+ (${java})}"
  docker run --rm --name "${name}" -v "${here}":/test:ro -v "$(dirname "${zip}")":/zip:ro --entrypoint /bin/bash "${image}" \
    -c 'mkdir -p /work && bash /test/inner.sh "$@"' _ "/zip/$(basename "${zip}")" "${engine}" ${java} || rc=1
done
[ "${rc}" = 0 ] && echo "ALL PASS" || echo "SOME FAILED"
exit "${rc}"
