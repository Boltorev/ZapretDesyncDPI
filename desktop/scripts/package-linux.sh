#!/bin/sh
# Packages the Linux x64 release tar.gz with the same layout as the 2.3.0 release.
# Usage: sh ./scripts/package-linux.sh <version> [path/to/ZapretDesyncDPI]
set -eu

VERSION="${1:?usage: package-linux.sh <version> [binary]}"
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REPO="$(cd "$ROOT/.." && pwd)"
BIN="${2:-$ROOT/target/release/ZapretDesyncDPI}"
name="ZapretDesyncDPI-$VERSION-linux-x64"
stage="$ROOT/dist/$name"
archive="$ROOT/dist/$name.tar.gz"
NOTES="$REPO/docs/releases/release-notes-$VERSION.md"
[ -f "$NOTES" ] || NOTES="$REPO/release-notes-$VERSION.md"

[ -f "$BIN" ] || { echo "Desktop binary not found: $BIN" >&2; exit 1; }
for p in \
  "$ROOT/runtime/linux-x64/hev-socks5-tunnel" \
  "$ROOT/runtime/linux-x64/TgWsProxy" \
  "$ROOT/README.md" \
  "$NOTES" \
  "$REPO/THIRD_PARTY_NOTICES.md" \
  "$REPO/LICENSE" \
  "$ROOT/assets/Flowseal-LICENSE.txt"; do
  [ -f "$p" ] || { echo "Required packaging input is missing: $p" >&2; exit 1; }
done

rm -rf "$stage"
mkdir -p "$stage/runtime/linux-x64" "$stage/licenses"
cp "$BIN" "$stage/ZapretDesyncDPI"
cp "$ROOT/runtime/linux-x64/hev-socks5-tunnel" "$stage/runtime/linux-x64/hev-socks5-tunnel"
cp "$ROOT/runtime/linux-x64/TgWsProxy" "$stage/runtime/linux-x64/TgWsProxy"
cp "$ROOT/README.md" "$stage/README.md"
cp "$NOTES" "$stage/release-notes-$VERSION.md"
cp "$REPO/THIRD_PARTY_NOTICES.md" "$stage/THIRD_PARTY_NOTICES.md"
cp "$REPO/LICENSE" "$stage/LICENSE"
cp "$ROOT/assets/Flowseal-LICENSE.txt" "$stage/licenses/Flowseal-LICENSE.txt"

cat > "$stage/start-tun.sh" <<'EOF'
#!/bin/sh
# TUN/VPN-режим требует root (sudo) и установленного iproute2 (ip).
# Сохраняем переменные графического окружения, чтобы окно открылось под root.
DIR="$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)"
exec sudo --preserve-env=DISPLAY,WAYLAND_DISPLAY,XDG_RUNTIME_DIR,XAUTHORITY,DBUS_SESSION_BUS_ADDRESS "$DIR/ZapretDesyncDPI" "$@"
EOF

cat > "$stage/README-LINUX.txt" <<EOF
ZapretDesyncDPI $VERSION для Linux x64

ВНИМАНИЕ: эта сборка ещё не тестировалась на реальной Linux-системе. Если запустится
или не запустится — напишите, пожалуйста, в Issues/Discussions репозитория:
https://github.com/Boltorev/ZapretDesyncDPI

Требования:
- x86_64 Linux с glibc 2.30+;
- графическое окружение X11 или Wayland и OpenGL (для окна egui/eframe);
- iproute2 (команда ip) и права root для VPN-режима (TUN);
- для Telegram WS-прокси нужен рабочий интернет; TgWsProxy уже в комплекте
  (runtime/linux-x64/TgWsProxy, официальный Flowseal v1.12.0).

Запуск:
1. Распакуйте архив.
2. VPN-режим (TUN):
       ./start-tun.sh
   Скрипт вызывает sudo и сохраняет переменные графического окружения.
   Можно и напрямую:
       sudo ./ZapretDesyncDPI
3. Режим только SOCKS5-прокси (без root):
       ./ZapretDesyncDPI
   В приложении откройте «Настройки» и выключите «VPN-режим (TUN)», затем
   запустите обход на главном экране. Прокси слушает 127.0.0.1:1080.
4. Окно можно свободно менять по размеру и разворачивать.
5. Данные и логи: ~/.config/ZapretDesyncDPI/ (при запуске через sudo HOME может
   быть /root, тогда данные будут в /root/.config/ZapretDesyncDPI/).

Как это работает:
- TUN создаётся через hev-socks5-tunnel (runtime/linux-x64/hev-socks5-tunnel);
- маршруты 0.0.0.0/1 и 128.0.0.0/1 направляются в TUN через ip route;
- сокеты движка привязываются к физическому интерфейсу через SO_BINDTODEVICE;
- системный DNS не изменяется, IPv6 не проксируется;
- обход DPI применяется только к доменам из белого списка;
- в движке RustRoute есть новые примитивы и адаптивные fallbacks.
EOF

chmod 0755 "$stage/ZapretDesyncDPI" "$stage/start-tun.sh" \
  "$stage/runtime/linux-x64/hev-socks5-tunnel" "$stage/runtime/linux-x64/TgWsProxy"
rm -f "$archive"
tar -czf "$archive" -C "$ROOT/dist" "$name"
rm -rf "$stage"
echo "Packaged: $archive"
