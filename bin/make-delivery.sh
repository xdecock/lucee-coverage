#!/bin/bash
# Assembles a delivery folder of a build for people who try it without building it: the agent jar, the CommandBox module zip, cfml/, the
# analysis design note, a README and sha256sums. It checks what a hand-made folder gets wrong: the zip must be the CommandBox module (not the
# plain distribution archive), the jar and the zip must be those of the commit, cfml/ must be the repository's, the tree must be clean.
#
# Usage: bin/make-delivery.sh --out DIR [--notes FILE] [--supersedes NAME[,NAME...]] [--not-run TEXT] [--allow-dirty] [--force]
#   --out DIR         where the folder lucee-coverage-<sha>/ is created (required)
#   --notes FILE      markdown that goes after the header of the README: what changed, the checks, the known bugs (the part that is a human's)
#   --supersedes ...  names of older folders, listed in the README header
#   --not-run TEXT    one line for the README: what was NOT run on this commit
#   --allow-dirty     accept a working tree with changes (the README says so)
#   --force           replace an existing folder of the same name
# Run it from the repository (or a worktree: set REPO=<path of the built checkout> to take the artifacts of another checkout) after:
#   gradle test dist commandboxModule -Pversion=0.0.0-local -PgitSha=$(git rev-parse --short HEAD)
# which leaves build/libs/lucee-coverage-agent.jar and build/commandbox/commandbox-lucee-coverage-0.0.0-local+<sha>.zip.
set -euo pipefail

here=$(cd "${REPO:-$(dirname "$0")/..}" && pwd)
out=""; notes=""; supersedes=""; notrun=""; dirty=0; force=0
while [ $# -gt 0 ]; do
  case "$1" in
    --out) out="${2:?--out needs a directory}"; shift 2;;
    --notes) notes="${2:?--notes needs a file}"; shift 2;;
    --supersedes) supersedes="${2:?--supersedes needs names}"; shift 2;;
    --not-run) notrun="${2:?--not-run needs a text}"; shift 2;;
    --allow-dirty) dirty=1; shift;;
    --force) force=1; shift;;
    -h|--help) sed -n '2,20p' "$0"; exit 0;;
    *) echo "unknown option: $1" >&2; exit 2;;
  esac
done
[ -n "${out}" ] || { echo "ERROR: --out DIR is required" >&2; exit 2; }
mkdir -p "${out}"; out=$(cd "${out}" && pwd)   # absolute: the script changes directory
[ -z "${notes}" ] || notes=$(cd "$(dirname "${notes}")" 2>/dev/null && pwd)/$(basename "${notes}")
[ -z "${notes}" ] || [ -f "${notes}" ] || { echo "ERROR: ${notes} not found" >&2; exit 2; }

fail() { echo "ERROR: $*" >&2; exit 1; }
cd "${here}"
git rev-parse --git-dir > /dev/null 2>&1 || fail "${here} is not a git checkout"
sha=$(git rev-parse --short HEAD)
branch=$(git rev-parse --abbrev-ref HEAD)
state="clean"
if [ -n "$(git status --porcelain --untracked-files=no)" ]; then
  [ "${dirty}" = 1 ] || fail "the working tree has changes: commit them, or pass --allow-dirty (the README will say so)"
  state="WORKING TREE WITH UNCOMMITTED CHANGES"
fi
sigstatus=$(git log -1 --format=%G? HEAD)
case "${sigstatus}" in G) sig="signed";; N) sig="not signed";; *) sig="signature status ${sigstatus}";; esac

jar="build/libs/lucee-coverage-agent.jar"
zip="build/commandbox/commandbox-lucee-coverage-0.0.0-local+${sha}.zip"
[ -f "${jar}" ] || fail "${jar} not found: run gradle dist"
[ -f "${zip}" ] || fail "${zip} not found: run gradle commandboxModule -PgitSha=${sha} (a zip of another commit does not count)"

