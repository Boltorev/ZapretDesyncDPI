# ZapretDesyncDPI

> Продвинутый обход DPI на Android. Собственный нативный движок **RustRoute** на Rust.

## ⚠️ Важное примечание для пользователей ZapretByeDPI

Это **новое приложение**, а не обновление поверх старого. Движок переписан
с нуля на Rust (RustRoute). Рекомендуется:

1. Удалить старую версию ZapretByeDPI (`com.zapret.byedpi`) с устройства.
2. Скачать и установить этот APK.
3. Настройки не переносятся — это чистый старт для новой архитектуры.

## Возможности

- 🔒 **Полностью нативный движок RustRoute** — никаких сторонних C-бинарников
  (ByeDPI/ciadpi удалены)
- 🛡️ **Desync TCP**: OOB, Split, Disorder, Fake, TLS Record Fragmentation
- 🎥 **QUIC/UDP**: нативная десинхронизация Initial-пакетов (YouTube,
  Chrome QUIC) — 11 фейковых Initial перед реальным (паритет с ciadpi `-K u -a 11`)
- 🔄 **Hot-swap стратегий**: смена стратегии без разрыва активных соединений
- 🧠 **Умный автоподбор**: таксономия ошибок, per-host память с TTL,
  HEDGE_GATE для проблемных хостов
- 📦 **Оптимизированная сборка**: LTO, strip, opt-level="z"

## Как это работает

```
App → VpnService (TUN) → hev-socks5-tunnel → RustRoute (SOCKS5) → Target
                                              ↑
                              TCP desync + QUIC fake replay
```

RustRoute принимает SOCKS5-соединения, применяет десинк-примитивы к TCP
(разбиение ClientHello, OOB-байт, фейки) и подменяет QUIC Initial-пакеты
на 11 фейковых + реальный.

## Установка

1. Скачайте APK из раздела **Releases** (выберите под вашу архитектуру).
2. Разрешите установку из неизвестных источников.
3. Установите APK.
4. Запустите приложение, нажмите «Подключиться».
5. Разрешите VPN-соединение.

## Какой APK выбрать

- **arm64-v8a** — для большинства современных Android-устройств (рекомендуется)
- **armeabi-v7a** — для старых 32-битных устройств
- **x86_64** — для эмуляторов и некоторых планшетов
- **x86** — для старых эмуляторов
- **universal** — все архитектуры в одном APK (большой размер)

Если не знаете, что выбрать — берите **universal** или **arm64-v8a**.

## Известные ограничения

- **X/Twitter и i.ytimg.com на мобильном LTE**: прямой TLS **без VPN** к
  `x.com` и `i.ytimg.com` на проверенной LTE-сети не завершается (Read timed
  out), при этом контрольный `example.com` проходит 2/2. Приложение X может
  показывать «Нет подключения» и не грузить новые записи; X в браузере через
  VPN работает. Это ограничение сети/CDN, не RustRoute.
- **Превью YouTube (`i.ytimg.com`)**: на мобильном LTE превью могут оставаться
  серыми; без VPN YouTube также сообщает `ERR_QUIC_PROTOCOL_ERROR`. Видео и
  аватары (`yt3.ggpht.com`) при этом работают.
- **DNS-остаток**: в фоновой аналитике Chromium возможен
  `ERR_NAME_NOT_RESOLVED`; на основной трафик не влияет.
- **Stage 4 native TUN**: отложен; используется hev-socks5-tunnel.
- **Stage 5 proxy egress**: заблокирован на Gate 0; существующий Telegram
  WS-прокси — MTProto-only и не является универсальным прокси.

## Для разработчиков

- Rust-ядро: `dpi-engine/` (workspace: `dpi-core`, `dpi-jni`, `dpi-sim`)
- Android-приложение: `app/`
- Сборка: `./gradlew assembleRelease`
- Rust-тесты: `cargo test --workspace`
- ADR: `dpi-engine/docs/`

## Лицензия

MIT. См. [`LICENSE`](LICENSE) и [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md).

## Благодарности

- Проект [zapret](https://github.com/bol-van/zapret) — вдохновение
- [ByeDPI (ciadpi)](https://github.com/hufrea/byedpi) — идейный предшественник: использовался в ранних версиях ZapretByeDPI, его подход к TCP/QUIC-десинхронизации и OOB повлиял на RustRoute
- [hev-socks5-tunnel](https://github.com/heiher/hev-socks5-tunnel) — TUN-to-SOCKS5 мост
- Сообществу за тестирование
