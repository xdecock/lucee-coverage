#!/bin/bash
# Runs test/integration.sh in the CommandBox image, as CI does. Usage: [MODE=agent] [LUCEE_ENGINE=lucee@6.2] test/docker.sh <unzipped release dir>
# The CommandBox images are pinned by digest (it was :latest, tag moves); bump them on purpose: docker buildx imagetools inspect ortussolutions/commandbox:latest (and :jdk21)
# The container runs as root (the image's user), which writes to test/out whatever its mode (755: not world-writable); what it writes is given
# back to the host user at the end (HOST_UID/HOST_GID), so the files can be removed without sudo.
# The checkout is copied first (CommandBox writes into the fixture folder); test/out gets the logs back.
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
dist=$(cd "${1:?usage: docker.sh <unzipped release dir>}" && pwd)
mkdir -p "${repo}/test/out" && chmod 755 "${repo}/test/out"
# Lucee 8 is compiled for Java 21 and the default image runs Java 11 (the server stops with an UnsupportedClassVersionError at its start, and `box server start` still
# exits 0): the same CommandBox release on Java 21 for it.
image=ortussolutions/commandbox@sha256:56636a9ff7b35937d115fb4eaed0843213f53081f5aa2a4f186e29cfb59d0963 # Java 11
case "${LUCEE_ENGINE:-}" in
  lucee@8*) image=ortussolutions/commandbox@sha256:f7c1d5b50db10c1963b1ce8d455b2c96279c68d251f318756ef3169bee6a9950 ;; # :jdk21
esac
docker run --rm -e HOST_UID="$(id -u)" -e HOST_GID="$(id -g)" -e MODE -e LUCEE_ENGINE -e SKIP_TESTBOX -e TESTBOX_VERSION \
  -v "${repo}":/repo:ro -v "${dist}":/dist:ro -v "${repo}/test/out":/out --entrypoint /bin/bash "${image}" \
  -c 'cp -r /repo /work && cd /work && rc=0; bash test/integration.sh /dist || rc=$?; cp -r test/out/. /out/ 2>/dev/null || true; chown -R "${HOST_UID}:${HOST_GID}" /out 2>/dev/null || true; exit $rc'