# the zip is the module, not the distribution archive
unzip -l "${zip}" | grep -q 'commandbox-lucee-coverage/ModuleConfig.cfc' || fail "${zip} is not the CommandBox module (no commandbox-lucee-coverage/ModuleConfig.cfc)"
# the jar is an agent
unzip -p "${jar}" META-INF/MANIFEST.MF | grep -q '^Premain-Class: io.github.xdecock.luceecoverage.agent.Agent' || fail "${jar} has no agent Premain-Class"
# the artifacts were built after the commit (an older jar is a build of another commit)
ct=$(git log -1 --format=%ct HEAD)
for f in "${jar}" "${zip}"; do
  mt=$(stat -c %Y "${f}")
  [ "${mt}" -ge "${ct}" ] || fail "${f} is older than commit ${sha}: rebuild"
done
# the zip carries the jar and cfml of this commit
tmp=$(mktemp -d); trap 'rm -rf "${tmp}"' EXIT
unzip -q "${zip}" -d "${tmp}"
zjar=$(find "${tmp}" -name 'lucee-coverage-agent*.jar' | head -1)
[ -n "${zjar}" ] || fail "the module zip has no agent jar"
cmp -s "${zjar}" "${jar}" || fail "the agent jar inside the module zip is not ${jar}: rebuild both from the same commit"
if [ -d "${tmp}/commandbox-lucee-coverage/cfml" ]; then
  diff -r "${tmp}/commandbox-lucee-coverage/cfml" cfml > /dev/null || fail "the cfml/ inside the module zip differs from the repository's"
fi

dest="${out}/lucee-coverage-${sha}"
if [ -e "${dest}" ]; then
  [ "${force}" = 1 ] || fail "${dest} exists (--force replaces it)"
  rm -rf "${dest}"
fi
mkdir -p "${dest}"
cp "${jar}" "${dest}/lucee-coverage-agent-${sha}.jar"
cp "${zip}" "${dest}/"
cp -r cfml "${dest}/cfml"
[ ! -f docs/java-analysis.md ] || cp docs/java-analysis.md "${dest}/"
diff -r cfml "${dest}/cfml" > /dev/null || fail "cfml/ was not copied exactly"

{
  echo "# lucee-coverage, build of commit ${sha}"
  echo
  echo "Local, **unpushed** build (branch \`${branch}\`, commit \`${sha}\`, ${sig}, tree ${state}). Built from the repository, nothing here needs building."
  if [ -n "${supersedes}" ]; then
    echo "Supersedes: $(echo "${supersedes}" | sed 's/,/, /g; s/[^, ][^,]*/`&`/g')."
  fi
  echo "Commits in this build, newest first:"
  echo
  git log --format='- `%h` %s' -12 HEAD
  echo
  if [ -n "${notes}" ]; then cat "${notes}"; echo; fi
  if [ -n "${notrun}" ]; then echo "**Not run on this commit:** ${notrun}"; echo; fi
  echo "Contents: \`lucee-coverage-agent-${sha}.jar\`, the CommandBox module zip, \`cfml/\` (exactly the repository's \`cfml/\` at this commit), \`java-analysis.md\`, \`sha256sums\` (check with \`sha256sum -c sha256sums\` from this folder)."
} > "${dest}/README.md"

# the files to sum, in an array (a name with a space or a glob character stays one word); NUL separated from find
sums=("lucee-coverage-agent-${sha}.jar" "commandbox-lucee-coverage-0.0.0-local+${sha}.zip")
[ ! -f "${dest}/java-analysis.md" ] || sums+=(java-analysis.md)
while IFS= read -r -d '' f; do sums+=("${f}"); done < <(cd "${dest}" && find cfml -type f -print0 | LC_ALL=C sort -z)
sums+=(README.md)
( cd "${dest}" && sha256sum -- "${sums[@]}" > sha256sums && sha256sum -c sha256sums > /dev/null ) || fail "the checksums do not verify"

echo "created ${dest}"
ls "${dest}"
