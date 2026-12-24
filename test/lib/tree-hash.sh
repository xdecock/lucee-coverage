# Sourced by test/integration.sh (and test/lib/tree-hash-test.sh).
# tree_sha256 <dir>: the SHA-256 of the sorted "sha256sum" listing of every regular file under <dir> (names and contents); when there are symlinks,
# followed by each link's name, its target and what the target holds (the files of a folder, links in it followed). The listing of a tree without
# links is the one of the files alone. <dir> itself must be a folder, not a link.
tree_sha256() {
  [ -d "$1" ] && [ ! -L "$1" ] || { echo "ERROR: $1 is not a folder" >&2; return 1; }
  (
    set -eo pipefail
    cd "$1"
    {
      find . -type f -print0 | LC_ALL=C sort -z | xargs -0 -r sha256sum
      find . -type l -print0 | LC_ALL=C sort -z | while IFS= read -r -d '' link; do
        printf 'link %q -> %q\n' "${link}" "$(readlink "${link}")"
        if [ -d "${link}" ]; then (cd "${link}/" && find -L . -type f -print0 | LC_ALL=C sort -z | xargs -0 -r sha256sum)
        elif [ -f "${link}" ]; then sha256sum < "${link}"
        else echo "dangling or not a file"
        fi
      done
    } | sha256sum | cut -d' ' -f1
  )
}
