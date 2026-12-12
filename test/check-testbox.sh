#!/bin/bash
# Checks what TestBox wrote through the generator. Usage: check-testbox.sh <output dir>
out="${1:?usage: check-testbox.sh <output dir>}/testbox-coverage"
failed=0
fail() { echo "FAIL: $1"; failed=1; }

grep -q "Passed" "${1}/testbox.txt" && ! grep -Eq "Failed: [1-9]|Errors: [1-9]" "${1}/testbox.txt" || fail "the specs did not all pass"
[ -s "${out}/sonarqube.xml" ] || fail "TestBox wrote no sonarqube.xml"
# Both branches of Calc.sign ran in the specs: lines 5 and 7 are covered, the final return (line 9) is not.
calc=$(grep -A6 'path="[^"]*/src/Calc.cfc"' "${out}/sonarqube.xml" || true)
for line in 5 7; do
  grep -q "covered=\"true\" lineNumber=\"${line}\"" <<< "${calc}" || fail "Calc.cfc line ${line} should be covered in sonarqube.xml"
done
grep -q 'covered="false" lineNumber="9"' <<< "${calc}" || fail "Calc.cfc line 9 should be executable and not covered in sonarqube.xml"
[ -f "${out}/browser/index.html" ] || fail "TestBox wrote no code browser (browser/index.html)"

if [ "${failed}" = 1 ]; then echo "--- sonarqube.xml"; cat "${out}/sonarqube.xml" 2>/dev/null | head -30; echo "--- testbox.txt"; head -30 "${1}/testbox.txt"; exit 1; fi
echo "OK: TestBox wrote its SonarQube file and code browser from the generator"
