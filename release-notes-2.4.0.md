# ZapretDesyncDPI v2.4.0

Версия приложения 2.4.0. Что нового:

- **Проверка и диагностика** — отдельный экран в настройках: сеть и DNS, Private DNS, состояние VPN/TUN/SOCKS5, записи DNS Supercell, канал и статистика Telegram WS-прокси. Кнопки «Проверить сейчас» и «Поделиться логом».
- **Умное поведение при пропадании сети** — VPN показывает «Нет подключения к интернету» и приостанавливается, а при возвращении сети автоматически поднимается. После смены сети обновляется кэш DNS Supercell; Telegram-прокси по-прежнему сам перезапускает канал под новую сеть.
- **DNS Supercell в настройках** — показывается, сколько хостов загружено и когда обновлялось; добавлена кнопка «Обновить DNS» и подсказка, если установлена игра, но подмена выключена.
- **Desktop** — исправлена упаковка macOS-архива: симлинки внутри `TgWsProxy.app` больше не разворачиваются в копии, архив снова компактный. Добавлены hooks для подписи Windows/macOS и нотаризации (включаются при наличии сертификатов).
- Все файлы релиза собираются, подписываются и аттестуются в GitHub Actions.

## Какую версию скачать

Android: `universal` или `arm64-v8a`. Windows: `windows-x64.zip`. macOS: `macOS-universal.zip`. Linux: `linux-x64.tar.gz`.

| Платформа | Файл | Комментарий |
|---|---|---|
| Android | [`ZapretDesyncDPI-2.4.0-universal.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/ZapretDesyncDPI-2.4.0-universal.apk) | Если не знаете архитектуру |
| Android | [`ZapretDesyncDPI-2.4.0-arm64-v8a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/ZapretDesyncDPI-2.4.0-arm64-v8a.apk) | Современные смартфоны |
| Android | [`ZapretDesyncDPI-2.4.0-armeabi-v7a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/ZapretDesyncDPI-2.4.0-armeabi-v7a.apk) | Старые 32-битные устройства |
| Android | [`x86_64`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/ZapretDesyncDPI-2.4.0-x86_64.apk), [`x86`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/ZapretDesyncDPI-2.4.0-x86.apk) | Эмуляторы |
| Windows x64 | [`ZapretDesyncDPI-2.4.0-windows-x64.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/ZapretDesyncDPI-2.4.0-windows-x64.zip) | Распаковать и запустить `ZapretDesyncDPI.exe` |
| macOS | [`ZapretDesyncDPI-2.4.0-macOS-universal.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/ZapretDesyncDPI-2.4.0-macOS-universal.zip) | Apple Silicon и Intel |
| Linux x64 | [`ZapretDesyncDPI-2.4.0-linux-x64.tar.gz`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/ZapretDesyncDPI-2.4.0-linux-x64.tar.gz) | Внутри `start-tun.sh` и SOCKS5 |
| Проверка | [`SHA256SUMS.txt`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.0/SHA256SUMS.txt) | Контрольные суммы |
