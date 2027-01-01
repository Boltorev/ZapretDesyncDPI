#!/bin/sh
# Builds a self-contained "ZapretDesyncDPI.app" macOS bundle.
#
# Usage (on macOS, after `cargo build --release`):
#   sh ./scripts/build-macos-app.sh [arm64|x86_64|universal] [path/to/ZapretDesyncDPI]
#
# Runtimes (hev-socks5-tunnel from fetch-runtime.sh, official Flowseal
# TgWsProxy from build-tgws.sh) are looked up in desktop/runtime/macos-arm64 and macos-x64.
set -eu

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REPO="$(cd "$ROOT/.." && pwd)"
ARCH="${1:-$(uname -m)}"
case "$ARCH" in
  arm64|aarch64) ARCH="arm64" ;;
  x86_64|amd64)  ARCH="x86_64" ;;
  universal)     ARCH="universal" ;;
  *) echo "Unsupported architecture: $ARCH (expected arm64, x86_64 or universal)" >&2; exit 1 ;;
esac

if [ "$ARCH" = "universal" ]; then
  RUNTIME_SUBDIRS="macos-arm64 macos-x64"
else
  if [ "$ARCH" = "arm64" ]; then
    RUNTIME_SUBDIRS="macos-arm64"
  else
    RUNTIME_SUBDIRS="macos-x64"
  fi
fi

BIN="${2:-${CARGO_TARGET_DIR:-$ROOT/target}/release/ZapretDesyncDPI}"
if [ ! -x "$BIN" ]; then
  echo "Binary not found or not executable: $BIN" >&2
  echo "Build it first: cargo build --release --manifest-path \"$ROOT/Cargo.toml\"" >&2
  exit 1
fi

OUT="$ROOT/dist/ZapretDesyncDPI-$ARCH"
APP="$OUT/ZapretDesyncDPI.app"
rm -rf "$OUT"
mkdir -p "$APP/Contents/MacOS" "$APP/Contents/Resources"

cp "$BIN" "$APP/Contents/MacOS/ZapretDesyncDPI"
chmod +x "$APP/Contents/MacOS/ZapretDesyncDPI"

for sub in $RUNTIME_SUBDIRS; do
  DEST="$APP/Contents/MacOS/runtime/$sub"
  mkdir -p "$DEST"
  HEV="$ROOT/runtime/$sub/hev-socks5-tunnel"
  if [ -f "$HEV" ]; then
    cp "$HEV" "$DEST/hev-socks5-tunnel"
    chmod +x "$DEST/hev-socks5-tunnel"
  else
    echo "Warning: $HEV not found; TUN mode for $sub will be unavailable." >&2
  fi
  TGWS="$ROOT/runtime/$sub/TgWsProxy"
  if [ -f "$TGWS" ]; then
    cp "$TGWS" "$DEST/TgWsProxy"
    chmod +x "$DEST/TgWsProxy"
  fi
done
# Official Flowseal/tg-ws-proxy macOS release is a universal onedir .app.
TGWS_APP="$ROOT/runtime/TgWsProxy.app"
if [ -d "$TGWS_APP" ]; then
  DEST_APP="$APP/Contents/MacOS/runtime/TgWsProxy.app"
  rm -rf "$DEST_APP"
  cp -R "$TGWS_APP" "$DEST_APP"
  chmod +x "$DEST_APP/Contents/MacOS/TgWsProxy"
else
  if ! find "$APP/Contents/MacOS/runtime" -type f -name TgWsProxy | grep -q .; then
    echo "Warning: $TGWS_APP not found; Telegram tab will be unavailable." >&2
  fi
fi

# Third-party notices for the bundled Flowseal/tg-ws-proxy release.
mkdir -p "$APP/Contents/Resources/licenses"
for f in "$ROOT/assets/Flowseal-LICENSE.txt"; do
  [ -f "$f" ] && cp "$f" "$APP/Contents/Resources/licenses/"
done

