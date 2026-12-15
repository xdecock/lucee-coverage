#!/bin/bash
# Checks the branches inside expressions (ternary, && and ||, ?:) that the Java agent started with the "expressions" argument
# counts, on Lucee 7.0.0.296+ in Docker: expressions/expected.txt lists them for fixtures called with known arguments.
# Usage: [UPDATE=1] test/branches/expressions.sh [image ...]   (default lucee/lucee:7.1; needs docker and the agent: gradle dist)
# Every image must give the same listing (Lucee 7.0 gives a shorter one: its AST has the wrong alternate for a nested ternary,
# so those lines are reported as not measurable, which is the safe answer). UPDATE=1 rewrites expected.txt from the first one: read the diff before committing it.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
repo=$(cd "${here}/../.." && pwd)
agent="${repo}/build/libs/lucee-coverage-agent.jar"
[ -f "${agent}" ] || { echo "ERROR: ${agent} not found: run gradle dist" >&2; exit 1; }
images=("$@"); [ ${#images[@]} -gt 0 ] || images=(lucee/lucee:7.1)
names=(); trap 'for n in "${names[@]}"; do docker rm -f "$n" > /dev/null 2>&1; done' EXIT
failed=0; first=1
for image in "${images[@]}"; do
  name="lucee-coverage-expressions-$$-${#names[@]}"; names+=("${name}"); port=$(shuf -i 20000-29999 -n 1)
  docker run -d --name "${name}" -p "${port}:8888" -e LUCEE_JAVA_OPTS="-Xmx512m -javaagent:/agent/lucee-coverage-agent.jar=expressions" \
    -v "$(dirname "${agent}"):/agent:ro" -v "${repo}/cfml:/cfml:ro" -v "${here}/expressions:/var/www:ro" "${image}" > /dev/null
  for _ in $(seq 60); do curl -s -o /dev/null "http://127.0.0.1:${port}/" && break; sleep 2; done
  actual=$(curl -s -m 120 "http://127.0.0.1:${port}/run.cfm")
  docker rm -f "${name}" > /dev/null
  if grep -q 'lucee-err' <<< "${actual}"; then
    echo "FAIL: ${image}: the page failed: $(sed -n '/>Message</,/<\/td>/p' <<< "${actual}" | sed 's/<[^>]*>//g' | tr -s ' \t\n' ' ' | cut -c1-300)"; failed=1; continue
  fi
  if [ "${first}" = 1 ] && [ "${UPDATE:-}" = 1 ]; then
    printf '%s\n' "${actual}" > "${here}/expressions/expected.txt"; echo "expressions: expected.txt rewritten from ${image}"
  fi
  first=0
  if diff <(printf '%s\n' "${actual}") "${here}/expressions/expected.txt" > /tmp/expressions-diff.$$; then
    echo "${image}: the branches inside expressions are the expected ones"
  else
    echo "FAIL: ${image}"; head -40 /tmp/expressions-diff.$$; failed=1
  fi
  rm -f /tmp/expressions-diff.$$
done
exit "${failed}"
