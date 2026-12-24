#!/bin/bash
# test/lib/tree-hash.sh: a change of a file, a link, a link's target or of what the target holds changes the hash; a tree without links hashes as the
# plain listing of its files (the pin of test/integration.sh). Usage: test/lib/tree-hash-test.sh
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
. "${here}/tree-hash.sh"
work=$(mktemp -d); trap 'rm -rf "${work}"' EXIT
fail=0
t="${work}/tree"; mkdir -p "${t}/sub" "${work}/out/d"
echo a > "${t}/a"; echo b > "${t}/sub/b c"; echo one > "${work}/out/f"; echo one > "${work}/out/d/g"
plain=$(cd "${t}" && find . -type f | LC_ALL=C sort | xargs -d '\n' sha256sum | sha256sum | cut -d' ' -f1)
last=$(tree_sha256 "${t}")
if [ "${last}" = "${plain}" ]; then echo "  ok   without links: the listing of the files"; else echo "  FAIL without links"; fail=1; fi
changed() { local now; now=$(tree_sha256 "${t}"); if [ -n "${now}" ] && [ "${now}" != "${last}" ]; then echo "  ok   $1"; else echo "  FAIL $1"; fail=1; fi; last="${now}"; }
ln -s "${work}/out/f" "${t}/lf";    changed "a link to a file is added"
echo two > "${work}/out/f";         changed "the file it points to changes"
ln -sfn "${work}/out/d/g" "${t}/lf"; changed "the link points elsewhere"
ln -s "${work}/out/d" "${t}/ld";    changed "a link to a folder is added"
echo two > "${work}/out/d/g";       changed "a file in that folder changes"
ln -s nowhere "${t}/dangling";      changed "a dangling link is added"
# links inside a linked folder: the same content under another target is a change
echo same > "${work}/out/s1"; echo same > "${work}/out/s2"; mkdir "${work}/out/d1" "${work}/out/d2"; echo same > "${work}/out/d1/x"; echo same > "${work}/out/d2/x"
ln -s ../s1 "${work}/out/d/nf";      changed "a link to a file is added in that folder"
ln -sfn ../s2 "${work}/out/d/nf";    changed "that link points elsewhere, same content"
ln -s ../d1 "${work}/out/d/nd";      changed "a link to a folder is added in that folder"
ln -sfn ../d2 "${work}/out/d/nd";    changed "that link points elsewhere, same content"
ln -s . "${work}/out/d/loop"
if tree_sha256 "${t}" > /dev/null 2>&1; then echo "  FAIL a link back to its folder"; fail=1; else echo "  ok   a link back to its folder is an error"; fi
rm "${work}/out/d/loop"
ln -s "${t}" "${work}/treelink"
if tree_sha256 "${work}/treelink" > /dev/null 2>&1; then echo "  FAIL the folder itself is a link"; fail=1; else echo "  ok   the folder itself must not be a link"; fi
[ "${fail}" = 0 ] && echo PASS || echo FAILED
exit "${fail}"
