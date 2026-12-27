#!/bin/sh
# Extracts the official Flowseal/tg-ws-proxy release (MIT) from its macOS DMG.
# The release is a universal onedir .app bundle (PyInstaller): keep the whole
# TgWsProxy.app in desktop/runtime/TgWsProxy.app, not just Contents/MacOS.
# The downloaded DMG is verified against upstream-hashes.txt before mounting.
#
# Usage: sh ./scripts/build-tgws.sh [arm64|x86_64]   (universal bundle)
set -eu

. "$(dirname "$0")/upstream-hash.sh"

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
ARCH="${1:-$(uname -m)}"
case "$ARCH" in
  arm64|aarch64|x86_64|amd64|universal) ;;
  *) echo "Unsupported architecture: $ARCH (expected arm64 or x86_64)" >&2; exit 1 ;;
esac

VERSION="${TGWS_VERSION:-v1.12.0}"
URL="https://github.com/Flowseal/tg-ws-proxy/releases/download/$VERSION/TgWsProxy_macos_universal.dmg"
OUT="$ROOT/runtime/TgWsProxy.app"
mkdir -p "$ROOT/runtime"

TMPDIR="$(mktemp -d)"
cleanup() {
  hdiutil detach "$TMPDIR/mnt" >/dev/null 2>&1 || true
  rm -rf "$TMPDIR"
}
trap cleanup EXIT

echo "Downloading $URL"
curl -fL --retry 3 -o "$TMPDIR/TgWsProxy.dmg" "$URL"
upstream_verify "$TMPDIR/TgWsProxy.dmg" "TgWsProxy_macos_universal.dmg"
mkdir -p "$TMPDIR/mnt"
hdiutil attach "$TMPDIR/TgWsProxy.dmg" -nobrowse -readonly -mountpoint "$TMPDIR/mnt" >/dev/null
APP="$(find "$TMPDIR/mnt" -maxdepth 3 -type d -name '*.app' | head -n 1 || true)"
if [ -z "$APP" ] || [ ! -x "$APP/Contents/MacOS/TgWsProxy" ]; then
  echo "TgWsProxy.app not found inside DMG" >&2
  exit 1
fi
rm -rf "$OUT"
cp -R "$APP" "$OUT"
chmod +x "$OUT/Contents/MacOS/TgWsProxy"
echo "Ready: $OUT (Flowseal/tg-ws-proxy $VERSION, universal app bundle)"
