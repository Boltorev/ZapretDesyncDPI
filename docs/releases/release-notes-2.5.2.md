# ZapretDesyncDPI v2.5.2

Патч 2.5.2: исправлен запуск desktop-версии на macOS (приложение больше не зависает после окна пароля и открывается сразу), добавлены понятные команды запуска TUN, а также сохранены исправления Telegram-прокси и локализации из 2.5.1.

## macOS

- **Исправлен запуск приложения.** Раньше при каждом старте приложение пыталось перезапустить само себя от root через `osascript`/`nohup`: появлялось окно пароля macOS, после ввода которого процесс завершался и окно приложения не открывалось (ошибка терялась в `/dev/null`). Теперь на macOS GUI всегда запускается от обычного пользователя — без окна пароля и без риска «тихого» выхода.
- **VPN (TUN) запускается по паролю macOS, без Terminal.** При нажатии кнопки питания с включённым VPN-режимом macOS один раз показывает системное окно ввода пароля администратора. После ввода пароля небольшой root-helper запускает `hev-socks5-tunnel`, добавляет маршруты `/1` и следит за процессом; GUI при этом остаётся запущенным от обычного пользователя. При остановке VPN helper сам завершает `hev` и удаляет маршруты; если приложение закрылось аварийно, helper завершает работу по исчезновению родительского процесса.
- **Запасной запуск через Terminal остаётся:** `Запуск с TUN (macOS).command` или команда
  ```sh
  sudo env HOME="$HOME" PATH="$PATH" "/Applications/ZapretDesyncDPI.app/Contents/MacOS/ZapretDesyncDPI" --elevated-start
  ```
  (полезно, если системный диалог пароля недоступен).
- **Флаг `--elevated-start`** принудительно включает VPN-режим (TUN), даже если ранее было выбрано «Только SOCKS5-прокси».
- **Инструкция в архиве обновлена:** `Как открыть на MAC.txt`, `Запустить ZapretDesyncDPI.command` (обычный запуск без пароля) и `Запуск с TUN (macOS).command` (запасной вариант).

## Как запустить на macOS

1. Распакуйте архив, перетащите `ZapretDesyncDPI.app` в `Applications`.
2. При необходимости снимите quarantine:
   ```sh
   xattr -dr com.apple.quarantine "/Applications/ZapretDesyncDPI.app"
   ```
3. **Обычный запуск (без пароля):** откройте `ZapretDesyncDPI.app` или `Запустить ZapretDesyncDPI.command`. Приложение открывается сразу.
4. **VPN (TUN):** нажмите кнопку питания — macOS один раз запросит пароль администратора и приложение само запустит TUN (Terminal не нужен). Чтобы работать без TUN, выключите VPN-режим в Настройках — останется SOCKS5-прокси на `127.0.0.1:1080`.
5. **Запасной вариант через Terminal:** `Запуск с TUN (macOS).command` или:
   ```sh
   sudo env HOME="$HOME" PATH="$PATH" "/Applications/ZapretDesyncDPI.app/Contents/MacOS/ZapretDesyncDPI" --elevated-start
   ```
   Пароль вводится в Terminal (символы не отображаются). Окно Terminal можно свернуть, но не закрывать, пока приложение работает.

## Desktop (Windows / Linux)

- Изменений функциональности нет; версия синхронизирована до 2.5.2.
- В Windows-сборке остаются исправления 2.5.1: патч H2-медиа в `TgWsProxy.exe`, увеличенный пул прямых WS-соединений (`pool_size=12`), буфер 512 КБ и переключение языков интерфейса (русский/английский/китайский).

## Android

- Версия синхронизирована до 2.5.2; исправление прямого DC2/DC4-пула для Telegram-прокси из 2.5.1 сохранено.

## Проверка

- `dpi-core`: 84 теста пройдено.
- Desktop: 8 тестов пройдено.
- APK: `ZapretDesyncDPI-2.5.2-universal.apk`.
- Windows: `ZapretDesyncDPI-2.5.2-windows-x64.zip`.

## Какую версию скачать

Android: `universal` или `arm64-v8a`. Windows: `windows-x64.zip`. macOS: `macOS-universal.zip`. Linux: `linux-x64.tar.gz`.

| Платформа | Файл | Кому подходит |
|---|---|---|
| Android | `ZapretDesyncDPI-2.5.2-universal.apk` | Если не знаете архитектуру телефона — основной вариант |
| Android | `ZapretDesyncDPI-2.5.2-arm64-v8a.apk` | Современные смартфоны (ARM64) |
| Android | `ZapretDesyncDPI-2.5.2-armeabi-v7a.apk` | Старые 32-битные устройства |
| Android | `ZapretDesyncDPI-2.5.2-x86_64.apk`, `ZapretDesyncDPI-2.5.2-x86.apk` | Эмуляторы |
| Windows x64 | `ZapretDesyncDPI-2.5.2-windows-x64.zip` | Распаковать и запустить `ZapretDesyncDPI.exe` |
| macOS | `ZapretDesyncDPI-2.5.2-macOS-universal.zip` | Apple Silicon и Intel; обычный запуск без пароля, TUN — через `Запуск с TUN (macOS).command` |
| Linux x64 | `ZapretDesyncDPI-2.5.2-linux-x64.tar.gz` | Внутри `start-tun.sh` и SOCKS5 |
| Проверка | `SHA256SUMS.txt` | Контрольные суммы |
