# Shared SHA-256 verification helpers for desktop runtime downloads.
# Source from POSIX shell scripts: . "$(dirname "$0")/upstream-hash.sh"

upstream_manifest() {
    printf '%s\n' "$(cd "$(dirname "$0")" && pwd)/upstream-hashes.txt"
}

upstream_pinned_hash() {
    asset="$1"
    manifest="$(upstream_manifest)"
    awk -v asset="$asset" '
        length($0) > 66 && substr($0, 65, 2) == "  " {
            name = substr($0, 67)
            if (name == asset) {
                print tolower(substr($0, 1, 64))
                exit
            }
        }
    ' "$manifest"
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
        echo "No pinned SHA-256 for '$asset' in $(upstream_manifest)" >&2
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