# Icon: convert our PNG to icns with Apple's tools.
ICON_ENTRY=""
if [ -f "$ROOT/assets/AppIcon.png" ] && command -v iconutil >/dev/null 2>&1; then
  ICONSET="$OUT/AppIcon.iconset"
  mkdir -p "$ICONSET"
  PNG="$ROOT/assets/AppIcon.png"
  for size in 16 32 128 256 512; do
    sips -z "$size" "$size" "$PNG" --out "$ICONSET/icon_${size}x${size}.png" >/dev/null 2>&1 || true
    dbl=$((size * 2))
    sips -z "$dbl" "$dbl" "$PNG" --out "$ICONSET/icon_${size}x${size}@2x.png" >/dev/null 2>&1 || true
  done
  if iconutil -c icns "$ICONSET" -o "$APP/Contents/Resources/AppIcon.icns" >/dev/null 2>&1; then
    ICON_ENTRY="	<key>CFBundleIconFile</key>
	<string>AppIcon</string>"
  fi
fi

if [ -z "${VERSION:-}" ]; then
  VERSION="$(sed -n 's/^version = "\([^"]*\)".*/\1/p' "$ROOT/Cargo.toml" | head -n 1)"
fi
if [ -z "$VERSION" ]; then
  echo "Could not determine VERSION from $ROOT/Cargo.toml" >&2
  exit 1
fi
cat > "$APP/Contents/Info.plist" <<EOF
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
	<key>CFBundleName</key>
	<string>ZapretDesyncDPI</string>
	<key>CFBundleDisplayName</key>
	<string>ZapretDesyncDPI</string>
	<key>CFBundleIdentifier</key>
	<string>com.boltorev.zapretdesyncdpi</string>
	<key>CFBundleExecutable</key>
	<string>ZapretDesyncDPI</string>
	<key>CFBundlePackageType</key>
	<string>APPL</string>
	<key>CFBundleShortVersionString</key>
	<string>${VERSION}</string>
	<key>CFBundleVersion</key>
	<string>${VERSION}</string>
	<key>LSMinimumSystemVersion</key>
	<string>11.0</string>
	<key>NSHighResolutionCapable</key>
	<true/>
${ICON_ENTRY}
</dict>
</plist>
EOF

# README / instructions for first launch.
cat > "$OUT/КАК ЗАПУСТИТЬ НА MAC.txt" <<'EOF'
ZapretDesyncDPI для macOS — универсальная сборка (Apple Silicon + Intel)

1. Распакуйте архив и перетащите «ZapretDesyncDPI.app» в Applications
   (или запускайте прямо из папки).
2. Если macOS пишет «Не удалось открыть, так как разработчик не может быть проверен»:
   • правый клик по «ZapretDesyncDPI.app» → «Открыть» → «Открыть»;
   • или выполните в Терминале:
     xattr -dr com.apple.quarantine "/Applications/ZapretDesyncDPI.app"
3. Запустите «ZapretDesyncDPI» — приложение откроется сразу, без запроса пароля.
   Интерфейс — телефонный (тот же, что в Android-приложении):
   • Главная — большая кнопка включения обхода, пресеты, состояние VPN/SOCKS5;
   • Настройки → Домены — списки доменов;
   • Telegram — WS-прокси TgWsProxy от Flowseal (уже внутри bundle).
4. VPN-режим (TUN) на macOS включён по умолчанию. Нажмите кнопку питания — macOS
   один раз запросит пароль администратора, после чего TUN запустится автоматически.
   Для режима без TUN выключите «VPN-режим (TUN через hev-socks5-tunnel)» в Настройках
   (тогда работает локальный SOCKS5-прокси 127.0.0.1:1080).
   Запасной вариант через Terminal: файл «Запуск с TUN (macOS).command» или команда
     sudo env HOME="$HOME" PATH="$PATH" "/Applications/ZapretDesyncDPI.app/Contents/MacOS/ZapretDesyncDPI" --elevated-start
EOF

# Подпись bundle: Developer ID, если задан MACOS_SIGN_IDENTITY, иначе ad-hoc.
if command -v codesign >/dev/null 2>&1; then
  if [ -n "${MACOS_SIGN_IDENTITY:-}" ]; then
    echo "Code signing with identity: $MACOS_SIGN_IDENTITY"
    codesign --force --deep --options runtime --timestamp --sign "$MACOS_SIGN_IDENTITY" "$APP"
  else
    codesign --force --deep --sign - "$APP" >/dev/null 2>&1 || true
  fi
fi

echo "Built: $APP"
