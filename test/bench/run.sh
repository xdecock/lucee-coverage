#!/bin/bash
# Cost of the recorder per statement: three workloads (a flat loop, deep recursion, a closure run from another file) timed
# with no recording and with the bundle or the agent. Compare two jars to catch a slowdown of the hit path.
# Usage: test/bench/run.sh <label> <none|bundle|agent> [jar] [lucee/lucee image]   (needs docker; jar = lucee-coverage.jar or
# lucee-coverage-agent.jar from `gradle dist`). Prints one JSON line per workload: times of 7 runs, in ms.
# BENCH_QUERY=&max=1 forces the over-budget path (see Recorder.maxEntries). Timings depend on the machine: compare runs made one after the other, on an idle machine.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
label=$1; mode=$2; jar=${3:-}; image=${4:-lucee/lucee:7.1}
. "${repo}/test/lib/images.sh"; image=$(lucee_image "${image}")   # the pinned image (test/lib/images.sh); a full reference passes through
[ "${mode}" = none ] || [ -f "${jar}" ] || { echo "ERROR: ${jar:-<jar>} not found: run gradle dist" >&2; exit 1; }
name="lucee-coverage-bench-${label}-$$"; port=$(shuf -i 30000-39999 -n 1)
tmp=$(mktemp -d)
trap 'docker rm -f "${name}" > /dev/null 2>&1 || true; rm -rf "${tmp}"' EXIT
args=(-v "${here}:/var/www:ro")
case ${mode} in
  bundle)
    . "${repo}/test/lib/config.sh"
    bundle_args "${image}" "$(cd "$(dirname "${jar}")" && pwd)/$(basename "${jar}")" "${tmp}/config.json"
    args+=("${BUNDLE_ARGS[@]}");;
  agent)
    args+=(-v "$(cd "$(dirname "${jar}")" && pwd)/$(basename "${jar}"):/opt/agent.jar:ro" -e "JAVA_TOOL_OPTIONS=-javaagent:/opt/agent.jar");;
esac
docker run -d --name "${name}" --cpus=2 -p "127.0.0.1:${port}:8888" "${args[@]}" "${image}" > /dev/null
for _ in $(seq 60); do curl -s -o /dev/null -m 5 "http://127.0.0.1:${port}/" && break; sleep 2; done
rec=1; [ "${mode}" = none ] && rec=0
for w in flat deep closure; do
  curl -s -m 60 "http://127.0.0.1:${port}/bench.cfm?w=${w}&reps=1&record=${rec}${BENCH_QUERY:-}" > /dev/null  # compiles the pages
  echo "${label} $(curl -s -m 280 "http://127.0.0.1:${port}/bench.cfm?w=${w}&reps=7&record=${rec}${BENCH_QUERY:-}")"
done
