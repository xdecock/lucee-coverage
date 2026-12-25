#!/bin/bash
# The repository has no Python (bash, the usual Unix tools, curl, jq, docker and CFML do the work): fails when a Python file is tracked, or when a tracked
# file that is not documentation (*.md) names python (a call, a heredoc, a "shell: python" step, a shebang).
# Usage: test/lib/no-py.sh [repository]   (needs git)
set -uo pipefail
cd "${1:-$(dirname "$0")/../..}" || exit 1
files=$(git ls-files -- '*.py' '*.pyw' '*.pyc' '*.ipynb') || exit 1
# git grep: 0 found, 1 nothing, anything else an error
found=0; lines=$(git grep -n -I -i -E '(^|[^[:alnum:]_])i?python[0-9.]*([^[:alnum:]_]|$)' -- . ':(exclude)*.md' ':(exclude)test/lib/no-py.sh') || found=$?
[ "${found}" -le 1 ] || exit 1
[ -z "${files}" ] || printf 'Python file: %s\n' ${files}
[ -z "${lines}" ] || printf '%s\n' "${lines}" | sed 's/^/python named: /'
[ -z "${files}${lines}" ] || { echo "no-py: FAILED" >&2; exit 1; }
echo "no-py: ok"
