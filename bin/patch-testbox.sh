#!/bin/bash
# Lets TestBox's coverage use another generator: options.coverage.generator = "<component path>".
# The generator is created with TestBox's coverage options, so it can read its own (see cfml/TestBoxCoverageGenerator.cfc).
# Usage: patch-testbox.sh [testbox folder]   (default: ./testbox, after `box install`)
# Safe to run again. Written for TestBox 7.2.x and 7.3.x (7.3 picks the provider in loadCoverageGenerator()): it fails (instead of silently doing nothing) when TestBox
# no longer has the line it patches.
set -euo pipefail
dir="${1:-testbox}"
file="${dir}/system/coverage/CoverageService.cfc"
[ -f "${file}" ] || { echo "ERROR: ${file} not found" >&2; exit 1; }

if grep -q "options.coverage.generator" "${file}"; then
  echo "testbox coverage patch already applied"
  exit 0
fi
# 7.2.x ends the method with `return new data.CoverageGenerator();`, 7.3.x with `return new data.CoverageGeneratorFusionReactor();`
# after trying BoxLang: either way the generator option is looked at first.
if grep -q 'private component function loadCoverageGenerator()' "${file}"; then
  anchor='private component function loadCoverageGenerator(){'
  after=1
elif grep -q 'return new data.CoverageGenerator();' "${file}"; then
  anchor='return new data.CoverageGenerator();'
  after=0
else
  echo "ERROR: ${file} has neither loadCoverageGenerator() nor 'return new data.CoverageGenerator();', TestBox changed: update bin/patch-testbox.sh" >&2
  exit 1
fi

patched=$(mktemp)
awk -v anchor="${anchor}" -v after="${after}" '
  function inject() {
    print "\t\t// Local patch (lucee-coverage, bin/patch-testbox.sh): options.coverage.generator names the generator component."
    print "\t\tif ( structKeyExists( getCoverageOptions(), \"generator\" ) && len( getCoverageOptions().generator ) ) {"
    print "\t\t\treturn new \"#getCoverageOptions().generator#\"( getCoverageOptions() );"
    print "\t\t}"
  }
  index($0, anchor) && !done { done = 1; if (after) { print; inject(); next } else { inject() } }
  { print }' "${file}" > "${patched}"
cat "${patched}" > "${file}"
rm -f "${patched}"
grep -q "options.coverage.generator" "${file}" || { echo "ERROR: the patch did not apply to ${file}" >&2; exit 1; }
echo "testbox coverage patch applied"
