#!/bin/sh
# Packages the macOS universal release zip with the same layout as the 2.3.0 release.
# Expects build-macos-app.sh universal to have produced dist/ZapretDesyncDPI-universal.
# Usage: sh ./scripts/package-macos.sh <version>
set -eu

VERSION="${1:?usage: package-macos.sh <version>}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REPO="$(cd "$ROOT/.." && pwd)"
APP_SRC="$ROOT/dist/ZapretDesyncDPI-universal/ZapretDesyncDPI.app"
name="ZapretDesyncDPI-$VERSION-macOS-universal"
stage="$ROOT/dist/$name"
zip="$ROOT/dist/$name.zip"
NOTES="$REPO/docs/releases/release-notes-$VERSION.md"
[ -f "$NOTES" ] || NOTES="$REPO/release-notes-$VERSION.md"

[ -d "$APP_SRC" ] || { echo "macOS app bundle not found: $APP_SRC" >&2; exit 1; }
for p in \
  "$ROOT/README.md" \
  "$NOTES" \
  "$REPO/THIRD_PARTY_NOTICES.md" \
  "$REPO/LICENSE"; do
  [ -f "$p" ] || { echo "Required packaging input is missing: $p" >&2; exit 1; }
done

# Нотаризация macOS: включается только при наличии учётных данных Apple.
if [ -n "${MACOS_NOTARY_APPLE_ID:-}" ] && [ -n "${MACOS_NOTARY_TEAM_ID:-}" ] && \
   [ -n "${MACOS_NOTARY_PASSWORD:-}" ] && [ -n "${MACOS_SIGN_IDENTITY:-}" ]; then
  echo "Notarizing ZapretDesyncDPI.app..."
  notarize_dir="$(mktemp -d)"
  ditto -c -k --keepParent "$APP_SRC" "$notarize_dir/notarize.zip"
  xcrun notarytool submit "$notarize_dir/notarize.zip" \
    --apple-id "$MACOS_NOTARY_APPLE_ID" \
    --team-id "$MACOS_NOTARY_TEAM_ID" \
    --password "$MACOS_NOTARY_PASSWORD" \
    --wait
  xcrun stapler staple "$APP_SRC"
  rm -rf "$notarize_dir"
fi

rm -rf "$stage"
mkdir -p "$stage"
cp -R "$APP_SRC" "$stage/ZapretDesyncDPI.app"
cp "$ROOT/README.md" "$stage/README.md"
cp "$NOTES" "$stage/release-notes-$VERSION.md"
cp "$REPO/THIRD_PARTY_NOTICES.md" "$stage/THIRD_PARTY_NOTICES.md"
cp "$REPO/LICENSE" "$stage/LICENSE"

cat > "$stage/Запустить ZapretDesyncDPI.command" <<'EOF'
#!/bin/sh
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
APP="$DIR/ZapretDesyncDPI.app"
if [ ! -d "$APP" ]; then
  APP="/Applications/ZapretDesyncDPI.app"
fi
xattr -dr com.apple.quarantine "$APP" 2>/dev/null || true
echo "Запуск ZapretDesyncDPI (обычный режим, без прав администратора)..."
open "$APP"
EOF

cat > "$stage/Запуск с TUN (macOS).command" <<'EOF'
#!/bin/sh
set -e
DIR="$(cd "$(dirname "$0")" && pwd)"
APP="$DIR/ZapretDesyncDPI.app"
if [ ! -d "$APP" ]; then
  APP="/Applications/ZapretDesyncDPI.app"
fi
BIN="$APP/Contents/MacOS/ZapretDesyncDPI"
if [ ! -x "$BIN" ]; then
  echo "Не найден $BIN. Перетащите ZapretDesyncDPI.app в Applications или положите рядом с этим файлом." >&2
  exit 1
fi
xattr -dr com.apple.quarantine "$APP" 2>/dev/null || true
echo "Запуск ZapretDesyncDPI с правами администратора (VPN/TUN)."
echo "Введите пароль macOS в Терминале (символы пароля не отображаются)."
echo "Окно Терминала можно свернуть; не закрывайте его, пока приложение запущено."
echo
exec sudo env HOME="$HOME" PATH="$PATH" "$BIN" --elevated-start
EOF

cat > "$stage/Как открыть на MAC.txt" <<EOF
ZapretDesyncDPI $VERSION для macOS — универсальная сборка (Apple Silicon + Intel)

Быстрый запуск:
1. Распакуйте архив и перетащите ZapretDesyncDPI.app в папку Applications.
2. Если macOS пишет, что приложение повреждено/не открывается, выполните в Terminal:
     xattr -dr com.apple.quarantine "/Applications/ZapretDesyncDPI.app"
   Либо запустите файл «Запустить ZapretDesyncDPI.command» из этой папки —
   он снимет quarantine и откроет приложение.
3. Обычный запуск (рекомендуется): откройте ZapretDesyncDPI.app или двойным кликом
   запустите «Запустить ZapretDesyncDPI.command». Приложение открывается сразу,
   без запроса пароля. Доступен режим «Только SOCKS5-прокси» (127.0.0.1:1080)
   и Telegram WS-прокси; VPN-режим (TUN) потребует прав root.
4. Запуск с VPN (TUN) на macOS:
   • Двойной клик по файлу «Запуск с TUN (macOS).command» из этой папки.
   • Либо откройте Terminal и выполните:
       sudo env HOME="\$HOME" PATH="\$PATH" "/Applications/ZapretDesyncDPI.app/Contents/MacOS/ZapretDesyncDPI" --elevated-start
   Введите пароль macOS в Терминале (символы не отображаются). Приложение откроется
   и сразу запустит VPN-режим (TUN). Окно Терминала можно свернуть; не закрывайте его,
   пока приложение запущено.
   Если приложение лежит не в Applications, подставьте в кавычки свой путь к файлу
   ZapretDesyncDPI.app/Contents/MacOS/ZapretDesyncDPI.
5. Если запустить приложение обычным способом и нажать кнопку питания при включённом
   VPN-режиме (TUN), появится окно с объяснением, кнопкой «Скопировать команду»
   и вариантом «Запустить только SOCKS5-прокси».
6. Окно можно менять по размеру и разворачивать. На вкладке «Telegram» используется
   официальный Flowseal TgWsProxy v1.12.0 (TgWsProxy.app уже входит в комплект).
7. Системный DNS и IPv6 не изменяются; DNS-подмена Supercell на desktop не используется.

Windows-версия лежит отдельным архивом, Linux-версия — отдельным tar.gz.
EOF

chmod +x "$stage/Запустить ZapretDesyncDPI.command" "$stage/Запуск с TUN (macOS).command"
rm -f "$zip"
ditto -c -k --keepParent "$stage" "$zip"
rm -rf "$stage"
echo "Packaged: $zip"
