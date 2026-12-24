# Sourced by the test scripts: the one place where the Lucee images they run are pinned by digest (a tag moves, a digest does not).
#   lucee_image 7.1                  -> lucee/lucee:7.1@sha256:<digest>
#   lucee_image lucee/lucee:7.1      -> the same
#   lucee_image <anything else>      -> unchanged (a full reference, a digest-pinned one, an ad-hoc build: engines-70x.sh, a local image)
#   lucee_tag lucee/lucee:7.1@sha256:<digest>  -> 7.1 (the tag of an image reference, digest or not)
# To bump a pin: edit the digest here AND in test/lib/images/Dockerfile (test/lib/check-images.sh fails when they differ). Dependabot's docker ecosystem
# proposes the bump for that Dockerfile; apply the same digest here. Digests were read from the images pulled from Docker Hub (the manifest list, all platforms).

declare -gA LUCEE_PINS=(
  [5.3]=sha256:f742e8e7020cee8d6987771b7c1f9f8897e0e9233c811ba262c159a1bfbd74a8
  [5.4]=sha256:d6ff60bee668855333646b08cc255483483a020904eec80722a3dc546e6fe425
  [6.0]=sha256:9c080311d11ac964221a8e9134f40a5f8fcfa48b972defb7d59a46493e24b983
  [6.1]=sha256:a0a0ce84fe42d72840d58f3f5ea0cbb2efe7c52be59bc077fefc061370ddbeb2
  [6.2]=sha256:b20a2aec125e8f5abda06abdd3c1f4f731bf9c97094a20d00008bf9bdab2db88
  [7.0]=sha256:2f1b0fb4898d9d8859bd1cb7913069d958749f12bb4e7cac263e5ece77ae193a
  [7.1]=sha256:b8ca8a11182e88606b868e630581cebc104eed90cd65cf79886eff3d9a0b0330
  [8.0]=sha256:7ac42c1da02052959301532339d0b7816e0393bddf559a612dae61c4b5e1d612
)

lucee_image() {
  local t="${1#lucee/lucee:}"
  if [ -n "${LUCEE_PINS[${t}]:-}" ]; then printf 'lucee/lucee:%s@%s\n' "${t}" "${LUCEE_PINS[${t}]}"; else printf '%s\n' "$1"; fi
}

lucee_tag() {
  local t="${1%%@*}"
  printf '%s\n' "${t##*[:/]}"
}
