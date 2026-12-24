#!/bin/bash
# Prints, from astquirks-expected.txt (the pins of statements.sh), the rows of the contract's table of section 3.7 (astQuirks) with the column "known absent on":
# for each word, the builds where the probe found it ABSENT, and the builds where it could not tell (unknown: the word is left out of capabilities().astQuirks
# there too); "none probed" when no probed build has it absent or unknown. The column is generated, not written by hand, so that it cannot drift from the pins.
# Usage: test/branches/astquirks-table.sh [file]    (default: astquirks-expected.txt next to this script; bash and awk only)
#        test/branches/astquirks-table.sh --check <contract.md> [file]
#   --check reads the table of the contract (the lines "| `word` | ... | cell |") and compares, for each word the pins list, the builds named in the last cell (the version numbers
#   a.b.c.d in it) with the builds of the generated cell: exit 1 with the two lists of each word that differ. A local check: the contract is not in this repository.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
contract=""; [ "${1:-}" = --check ] && { contract="${2:?--check needs the contract file}"; [ -f "${contract}" ] || { echo "ERROR: ${contract} not found" >&2; exit 1; }; shift 2; }
file="${1:-${here}/astquirks-expected.txt}"
if [ -n "${contract}" ]; then
  GENERATED=$("${BASH_SOURCE[0]}" "${file}") || exit 1
  version='[0-9]+\.[0-9]+\.[0-9]+\.[0-9]+'
  every=$(grep -oE "${version}" <<< "${GENERATED}" | LC_ALL=C sort -u || true)
  # builds <cell>: the version numbers a cell names, sorted, as ['a.b.c.d', ...] ("" when none)
  builds() {
    local cell=$1 cut list
    # the builds a cell says the word is present on are not the "absent on" ones
    for cut in '; present on' ', present on' ' present on'; do cell=${cell%%"${cut}"*}; done
    if [[ "${cell}" == *"every probed Lucee"* ]]; then list=${every}; else list=$(grep -oE "${version}" <<< "${cell}" | LC_ALL=C sort -u || true); fi
    [ -z "${list}" ] || printf "['%s']" "${list//$'\n'/"', '"}"
  }
  row='\| `(ast-[a-z-]+)` \|.*\| ([^|]*) \|[[:space:]]*$'
  declare -A rows
  while IFS= read -r line || [ -n "${line}" ]; do
    [[ "${line}" =~ ^${row} ]] && rows[${BASH_REMATCH[1]}]=${BASH_REMATCH[2]}
  done < "${contract}"
  pin='^\| `(ast-[a-z-]+)` \| (.*) \|[[:space:]]*$'
  bad=0
  while IFS= read -r line; do
    [[ "${line}" =~ ${pin} ]] || continue
    word=${BASH_REMATCH[1]}; cell=${BASH_REMATCH[2]}
    [ -n "${rows[${word}]+set}" ] || { echo "${word}: no row in the contract"; bad=1; continue; }
    theirs=$(builds "${rows[${word}]}"); ours=$(builds "${cell}")
    if [ "${theirs}" != "${ours}" ]; then
      said=${rows[${word}]}; said=${said#"${said%%[![:space:]]*}"}; said=${said%"${said##*[![:space:]]}"}
      printf '%s: the contract names %s, the pins give %s\n    contract: %s\n    pins:     %s\n' "${word}" "${theirs:-no build}" "${ours:-no build}" "${said:0:150}" "${cell}"; bad=1
    fi
  done <<< "${GENERATED}"
  if [ "${bad}" = 0 ]; then echo "astquirks-table --check: the contract table is the pins' one"; else echo "astquirks-table --check: the contract table differs from the pins"; fi
  exit "${bad}"
fi
awk '
  /^#/ || NF == 0 { next }
  $1 == "words" { for (i = 2; i <= NF; i++) word[i - 1] = $i; n = NF - 1; next }
  {
    version = $1; builds[++b] = version
    for (i = 2; i <= NF; i++) {
      split($i, part, ":"); kind = part[1]
      if (part[2] == "-") continue
      c = split(part[2], list, ",")
      for (j = 1; j <= c; j++) { state[version, list[j]] = kind; seen[version, list[j]]++ }
    }
  }
  END {
    for (i = 1; i <= n; i++) {
      absent = ""; unknown = ""
      for (k = 1; k <= b; k++) {
        v = builds[k]; w = word[i]
        if (seen[v, w] != 1) { printf "ERROR: %s: the word %s is in %d lists (it must be in exactly one)\n", v, w, seen[v, w] > "/dev/stderr"; bad = 1 }
        if (state[v, w] == "absent") absent = absent (absent == "" ? "" : ", ") v
        if (state[v, w] == "unknown") unknown = unknown (unknown == "" ? "" : ", ") v
      }
      cell = ""
      if (absent != "") cell = "Lucee " absent
      if (unknown != "") cell = cell (cell == "" ? "" : "; ") "not told on Lucee " unknown ": left out"
      if (cell == "") cell = "none probed"
      printf "| `%s` | %s |\n", word[i], cell
    }
    exit bad
  }' "${file}"
