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
[ "${files}" = 'filename="src/Calc.cfc" filename="src/Caller.cfc" filename="src/Closures.cfc" filename="src/TagCalc.cfc" filename="src/page.cfm" filename="src/unused.cfm" ' ] || { echo "FAIL: unexpected files: ${files}"; failed=1; }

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
# A closure runs while another component's method is on the stack: its statements still belong to the file that defines it.
expect src/Closures.cfc 4 1 "the return of the closure ran"
expect src/Closures.cfc 5 1 "the first statement of the closure ran, called from Caller.cfc"
expect src/Closures.cfc 6 1 "the second statement of the closure ran, called from Caller.cfc"
expect src/Caller.cfc 4 1 "the call of the closure ran, once"
expect src/Caller.cfc 8 none "no statement there: the closure's offsets must not be read as offsets of the caller"
expect src/unused.cfm 1 0 "a template no one ran is counted at 0"
expect src/unused.cfm 2 0 "a template no one ran is counted at 0"

# A component outside the agent's include folders is compiled without the log calls: no statement at all. Everywhere else it has two.
vendor=$(grep -io '"vendorExecutable":[-0-9]*' "${out}/response.json" | grep -o '[-0-9]*$')
if [ "${MODE:-bundle}" = agent-include ]; then
  [ "${vendor}" = 0 ] || { echo "FAIL: vendor/Lib.cfc is outside the include folders, expected 0 executable statements, got '${vendor}'"; failed=1; }
else
  [ -n "${vendor}" ] && [ "${vendor}" -gt 0 ] || { echo "FAIL: vendor/Lib.cfc should be instrumented, got '${vendor}' executable statements"; failed=1; }
fi

# offsets.json: the statements behind the line figures. Folded back into lines they must give exactly the hits Cobertura reports.
offsets="${out}/coverage/offsets.json"
here=$(cd "$(dirname "$0")" && pwd)
if [ ! -f "${offsets}" ]; then
  echo "FAIL: ${offsets} was not written"; failed=1
else
  [ "$(jq -r '.version' "${offsets}")" = 1 ] || { echo "FAIL: offsets.json version is not 1"; failed=1; }
  [ "$(jq -r '.files | keys | join(" ")' "${offsets}")" = 'src/Calc.cfc src/Caller.cfc src/Closures.cfc src/TagCalc.cfc src/page.cfm src/unused.cfm' ] || { echo "FAIL: offsets.json lists unexpected files"; failed=1; }
  for f in src/Calc.cfc src/TagCalc.cfc src/page.cfm src/unused.cfm; do
    # keys come in source order
    [ "$(jq -c --arg f "$f" '.files[$f].offsets | keys_unsorted | map(tonumber)' "${offsets}")" = "$(jq -c --arg f "$f" '.files[$f].offsets | keys_unsorted | map(tonumber) | sort' "${offsets}")" ] \
      || { echo "FAIL: ${f}: offsets are not in source order"; failed=1; }
    declare -A perline=()
    while read -r off n; do
      line=$(( $(head -c "${off}" "${here}/fixtures/${f}" | tr -cd '\n' | wc -c) + 1 ))
      perline[${line}]=$(( ${perline[${line}]:-0} + n ))
    done < <(jq -r --arg f "$f" '.files[$f].offsets | to_entries[] | "\(.key) \(.value)"' "${offsets}")
    for line in "${!perline[@]}"; do
      expected=$(hits "${f}" "${line}")
      [ "${perline[${line}]}" = "${expected}" ] || { echo "FAIL: ${f} line ${line}: offsets.json adds up to ${perline[${line}]}, cobertura.xml says ${expected}"; failed=1; }
    done
    # ... and every executable line of the report has at least one offset
    for line in $(grep -o "filename=\"${f}\".*" "${xml}" | head -1 | grep -o 'line number="[0-9]*"' | grep -o '[0-9]*'); do
      [ -n "${perline[${line}]+set}" ] || { echo "FAIL: ${f} line ${line} is in cobertura.xml but has no offset in offsets.json"; failed=1; }
    done
    unset perline
  done
  # a template no one ran: every statement is listed, none was hit
  [ "$(jq '[.files["src/unused.cfm"].offsets[] | select(. > 0)] | length' "${offsets}")" = 0 ] || { echo "FAIL: src/unused.cfm has hits in offsets.json"; failed=1; }
  [ "$(jq '.files["src/unused.cfm"].offsets | length' "${offsets}")" -gt 0 ] || { echo "FAIL: src/unused.cfm has no offsets in offsets.json"; failed=1; }
fi

grep -Eq '^Total coverage: [0-9]+\.[0-9]{2}%$' "${summary}" || { echo "FAIL: no 'Total coverage' line in summary.txt"; failed=1; }
! grep -q SKIPPED "${summary}" || { echo "FAIL: nothing should be skipped:"; cat "${summary}"; failed=1; }

if [ "${failed}" = 1 ]; then echo "--- cobertura.xml"; cat "${xml}"; exit 1; fi
echo "OK: $(head -1 "${summary}") - $(sed -n 2p "${summary}")"
