# ZapretDesyncDPI

[![Latest release](https://img.shields.io/github/v/release/Boltorev/ZapretDesyncDPI?display_name=tag&sort=semver)](https://github.com/Boltorev/ZapretDesyncDPI/releases/latest)
[![License: MIT](https://img.shields.io/badge/license-MIT-blue.svg)](LICENSE)
[![Platforms](https://img.shields.io/badge/platforms-Android%20%7C%20Windows%20%7C%20macOS%20%7C%20Linux-2ea043)](#скачать)
[![RustRoute engine](https://img.shields.io/badge/engine-RustRoute-000000?logo=rust)](https://github.com/Boltorev/RustRoute)

Кроссплатформенный GUI для обхода DPI на **Android, Windows, macOS и Linux**.
Работает на собственном нативном движке [RustRoute](https://github.com/Boltorev/RustRoute),
не требует root на Android и настраивается одной кнопкой.

[English version](README.en.md)

<p align="center">
  <img src="docs/screenshots/android-home.png" width="205" alt="Главная">
  <img src="docs/screenshots/android-telegram.png" width="205" alt="Telegram WS-прокси">
  <img src="docs/screenshots/android-settings.png" width="205" alt="Настройки">
  <img src="docs/screenshots/android-domains.png" width="205" alt="Списки доменов">
</p>

## Возможности

- **Один движок для всех платформ** — [RustRoute](https://github.com/Boltorev/RustRoute):
  TCP/TLS-десинхронизация, OOB/Disorder/Fake/TLS record fragmentation, обработка
  QUIC Initial (v1/v2), per-host правила и адаптивные fallbacks.
- **Android** — без root, одна кнопка включения VPN, автоматический подбор
  стратегий (6 групп хостов), hot-swap конфигурации, Per-App VPN, белый и
  чёрный списки доменов, DNS для игр Supercell.
- **Windows, macOS, Linux** — тот же движок и интерфейс: VPN (TUN) через
  `hev-socks5-tunnel` или режим только SOCKS5-прокси `127.0.0.1:1080`.
  Окно изменяется по размеру и разворачивается.
- **macOS** — приложение открывается от обычного пользователя; VPN (TUN)
  запускается по системному окну ввода пароля администратора, без Terminal.
- **Telegram WS-прокси** — локальный MTProto → WebSocket прокси, встроенный
  автоподбор канала (TLS 443 / HTTP 80), ручной выбор и защита от переключения
  на нерабочий канал.
- **Интерфейс на русском, английском и китайском**, темы оформления + динамическая
  тема Material You и расписание день/ночь, виджет рабочего стола, живая
  проверка и диагностика сети/DNS/прокси в журнале, проверка стратегии,
  фильтры журнала, поиск по настройкам, резервное копирование настроек.

## Персонализация

<p align="center">
  <img src="docs/screenshots/android-personalization.png" width="205" alt="Персонализация">
  <img src="docs/screenshots/theme-midnight.png" width="205" alt="Тема «Полночь»">
  <img src="docs/screenshots/theme-ocean.png" width="205" alt="Тема «Океан»">
  <img src="docs/screenshots/theme-sunset.png" width="205" alt="Тема «Закат»">
</p>

- **10 тем оформления** — «Изумруд», «Полночь», «Океан», «Рубин», «AMOLED»
  (чистый чёрный фон), «Закат», «Лаванда», «Небо», «Роза» и «Под цвет обоев»
  (динамическая палитра Material You на Android 12+).
- **Авто день/ночь** — выбери дневную и ночную темы, и приложение само
  переключит оформление по времени суток.
- **Живая главная кнопка** — у каждой темы свой градиент и свечение для
  состояний «выключено / включено / ожидание».
- **Цвета следуют за темой** — активные надписи, индикаторы, уведомления и
  виджет перекрашиваются сразу, без перезапуска служб.
- На Windows, macOS и Linux доступны 11 тем (включая «Графит» и «Мяту») и расписание «Авто день/ночь».

## Скачать

Актуальные сборки — на странице **[Releases](https://github.com/Boltorev/ZapretDesyncDPI/releases/latest)**.

| Платформа | Файл | Комментарий |
|---|---|---|
| Android | `ZapretDesyncDPI-2.5.0-universal.apk` | Подходит почти для любого устройства |
| Android | `ZapretDesyncDPI-2.5.0-arm64-v8a.apk` | Для современных ARM64-смартфонов |
| Android | `ZapretDesyncDPI-2.5.0-armeabi-v7a.apk` | Для старых 32-битных ARM |
| Android | `ZapretDesyncDPI-2.5.0-x86_64.apk`, `...-x86.apk` | Для x86/x86_64-устройств и эмуляторов |
| Windows x64 | `ZapretDesyncDPI-2.5.0-windows-x64.zip` | Распаковать и запустить `ZapretDesyncDPI.exe` |
| macOS universal | `ZapretDesyncDPI-2.5.0-macOS-universal.zip` | Apple Silicon + Intel, `.app` внутри |
| Linux x64 | `ZapretDesyncDPI-2.5.0-linux-x64.tar.gz` | Внутри `start-tun.sh` и SOCKS5-режим |
| Проверка | `SHA256SUMS.txt` | Контрольные суммы всех файлов релиза |

## Быстрый старт

### Android

1. Установите APK (если не знаете архитектуру — `universal` или `arm64-v8a`).
2. Откройте приложение и нажмите большую кнопку питания.
3. Подтвердите запрос VPN — обход включится автоматически.

### Windows

1. Распакуйте архив полностью.
2. Запустите `ZapretDesyncDPI.exe` от имени администратора и нажмите кнопку
   питания. Приложение само предложит повышение прав через UAC.

### macOS

1. Распакуйте архив и перетащите `ZapretDesyncDPI.app` в `Applications`.
2. При необходимости снимите карантин:
   `xattr -dr com.apple.quarantine "/Applications/ZapretDesyncDPI.app"`.
3. Запустите приложение — оно само запросит пароль администратора macOS и
   перезапустится с нужными правами.

### Linux

```sh
tar -xzf ZapretDesyncDPI-2.5.0-linux-x64.tar.gz
cd ZapretDesyncDPI-2.5.0-linux-x64
./start-tun.sh          # VPN-режим (TUN), запросит sudo
./ZapretDesyncDPI       # только SOCKS5-прокси 127.0.0.1:1080
```

## Telegram WS-прокси

Вкладка **Telegram** поднимает локальный прокси на `127.0.0.1:1443` и умеет
применить его в Telegram одной кнопкой. Канал Cloudflare выбирается
автоматически под текущую сеть (TLS 443 или HTTP 80); при простое прокси
проверяет альтернативный канал, не запоминая мёртвый.

## Антивирусы и доверие

DPI-обходчики и VPN-инструменты нередко вызывают эвристические срабатывания
антивирусов. Все сборки проекта открыты, не содержат телеметрии, подписаны
одним release-ключом и публикуются вместе с `SHA256SUMS.txt`.

Как проверить файл, собрать из исходников и что делать при ложном срабатывании —
в [`docs/ANTIVIRUS.md`](docs/ANTIVIRUS.md).

## Известные ограничения

- Приложение не является VPN для анонимности: это инструмент обхода DPI и
  сетевых замедлений. Он не скрывает IP и не заменяет полноценный VPN.
- Некоторые направления (например, `x.com` или `i.ytimg.com` на отдельных
  LTE-сетях) могут ограничиваться со стороны сети/CDN — это не ошибка движка.
- Telegram WS-прокси работает только с Telegram; для остального трафика
  используйте VPN-режим.
- Логи и настройки хранятся локально; при сообщении об ошибке прикладывайте их
  из раздела «Логи» или из каталога данных приложения.

## Сборка из исходников

```sh
# Android (нужны JDK 17+ и Android SDK)
./gradlew assembleRelease

# Desktop (Rust 1.82+)
cd desktop
cargo build --release
```

Движок живёт в отдельном репозитории
**[Boltorev/RustRoute](https://github.com/Boltorev/RustRoute)** и собирается
командой `cargo test --workspace --all-targets`.

## Проверка релиза

Релизы, собранные через GitHub Actions workflow `Release`, публикуются с
контрольными суммами `SHA256SUMS.txt` и build provenance attestations для всех
файлов. Проверить скачанный релиз можно так:

```sh
VERSION=2.5.0   # подставьте версию релиза
sha256sum -c SHA256SUMS.txt
gh attestation verify "ZapretDesyncDPI-${VERSION}-universal.apk" --repo Boltorev/ZapretDesyncDPI
apksigner verify --print-certs "ZapretDesyncDPI-${VERSION}-universal.apk"
```

Ожидаемый SHA-256 отпечаток сертификата APK:

`2d4789a1a4ba04568a88e2bb7b673b01e181c8a9251a204bf11d95d69065541b`

Релиз `v2.3.0` был собран до внедрения release workflow, поэтому attestations
для него нет — доступны проверка SHA-256 и подписи APK. Начиная с `v2.3.1`
релизы собираются через workflow и имеют attestations. Команды и памятка по
секретам для мейнтейнера — в [`docs/RELEASING.md`](docs/RELEASING.md).

## Поддержать проект

Если ZapretDesyncDPI помогает — поставьте звезду репозиторию, поделитесь
ссылкой с друзьями и сообщайте о проблемах в [Issues](https://github.com/Boltorev/ZapretDesyncDPI/issues)
или [Discussions](https://github.com/Boltorev/ZapretDesyncDPI/discussions).
Отдельная звезда [RustRoute](https://github.com/Boltorev/RustRoute) помогает
движку находить Rust-разработчиков.

## Структура

- `app/` — Android-приложение (Kotlin, JNI);
- `desktop/` — desktop-приложение (Rust, egui/eframe);
- `dpi-engine/` — движок RustRoute (также доступен как отдельный репозиторий);
- `docs/` — документация и скриншоты;
- `docs/releases/` — заметки к релизам.

## Лицензия и благодарности

MIT. Подробности — в [`LICENSE`](LICENSE) и [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

Идейные предшественники и компоненты: [zapret](https://github.com/bol-van/zapret),
[ByeDPI / ciadpi](https://github.com/hufrea/byedpi),
[hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel),
[TgWsProxy / Flowseal](https://github.com/Flowseal/tg-ws-proxy).
