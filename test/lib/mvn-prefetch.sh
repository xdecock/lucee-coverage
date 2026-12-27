#!/bin/bash
# The Maven files an engine image lacks and Lucee downloads from Maven Central on first use, fetched ahead: Central rate-limits CI runners (429) and the tag
# then fails to load ("Failed to load class"). Today: Lucee 8.0, whose PDF extension (cfdocument) comes without commons-io and xml-apis.
# Usage: mvn-prefetch.sh TAG DIR. Fills DIR (files already there with the right checksum are kept) from Google's mirror of Central, then Central itself,
# and prints one artifact folder per line, relative to DIR: mount each on the same folder under lucee-server/mvn. Prints nothing for other tags.
# Exit status 1 when a file cannot be had or is not the pinned one. A new image digest may need other files: run its suites without network to find them.
set -uo pipefail
[ "$1" = 8.0 ] || exit 0
dir="$2"
repos=(https://maven-central.storage-download.googleapis.com/maven2 https://repo1.maven.org/maven2)
files=(
  '484a939fff5310b8cb5c6b9029c2dcf155d3f93b8b8d6285f3f56bb2ba09fc49 commons-io/commons-io/2.17.0/commons-io-2.17.0.pom'
  '4aa4ca48f3dfd30b78220b7881d8cb93eac4093ec94361b6befa9487998a550b commons-io/commons-io/2.17.0/commons-io-2.17.0.jar'
  '80eb61b0c87fdd826a069313b28b672da3f1885832da447b51e6e8a6197e7ecb org/apache/commons/commons-parent/74/commons-parent-74.pom'
  '09a82ff150ac86bfa31145e0a6afd89a02e4504785f5da112e4fae1425020e92 xml-apis/xml-apis/1.4.01/xml-apis-1.4.01.pom'
  'a840968176645684bb01aed376e067ab39614885f9eee44abe35a5f20ebe7fad xml-apis/xml-apis/1.4.01/xml-apis-1.4.01.jar'
  '1b5939a9310a59c0df0c03726721d5fc9521e87d6c203bfa7220bae82a30d9e8 xml-apis/xml-apis-ext/1.3.04/xml-apis-ext-1.3.04.pom'
  'd0b4887dc34d57de49074a58affad439a013d0baffa1a8034f8ef2a5ea191646 xml-apis/xml-apis-ext/1.3.04/xml-apis-ext-1.3.04.jar'
)
sum() { sha256sum "$1" 2>/dev/null | cut -d' ' -f1; }
for entry in "${files[@]}"; do
  want="${entry%% *}"; f="${entry#* }"
  if [ "$(sum "${dir}/${f}")" != "${want}" ]; then
    mkdir -p "$(dirname "${dir}/${f}")"
    for repo in "${repos[@]}"; do
      curl -fsS --retry 3 --retry-delay 5 --max-time 120 -o "${dir}/${f}.part" "${repo}/${f}" && [ "$(sum "${dir}/${f}.part")" = "${want}" ] && break
      rm -f "${dir}/${f}.part"
    done
    [ -f "${dir}/${f}.part" ] || { echo "mvn-prefetch: ${f} could not be fetched with the pinned checksum" >&2; exit 1; }
    mv "${dir}/${f}.part" "${dir}/${f}"
  fi
done
for entry in "${files[@]}"; do dirname "${entry#* }"; done | sort -u
