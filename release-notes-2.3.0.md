# ZapretDesyncDPI v2.3.0

Версия приложения 2.3.0: обновлённый движок RustRoute с расширенным набором стратегий и адаптивным автоподбором, исправлен выбор канала Telegram WS-прокси на Android, улучшено окно desktop-приложения и совместимость с macOS. Отдельной версии у движка RustRoute нет — версия 2.3.0 относится только к приложению ZapretDesyncDPI.

## Какую версию скачать

Если не знаете, что выбрать: **Android — `universal` или `arm64-v8a`**, **Windows — `windows-x64.zip`**, **macOS — `macOS-universal.zip`**, **Linux — `linux-x64.tar.gz`**.

| Платформа | Файл | Когда выбирать |
|---|---|---|
| Android | [`ZapretDesyncDPI-2.3.0-universal.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/ZapretDesyncDPI-2.3.0-universal.apk) | Если не знаете архитектуру телефона — универсальный вариант |
| Android | [`ZapretDesyncDPI-2.3.0-arm64-v8a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/ZapretDesyncDPI-2.3.0-arm64-v8a.apk) | Современные Android-смартфоны (рекомендуется, файл меньше) |
| Android | [`ZapretDesyncDPI-2.3.0-armeabi-v7a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/ZapretDesyncDPI-2.3.0-armeabi-v7a.apk) | Старые 32-битные ARM-устройства |
| Android | [`ZapretDesyncDPI-2.3.0-x86_64.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/ZapretDesyncDPI-2.3.0-x86_64.apk) | Эмуляторы и устройства с x86_64 |
| Android | [`ZapretDesyncDPI-2.3.0-x86.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/ZapretDesyncDPI-2.3.0-x86.apk) | Эмуляторы и устройства с x86 |
| Windows x64 | [`ZapretDesyncDPI-2.3.0-windows-x64.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/ZapretDesyncDPI-2.3.0-windows-x64.zip) | Windows 10/11 x64 — распаковать и запустить `ZapretDesyncDPI.exe` |
| macOS | [`ZapretDesyncDPI-2.3.0-macOS-universal.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/ZapretDesyncDPI-2.3.0-macOS-universal.zip) | macOS, Apple Silicon и Intel — внутри `.app` |
| Linux x64 | [`ZapretDesyncDPI-2.3.0-linux-x64.tar.gz`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/ZapretDesyncDPI-2.3.0-linux-x64.tar.gz) | Linux x64 — внутри `start-tun.sh` и режим SOCKS5 |
| Проверка | [`SHA256SUMS.txt`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.3.0/SHA256SUMS.txt) | Контрольные суммы всех файлов релиза |

## Движок RustRoute

- **Расширенный набор примитивов:**
  - `disoob` / `disoob_fixed` — сначала хвост, затем prefix+OOB;
  - настраиваемый OOB-байт (по умолчанию `0xFF`);
  - `disorder_n` — несколько разрезов и обратная отправка частей;
  - `tlsrec_n` — разбиение ClientHello на несколько TLS-записей;
  - `fake_hello` — поддельный ClientHello на основе реального, с подменой SNI и рандомизацией TLS random/session id.
- **Адаптивные fallbacks на уровне движка.** Для каждого правила хоста можно задать цепочку резервных стратегий. Если основной вариант не получил ответ сервера, движок переподключается и пробует следующие (включая другой IP), а удачный вариант запоминает.
- **Новые пресеты:** `TLSREC_MULTI`, `DISOOB3`, `DISORDER_N`, `OOB_FIXED4`, `FAKE_DYNAMIC`; обновлены `MULTIDISORDER` и правила медиа-хостов.

## Android

- **Нативный Автопилот для тестирования:** 6 групп (YouTube media/API, Discord, X API/media, Meta), по 10–11 вариантов стратегий в каждой. Проверяет текущий вариант через локальный SOCKS5, при неудаче перебирает остальные через hot-swap `nativeUpdateConfig`, сохраняет выбранные индексы и применяет финальный конфиг с fallbacks. Повторный подбор запускается при смене сети; результаты и `autoTrace` видны в журнале.
- **Исправлен автоподбор канала Telegram WS-прокси:**
  - при старте используется сохранённый рабочий канал для текущей сети, а HTTP/80 — только для незнакомой сети;
  - альтернативный канал при застое больше не запоминается сразу: сначала он проверяется автоподбором, и только потом сохраняется;
  - снижен порог подтверждения данных (2 КБ вместо 8 КБ), чтобы нормальный TLS-канал с небольшим трафиком не считался мёртвым;
  - при перезапуске прокси старый stats/watchdog-поток гарантированно останавливается;
  - ручной выбор канала не перетирается автоматикой.
- `versionCode 230`, `versionName 2.3.0`.

## Desktop (Windows, macOS, Linux)

- **Окно теперь можно менять по размеру и разворачивать.** Стартовый размер подбирается с запасом под экран, строку меню macOS, Dock и заголовок окна; нижняя панель вкладок остаётся доступной.
- **Автоматический запрос прав на macOS.** При обычном запуске приложение само вызывает системное окно macOS с запросом пароля администратора и перезапускается с правами root — вводить команды в Terminal не нужно. В диалоге «Нужны права администратора» также есть кнопка перезапуска с автоматическим стартом VPN; ручной `sudo` остаётся запасным вариантом.
- В desktop-конфиг интегрированы новые примитивы и адаптивные fallbacks для `PER_HOST_YT`: при отказе основного OOB/split движок сам пробует `oob_fixed`, `split`, `tlsrec`, `disorder_n`, `disoob` и `fake_hello`. Это должно повысить устойчивость YouTube на разных сетях, включая macOS.
- Добавлены новые пресеты desktop: `TLSREC_MULTI`, `DISOOB3`, `DISORDER_N`, `OOB_FIXED4`, `FAKE_DYNAMIC`.
- Версия desktop-приложения и macOS-бандла — `2.3.0`.

## Статус проверки 2.3.0

Сборки для Windows, macOS и Linux подготовлены. На реальных Windows/Linux эта версия ещё не проверялась; macOS 2.3.0 ждёт повторной проверки после исправления окна и правил YouTube. Если что-то не работает — напишите в Issues/Discussions, приложите версию ОС и текст ошибки из `app.log`/`engine.log`.
