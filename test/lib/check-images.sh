#!/bin/bash
# Fails when test/lib/images.sh and test/lib/images/Dockerfile (the file Dependabot bumps) do not pin the same digest for the same tags, or when the
# default image of bin/offsets-to-report.sh (shipped without test/, so the digest is repeated there) is not one of these pins.
set -uo pipefail
here=$(cd "$(dirname "$0")" && pwd)
. "${here}/images.sh"
declare -A docker=()
while read -r from ref as stage; do
  [ "${from}" = FROM ] || continue
  case "${ref}" in lucee/lucee:*@sha256:*) ;; *) echo "FAIL: ${ref}: not a lucee/lucee:<tag>@sha256:<digest> reference" >&2; exit 1;; esac
  t="${ref#lucee/lucee:}"; docker[${t%%@*}]="${t#*@}"
  [ "${stage}" = lucee-"${t%%@*}" ] || { echo "FAIL: ${ref}: the stage name should be lucee-${t%%@*}" >&2; exit 1; }
done < "${here}/images/Dockerfile"
rc=0
for t in "${!LUCEE_PINS[@]}"; do
  [ "${docker[${t}]:-}" = "${LUCEE_PINS[${t}]}" ] || { echo "FAIL: ${t}: images.sh has ${LUCEE_PINS[${t}]}, images/Dockerfile has ${docker[${t}]:-nothing}" >&2; rc=1; }
done
for t in "${!docker[@]}"; do [ -n "${LUCEE_PINS[${t}]:-}" ] || { echo "FAIL: ${t}: in images/Dockerfile, not in images.sh" >&2; rc=1; }; done
script="${here}/../../bin/offsets-to-report.sh"
pinned=$(grep -oE 'IMAGE:-lucee/lucee:[0-9.]+@sha256:[0-9a-f]{64}' "${script}") || { echo "FAIL: bin/offsets-to-report.sh: no default image pinned by digest" >&2; exit 1; }
t="${pinned#IMAGE:-lucee/lucee:}"; t="${t%%@*}"
[ "${pinned##*@}" = "${LUCEE_PINS[${t}]:-}" ] || { echo "FAIL: ${t}: bin/offsets-to-report.sh has ${pinned##*@}, images.sh has ${LUCEE_PINS[${t}]:-nothing}" >&2; rc=1; }
[ "${rc}" = 0 ] && echo "images: ${#LUCEE_PINS[@]} pins, images.sh and images/Dockerfile agree"
exit "${rc}"
