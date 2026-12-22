#!/bin/sh
# Downloads the official Flowseal/tg-ws-proxy release (MIT) for Linux x64
# into desktop/runtime/linux-x64/TgWsProxy.
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
VERSION="${TGWS_VERSION:-v1.12.0}"
URL="https://github.com/Flowseal/tg-ws-proxy/releases/download/$VERSION/TgWsProxy_linux_amd64"
OUT="$ROOT/runtime/linux-x64"
mkdir -p "$OUT"
echo "Downloading $URL"
curl -fL --retry 3 "$URL" -o "$OUT/TgWsProxy"
chmod +x "$OUT/TgWsProxy"
echo "Ready: $OUT/TgWsProxy (Flowseal/tg-ws-proxy $VERSION)"
