#!/bin/bash
# Lets TestBox's coverage use another generator: options.coverage.generator = "<component path>".
# The generator is created with TestBox's coverage options, so it can read its own (see cfml/TestBoxCoverageGenerator.cfc).
# Run it on the installed testbox folder after `box install`; safe to run again. Written for the version in box.json:
# it fails (instead of silently doing nothing) when TestBox no longer has the code it patches.
set -e
dir="${1:-testbox}"
file="${dir}/system/coverage/CoverageService.cfc"
if grep -q "options.coverage.generator" "${file}"; then
  echo "testbox coverage patch already applied"
  exit 0
fi
if ! grep -q 'return new data.CoverageGenerator();' "${file}"; then
  echo "ERROR: ${file} has no 'return new data.CoverageGenerator();', TestBox changed: update bin/patch-testbox.sh" >&2
  exit 1
fi
python3 - "${file}" <<'PY'
import sys
p = sys.argv[1]
s = open(p, encoding="utf-8", newline="").read()
old = "\t\treturn new data.CoverageGenerator();"
new = ("\t\t// Local patch (bin/patch-testbox.sh): options.coverage.generator names the generator component.\n"
       "\t\tif ( structKeyExists( getCoverageOptions(), \"generator\" ) && len( getCoverageOptions().generator ) ) {\n"
       "\t\t\treturn new \"#getCoverageOptions().generator#\"( getCoverageOptions() );\n"
       "\t\t}\n"
       "\t\treturn new data.CoverageGenerator();")
assert s.count(old) == 1
open(p, "w", encoding="utf-8", newline="").write(s.replace(old, new))
PY
echo "testbox coverage patch applied"
