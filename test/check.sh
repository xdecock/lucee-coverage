#!/bin/bash
# Checks the reports the fixture run wrote: which lines ran, which did not, what the summary says.
# Usage: check.sh <output dir>
out="${1:?usage: check.sh <output dir>}"
xml="${out}/coverage/cobertura.xml"
summary="${out}/coverage/summary.txt"
failed=0

# hits <file> <line>: the hit count Cobertura gives that line ("none" when the line isn't listed)
hits() {
  awk -v f="$1" -v n="$2" '
    index($0, "filename=\"" f "\"") { inside = 1 }
    inside && match($0, "<line number=\"" n "\" hits=\"[0-9]+\"") { s = substr($0, RSTART, RLENGTH); gsub(/.*hits="|"/, "", s); print s; found = 1; exit }
    inside && /<\/class>/ { inside = 0 }
    END { if (!found) print "none" }' "${xml}"
}
# expect <file> <line> <hits|ran> <why>; "ran" means at least one hit: Lucee logs a tag such as <cfset> as
# two statements, so a line of a tag template can count more than once.
expect() {
  actual=$(hits "$1" "$2")
  if [ "$3" = ran ]; then ok=$([ "${actual}" != none ] && [ "${actual}" -gt 0 ] && echo y || echo n); else ok=$([ "${actual}" = "$3" ] && echo y || echo n); fi
  if [ "${ok}" != y ]; then echo "FAIL: $1 line $2 ($4): expected $3 hit(s), got ${actual}"; failed=1; fi
}

files=$(grep -o 'filename="[^"]*"' "${xml}" | LC_ALL=C sort | tr '\n' ' ')
[ "${files}" = 'filename="src/Calc.cfc" filename="src/TagCalc.cfc" filename="src/page.cfm" filename="src/unused.cfm" ' ] || { echo "FAIL: unexpected files: ${files}"; failed=1; }

expect src/page.cfm 1 ran "the first cfset ran"
expect src/page.cfm 3 ran "the loop body ran"
expect src/page.cfm 6 0 "the body of a cfif that is false is executable and did not run"
expect src/Calc.cfc 5 1 "the n > 0 branch ran once"
expect src/Calc.cfc 7 0 "the n < 0 branch did not run"
expect src/Calc.cfc 9 0 "the final return did not run"
# A tag component: Lucee 5 and 6.0/6.1 count script components 10 characters off, but not tag components.
expect src/TagCalc.cfc 4 ran "the cfif ran"
expect src/TagCalc.cfc 5 ran "the cfreturn in the true branch ran"
expect src/TagCalc.cfc 7 0 "the final cfreturn did not run"
expect src/unused.cfm 1 0 "a template no one ran is counted at 0"
expect src/unused.cfm 2 0 "a template no one ran is counted at 0"

grep -Eq '^Total coverage: [0-9]+\.[0-9]{2}%$' "${summary}" || { echo "FAIL: no 'Total coverage' line in summary.txt"; failed=1; }
! grep -q SKIPPED "${summary}" || { echo "FAIL: nothing should be skipped:"; cat "${summary}"; failed=1; }

if [ "${failed}" = 1 ]; then echo "--- cobertura.xml"; cat "${xml}"; exit 1; fi
echo "OK: $(head -1 "${summary}") - $(sed -n 2p "${summary}")"
