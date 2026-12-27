#!/bin/sh
# Downloads the desktop TUN runtime (hev-socks5-tunnel):
#   macOS: runtime/macos-arm64 or runtime/macos-x64
#   Linux: runtime/linux-x64
#
# Telegram helper is the official Flowseal/tg-ws-proxy release:
#   macOS   -> scripts/build-tgws.sh
#   Linux   -> scripts/build-tgws-linux.sh
set -eu

. "$(dirname "$0")/upstream-hash.sh"

HEV_VERSION="${HEV_VERSION:-2.20.0}"
OS="$(uname -s)"
ARCH="${1:-$(uname -m)}"
case "$ARCH" in
    linux-x86_64|linux-x64|linux-amd64)
        ASSET="hev-socks5-tunnel-linux-x86_64"
        SUBDIR="linux-x64"
        ;;
    arm64|aarch64)
        if [ "$OS" = "Linux" ]; then
            ASSET="hev-socks5-tunnel-linux-arm64"
            SUBDIR="linux-arm64"
        else
            ASSET="hev-socks5-tunnel-darwin-arm64"
            SUBDIR="macos-arm64"
        fi
        ;;
    x86_64|amd64)
        if [ "$OS" = "Linux" ]; then
            ASSET="hev-socks5-tunnel-linux-x86_64"
            SUBDIR="linux-x64"
        else
            ASSET="hev-socks5-tunnel-darwin-x86_64"
            SUBDIR="macos-x64"
        fi
        ;;
    *)
        echo "Unsupported architecture: $ARCH (expected arm64, x86_64 or linux-x86_64)" >&2
        exit 1
        ;;
esac

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
RUNTIME="$ROOT/runtime/$SUBDIR"
mkdir -p "$RUNTIME"

HEV="$RUNTIME/hev-socks5-tunnel"
if [ ! -s "$HEV" ]; then
    URL="https://github.com/heiher/hev-socks5-tunnel/releases/download/$HEV_VERSION/$ASSET"
    echo "Downloading $URL"
    curl -fL --retry 3 "$URL" -o "$HEV"
fi
upstream_verify "$HEV" "$ASSET"
chmod +x "$HEV"
echo "Ready: $HEV"

# TgWsProxy (Flowseal/tg-ws-proxy, MIT) is fetched by:
#   macOS -> scripts/build-tgws.sh
#   Linux -> scripts/build-tgws-linux.sh
