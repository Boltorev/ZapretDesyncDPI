# ZapretDesyncDPI v2.3.1

Версия приложения 2.3.1. Отдельной версии у движка RustRoute нет — версия
относится только к приложению ZapretDesyncDPI.

## Что изменилось относительно 2.3.0

- **Релизы теперь собираются в GitHub Actions.** Workflow `Release` по тегу
  `v*` собирает Android APK, Windows x64, macOS universal и Linux x64,
  подписывает APK тем же release-ключом и проверяет SHA-256 отпечаток
  сертификата.
- **Контроль целостности.** Для каждого релиза создаются `SHA256SUMS.txt` и
  build provenance attestations для всех файлов (проверка через
  `gh attestation verify`). Это первый релиз, собранный через новый
  pipeline.
- **Linux desktop-сборка в CI.** Windows, macOS и Linux собираются из одного
  workflow; составы архивов сохранены как в 2.3.0.
- **Проверка сторонних компонентов.** Загрузки `hev-socks5-tunnel`,
  `TgWsProxy` и `wintun.dll` сверяются с закреплёнными SHA-256 хешами.
- **Безопасность репозитория.** Добавлены полная проверка истории gitleaks,
  actionlint, `SECURITY.md`, документация по проверке релиза и обновлённые
  README со скриншотами Android-версии.
- **Функциональность приложения и движка** соответствует 2.3.0; изменений
  логики обхода DPI в этой версии нет. Известные ограничения 2.3.0 остаются
  в силе (см. `release-notes-2.3.0.md`).

## Какую версию скачать

Если не знаете, что выбрать: **Android — `universal` или `arm64-v8a`**,
**Windows — `windows-x64.zip`**, **macOS — `macOS-universal.zip`**,
**Linux — `linux-x64.tar.gz`**.

| Платформа | Файл | Когда выбирать |
|---|---|---|
| Android | [`ZapretDesyncDPI-2.3.1-universal.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/ZapretDesyncDPI-2.3.1-universal.apk) | Если не знаете архитектуру телефона — универсальный вариант |
| Android | [`ZapretDesyncDPI-2.3.1-arm64-v8a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/ZapretDesyncDPI-2.3.1-arm64-v8a.apk) | Современные Android-смартфоны (рекомендуется, файл меньше) |
| Android | [`ZapretDesyncDPI-2.3.1-armeabi-v7a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/ZapretDesyncDPI-2.3.1-armeabi-v7a.apk) | Старые 32-битные ARM-устройства |
| Android | [`ZapretDesyncDPI-2.3.1-x86_64.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/ZapretDesyncDPI-2.3.1-x86_64.apk) | Эмуляторы и устройства с x86_64 |
| Android | [`ZapretDesyncDPI-2.3.1-x86.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/ZapretDesyncDPI-2.3.1-x86.apk) | Эмуляторы и устройства с x86 |
| Windows x64 | [`ZapretDesyncDPI-2.3.1-windows-x64.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/ZapretDesyncDPI-2.3.1-windows-x64.zip) | Windows 10/11 x64 — распаковать и запустить `ZapretDesyncDPI.exe` |
| macOS | [`ZapretDesyncDPI-2.3.1-macOS-universal.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/ZapretDesyncDPI-2.3.1-macOS-universal.zip) | macOS, Apple Silicon и Intel — внутри `.app` |
| Linux x64 | [`ZapretDesyncDPI-2.3.1-linux-x64.tar.gz`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/ZapretDesyncDPI-2.3.1-linux-x64.tar.gz) | Linux x64 — внутри `start-tun.sh` и режим SOCKS5 |
| Проверка | [`SHA256SUMS.txt`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.1/SHA256SUMS.txt) | Контрольные суммы всех файлов релиза |
