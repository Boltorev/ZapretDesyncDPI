# ZapretDesyncDPI v2.5.1

Патч 2.5.1: ускорена загрузка медиа и стикеров в Telegram-прокси на Android — DC2/DC4 снова идут через прямой WebSocket-пул, а не через Cloudflare-фолбэк на каждое соединение.

## Android и движок

- **Прямой DC2/DC4 для Telegram-прокси** — приложение снова передаёт движку прямые адреса DC2 и DC4 (`149.154.167.220`), как в desktop-сборке и оригинальном Flowseal. Раньше список был пустым, поэтому все соединения (включая медиа-DC2/DC4, откуда грузятся стикеры и вложения) уходили в Cloudflare-фолбэк: на каждое новое соединение выполнялся отдельный TLS/WebSocket-хендшейк к CF-домену.
- **Прогретый WS-пул** — для DC2/DC4 заранее открывается пул прямых WebSocket-соединений (отдельно для обычных и media-соединений), поэтому новые запросы стикеров и медиа подхватывают готовое соединение без задержки на хендшейк. Если прямой WS недоступен, автоматически используется прежний Cloudflare-фолбэк.
- **Явный размер буфера сокетов** — для Telegram-прокси выставляется 256 КБ, как в desktop-версии.

## Desktop (Windows / macOS / Linux)

- Изменений функциональности нет; версия синхронизирована до 2.5.1.

## Проверка

- `dpi-core`: 84 теста пройдено.
- Desktop: 7 тестов пройдено.
- APK: `ZapretDesyncDPI-2.5.1-universal.apk`.
- Windows: `ZapretDesyncDPI-2.5.1-windows-x64.zip`.

## Какую версию скачать

Android: `universal` или `arm64-v8a`. Windows: `windows-x64.zip`. macOS: `macOS-universal.zip`. Linux: `linux-x64.tar.gz`.

| Платформа | Файл | Кому подходит |
|---|---|---|
| Android | `ZapretDesyncDPI-2.5.1-universal.apk` | Если не знаете архитектуру телефона — основной вариант |
| Android | `ZapretDesyncDPI-2.5.1-arm64-v8a.apk` | Современные смартфоны (ARM64) |
| Android | `ZapretDesyncDPI-2.5.1-armeabi-v7a.apk` | Старые 32-битные устройства |
| Android | `ZapretDesyncDPI-2.5.1-x86_64.apk`, `ZapretDesyncDPI-2.5.1-x86.apk` | Эмуляторы |
| Windows x64 | `ZapretDesyncDPI-2.5.1-windows-x64.zip` | Распаковать и запустить `ZapretDesyncDPI.exe` |
| macOS | `ZapretDesyncDPI-2.5.1-macOS-universal.zip` | Apple Silicon и Intel |
| Linux x64 | `ZapretDesyncDPI-2.5.1-linux-x64.tar.gz` | Внутри `start-tun.sh` и SOCKS5 |
| Проверка | `SHA256SUMS.txt` | Контрольные суммы |
