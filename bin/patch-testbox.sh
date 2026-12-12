#!/bin/bash
# Lets TestBox's coverage use another generator: options.coverage.generator = "<component path>".
# The generator is created with TestBox's coverage options, so it can read its own (see cfml/TestBoxCoverageGenerator.cfc).
# Usage: patch-testbox.sh [testbox folder]   (default: ./testbox, after `box install`)
# Safe to run again. Written for TestBox 7.2.x: it fails (instead of silently doing nothing) when TestBox
# no longer has the line it patches.
set -euo pipefail
dir="${1:-testbox}"
file="${dir}/system/coverage/CoverageService.cfc"
[ -f "${file}" ] || { echo "ERROR: ${file} not found" >&2; exit 1; }

if grep -q "options.coverage.generator" "${file}"; then
  echo "testbox coverage patch already applied"
  exit 0
fi
if ! grep -q 'return new data.CoverageGenerator();' "${file}"; then
  echo "ERROR: ${file} has no 'return new data.CoverageGenerator();', TestBox changed: update bin/patch-testbox.sh" >&2
  exit 1
fi

patched=$(mktemp)
awk '
  /^[[:space:]]*return new data\.CoverageGenerator\(\);/ && !done {
    print "\t\t// Local patch (lucee-coverage, bin/patch-testbox.sh): options.coverage.generator names the generator component."
    print "\t\tif ( structKeyExists( getCoverageOptions(), \"generator\" ) && len( getCoverageOptions().generator ) ) {"
    print "\t\t\treturn new \"#getCoverageOptions().generator#\"( getCoverageOptions() );"
    print "\t\t}"
    done = 1
  }
  { print }' "${file}" > "${patched}"
cat "${patched}" > "${file}"
rm -f "${patched}"
echo "testbox coverage patch applied"
