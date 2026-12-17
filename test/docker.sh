#!/bin/bash
# Runs test/integration.sh in the CommandBox image, as CI does. Usage: [MODE=agent] [LUCEE_ENGINE=lucee@6.2] test/docker.sh <unzipped release dir>
# The CommandBox image is pinned by digest (it was :latest, tag moves); bump it on purpose: docker buildx imagetools inspect ortussolutions/commandbox:latest
# The checkout is copied first (CommandBox writes into the fixture folder); test/out gets the logs back.
set -euo pipefail
repo=$(cd "$(dirname "$0")/.." && pwd)
dist=$(cd "${1:?usage: docker.sh <unzipped release dir>}" && pwd)
mkdir -p "${repo}/test/out" && chmod 777 "${repo}/test/out"
docker run --rm -e MODE -e LUCEE_ENGINE -e SKIP_TESTBOX -e TESTBOX_VERSION \
  -v "${repo}":/repo:ro -v "${dist}":/dist:ro -v "${repo}/test/out":/out --entrypoint /bin/bash ortussolutions/commandbox@sha256:56636a9ff7b35937d115fb4eaed0843213f53081f5aa2a4f186e29cfb59d0963 \
  -c 'cp -r /repo /work && cd /work && rc=0; bash test/integration.sh /dist || rc=$?; cp -r test/out/. /out/ 2>/dev/null || true; exit $rc'
