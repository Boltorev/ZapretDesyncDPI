# ZapretDesyncDPI v2.3.2

Версия приложения 2.3.2. Исправления после 2.3.1:

- DNS Null's Proxy для игр Supercell: все игровые хосты загружаются параллельно, частичный кэш больше не сохраняется на 12 часов. На мобильном интернете адреса снова подставляются для Clash of Clans, Clash Royale и Brawl Stars.
- VPN не запускается без подключения к интернету и показывает понятную ошибку.
- Telegram WS-прокси больше не переключает каналы, пока Telegram просто держит фоновые соединения без трафика; устранены дублирующиеся потоки статистики.
- Все файлы релиза собираются, подписываются и аттестуются в GitHub Actions.

## Какую версию скачать

Android: `universal` или `arm64-v8a`. Windows: `windows-x64.zip`. macOS: `macOS-universal.zip`. Linux: `linux-x64.tar.gz`.

| Платформа | Файл | Комментарий |
|---|---|---|
| Android | [`ZapretDesyncDPI-2.3.2-universal.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/ZapretDesyncDPI-2.3.2-universal.apk) | Если не знаете архитектуру |
| Android | [`ZapretDesyncDPI-2.3.2-arm64-v8a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/ZapretDesyncDPI-2.3.2-arm64-v8a.apk) | Современные смартфоны |
| Android | [`ZapretDesyncDPI-2.3.2-armeabi-v7a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/ZapretDesyncDPI-2.3.2-armeabi-v7a.apk) | Старые 32-битные устройства |
| Android | [`x86_64`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/ZapretDesyncDPI-2.3.2-x86_64.apk), [`x86`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/ZapretDesyncDPI-2.3.2-x86.apk) | Эмуляторы |
| Windows x64 | [`ZapretDesyncDPI-2.3.2-windows-x64.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/ZapretDesyncDPI-2.3.2-windows-x64.zip) | Распаковать и запустить `ZapretDesyncDPI.exe` |
| macOS | [`ZapretDesyncDPI-2.3.2-macOS-universal.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/ZapretDesyncDPI-2.3.2-macOS-universal.zip) | Apple Silicon и Intel |
| Linux x64 | [`ZapretDesyncDPI-2.3.2-linux-x64.tar.gz`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/ZapretDesyncDPI-2.3.2-linux-x64.tar.gz) | Внутри `start-tun.sh` и SOCKS5 |
| Проверка | [`SHA256SUMS.txt`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.2/SHA256SUMS.txt) | Контрольные суммы |
