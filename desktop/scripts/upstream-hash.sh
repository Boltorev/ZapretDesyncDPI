# Shared SHA-256 verification helpers for desktop runtime downloads.
# Source from POSIX shell scripts: . "$(dirname "$0")/upstream-hash.sh"

if [ -n "${BASH_SOURCE:-}" ]; then
    _upstream_hash_src="$BASH_SOURCE"
else
    _upstream_hash_src="$0"
fi
UPSTREAM_HASH_MANIFEST="$(CDPATH= cd -- "$(dirname -- "$_upstream_hash_src")" && pwd)/upstream-hashes.txt"
unset _upstream_hash_src

upstream_manifest() {
    printf '%s\n' "$UPSTREAM_HASH_MANIFEST"
}

upstream_pinned_hash() {
    asset="$1"
    awk -v asset="$asset" '
        length($0) > 66 && substr($0, 65, 2) == "  " {
            name = substr($0, 67)
            if (name == asset) {
                print tolower(substr($0, 1, 64))
                exit
            }
        }
    ' "$UPSTREAM_HASH_MANIFEST"
}

upstream_sha256() {
    file="$1"
    if command -v sha256sum >/dev/null 2>&1; then
        sha256sum "$file" | awk '{print tolower($1)}'
    else
        shasum -a 256 "$file" | awk '{print tolower($1)}'
    fi
}

upstream_verify() {
    file="$1"
    asset="$2"
    expected="$(upstream_pinned_hash "$asset")"
    if [ -z "$expected" ]; then
        echo "No pinned SHA-256 for '$asset' in $UPSTREAM_HASH_MANIFEST" >&2
        exit 1
    fi
    if [ ! -f "$file" ]; then
        echo "File to verify is missing: $file" >&2
        exit 1
    fi
    actual="$(upstream_sha256 "$file")"
    if [ "$actual" != "$expected" ]; then
        echo "SHA-256 mismatch for $asset ($file): expected $expected, got $actual" >&2
        exit 1
    fi
    echo "SHA-256 OK: $asset"
}
