# ZapretDesyncDPI

Продвинутый обход DPI на собственном нативном движке **RustRoute**.
Полная независимость от сторонних бинарников, поддержка десинхронизации
TCP и QUIC.

Приложение работает на телефоне, без root, аккаунтов и подписок. Трафик
идёт через локальный TUN и нативный Rust-движок, а не через чужой
VPN-сервер.

## ⚠️ Важное примечание для пользователей старой версии

**ZapretDesyncDPI — это новое приложение, а не обновление старого
ZapretByeDPI.** Движок переписан с нуля, Application ID и подпись другие.

- Старую версию рекомендуется удалить перед установкой новой.
- Старые настройки, SharedPreferences и история из старого приложения
  не переносятся: новый продукт начинает с чистого листа.
- Приложение можно установить рядом со старым, но одновременно
  использовать два VPN нельзя — выберите один.

## Возможности

- одна кнопка подключения;
- нативный Rust-движок: планировщик TCP, OOB/split/disorder, TLS
  reassembly;
- QUIC UDP relay, fake Initial и десинхронизация Initial;
- YouTube, Discord, X (Twitter) и другие хосты;
- per-app VPN и списки доменов;
- журнал и экспорт диагностики;
- Telegram MTProto→WS прокси — отдельная вкладка.

## Архитектура

```
App -> VpnService (TUN)
    -> hev-socks5-tunnel
    -> native Rust engine (SOCKS5)
    -> target
```

`hev-socks5-tunnel` остаётся TUN-транспортом. `libdpi_jni.so` — нативный
Rust-движок. Legacy ciadpi/ByeDPI из проекта удалён.

## Сборка

```bash
cd app
./gradlew assembleDebug
```

Для нативного движка требуется Android NDK 27 и Rust target
`aarch64-linux-android`.

## Статус

- Stage 3 (TCP/QUIC native+hev): **CLOSED**.
- Stage 4 native TUN: **DEFERRED** по ограничению Android VpnService/kernel
  на текущем устройстве.
- Релиз нового продукта пока не опубликован.

## Лицензия

См. [`THIRD_PARTY_NOTICES.md`](THIRD_PARTY_NOTICES.md) и лицензии
компонентов. Проект использует hev-socks5-tunnel, AndroidX/Material и
другие открытые компоненты; их лицензии сохраняются.
