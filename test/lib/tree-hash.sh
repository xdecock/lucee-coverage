# Sourced by test/integration.sh (and test/lib/tree-hash-test.sh).
# tree_sha256 <dir>: the SHA-256 of the sorted "sha256sum" listing of every regular file under <dir> (names and contents); when there are symlinks,
# followed by each link's name, its target and what the target holds (a folder is listed the same way, its own links included). The listing of a
# tree without links is the one of the files alone. <dir> itself must be a folder, not a link. A link back to a folder that holds it is an error.
tree_sha256() {
  [ -d "$1" ] && [ ! -L "$1" ] || { echo "ERROR: $1 is not a folder" >&2; return 1; }
  (
    set -eo pipefail
    cd "$1"
    tree_listing ":$(pwd -P):" | sha256sum | cut -d' ' -f1
  )
}

# tree_listing <folders being listed, as :path:path:>: the listing of the current folder
tree_listing() {
  local link real
  find . -type f -print0 | LC_ALL=C sort -z | xargs -0 -r sha256sum
  find . -type l -print0 | LC_ALL=C sort -z | while IFS= read -r -d '' link; do
    printf 'link %q -> %q\n' "${link}" "$(readlink "${link}")"
    if [ -d "${link}" ]; then
      real=$(cd "${link}" && pwd -P)
      case "$1" in *":${real}:"*) echo "ERROR: ${link} links back to ${real}" >&2; exit 1;; esac
      (cd "${real}" && tree_listing "$1${real}:") || exit 1
    elif [ -f "${link}" ]; then sha256sum < "${link}"
    else echo "dangling or not a file"
    fi
  done
}
