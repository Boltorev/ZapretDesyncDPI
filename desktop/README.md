# ZapretDesyncDPI для Windows и macOS

Десктопный порт ZapretDesyncDPI v2.1.0: тот же движок обхода DPI RustRoute (`dpi-core`),
телефонный интерфейс (прямоугольник 412×915, светлая тема Material 3, шрифт Roboto,
нижние вкладки «Главная», «Telegram», «Настройки», «Логи»), пресеты, белый/чёрный списки
доменов, DNS для игр Supercell и локальный Telegram WS-прокси.

## Возможности

- **Обход DPI на RustRoute**: пресеты `PER_HOST_YT`, `PER_HOST_YT_TLSREC`, `SPLIT1`,
  `TLSREC`, `FAKE`, `FAKE_MD5`, `MULTIDISORDER`, `DISORDER1`, `OOB3`.
  Десктопный профиль по умолчанию (`PER_HOST_YT`) использует относительный OOB по SNI+6,
  который проходит YouTube, Discord, X и Meta на домашних сетях, где SNI+3 блокируется.
- **Телефонный UI 1:1 по мотивам Android-версии**: большая круглая кнопка питания,
  карточка состояния, живой журнал, экраны настроек, доменов, логов, Telegram,
  диалоги выбора пресета/FAQ/подтверждений, нижняя навигация Material 3.
- **Два режима работы**:
  - **VPN (TUN)** — весь трафик системы через `hev-socks5-tunnel` + локальный SOCKS5 движка
    (Wintun на Windows, `utun` на macOS). Требуются права администратора (Windows) или `sudo` (macOS).
    На Windows приложение само предложит перезапуск с повышением прав.
  - **SOCKS5-прокси** — только локальный SOCKS5 на `127.0.0.1:1080`, без прав администратора.
    Включается выключателем в «Настройки → Сеть и DNS → VPN-режим (TUN)».
- **Открытые списки доменов**: белый (обход включён) и чёрный (без обхода, приоритетнее)
  с редактированием в моноширинном поле и подсчётом доменов.
- **DNS для игр Supercell**: Clash of Clans, Clash Royale, Brawl Stars получают адреса через
  DNS-over-TLS `dns.nullsproxy.com:853` (Null's Proxy) с кэшем на 12 часов.
- **Telegram WS-прокси**: собственный headless-помощник `ZapretTgWsProxy`
  (`desktop/tgws/`), собираемый из исходников через PyInstaller. Ядро моста основано
  на MIT-исходниках [Flowseal/tg-ws-proxy](https://github.com/Flowseal/tg-ws-proxy),
  но используется только своя сборка: без трея, GUI, автообновления и загрузки
  удалённого списка доменов. Приложение само готовит portable-конфиг
  `ZapretTgWsProxy_data/config.json`, запускает прокси в фоне, показывает порт/секрет,
  канал Cloudflare TLS 443 / HTTP 80, копирует и открывает `tg://proxy`-ссылку.
  Если порт 1443 занят, выбирается следующий свободный.
- **Журнал**: фильтр по уровню и поиску, копирование, экспорт в `.txt` и очистка.
- **Резервная копия** настроек в JSON и импорт, автозапуск при входе в систему.

## Что нужно для сборки

Rust (stable). Для Windows-сборки нужен MSVC Build Tools; для macOS — Xcode Command Line Tools.
Runtime-файлы скачиваются скриптами в `desktop/runtime/` (этот каталог не хранится в git):

- `hev-socks5-tunnel` 2.20.0 + `wintun.dll` (Windows) — TUN-транспорт.
- `ZapretTgWsProxy` — собственный локальный Telegram WS-прокси (собирается из `desktop/tgws/`).

### Windows x64

```powershell
cd desktop
./scripts/fetch-runtime.ps1
./scripts/build-tgws.ps1
cargo build --release
```

Готовые файлы: `target/release/ZapretDesyncDPI.exe`. Для запуска рядом с ним (или в
`runtime/windows-x64`) должны лежать `hev-socks5-tunnel.exe`, `wintun.dll` и `ZapretTgWsProxy.exe`.
Проще всего распространять содержимое `dist/ZapretDesyncDPI-windows-x64/`, собранное как zip.

### macOS (Apple Silicon и Intel)

```sh
cd desktop
sh ./scripts/fetch-runtime.sh arm64     # или x86_64
sh ./scripts/build-tgws.sh arm64        # или x86_64
cargo build --release
sh ./scripts/build-macos-app.sh
```

Скрипт `fetch-runtime.sh` скачивает только `hev-socks5-tunnel` (готовый Flowseal-бинарник
больше не используется); `build-tgws.sh` собирает свой `ZapretTgWsProxy`. Готовый бандл —
`dist/ZapretDesyncDPI-arm64/ZapretDesyncDPI.app` (или `x86_64`). Универсальная сборка
arm64+x86_64 делается в workflow `.github/workflows/desktop.yml`. На неподписанном бандле
при первом запуске может понадобиться правый клик → «Открыть» или:

```sh
xattr -dr com.apple.quarantine "/Applications/ZapretDesyncDPI.app"
```

## Запуск

- **GUI:** обычный запуск `ZapretDesyncDPI`. Окно имеет телефонный размер 412×915 и
  автоматически центрируется на экране; если экран ниже, высота уменьшается до доступной.
- **Только SOCKS5-прокси (без прав администратора):** «Настройки» → выключить
  «VPN-режим (TUN через hev-socks5-tunnel)» → на «Главной» нажать большую красную кнопку.
  Прокси слушает `127.0.0.1:1080` (порт меняется в `settings.json`).
- **VPN (TUN):** Windows — запуск от имени администратора (кнопка в диалоге сама перезапустит
  приложение через UAC); macOS — `sudo ./ZapretDesyncDPI`.
- **Headless для диагностики:**
  `ZapretDesyncDPI --headless [--tun] [--port 1080] [--preset PER_HOST_YT] [--duration 30] [--config-file path]`.

Перед тестированием TUN отключите другие обходчики DPI (например, `zapret2easy`/`winws2` или
`zapret-discord-youtube`), иначе маршруты и перехват трафика будут конфликтовать. Приложение
показывает предупреждение на «Главной», если обнаружит `zapret2easy` или `winws2`.

## Где хранятся данные

- Windows: `%APPDATA%\ZapretDesyncDPI\` (`settings.json`, `hev-config.yaml`, `hev.log`,
  `tgws\ZapretTgWsProxy.exe` и portable-конфиг `tgws\ZapretTgWsProxy_data\`).
- macOS: `~/Library/Application Support/ZapretDesyncDPI/`.

## Ограничения и заметки

- TUN-режим создаёт сетевой адаптер и меняет маршруты `/1` и DNS; для этого нужны права
  администратора/root. На Windows маршруты `/1` добавляются в `ActiveStore`, физический
  интерфейс остаётся основным для сокетов движка (выход привязан к нему через `IP_UNICAST_IF`),
  поэтому петли трафика нет. На macOS исходный default-маршрут не меняется — добавляются
  маршруты `0.0.0.0/1` и `128.0.0.0/1` через `utun`, DNS активного сервиса временно меняется
  на `10.10.10.1` и восстанавливается при остановке.
- Если приложение было завершено аварийно, на macOS верните DNS вручную в
  «Системные настройки → Сеть»; на Windows удалите маршруты `0.0.0.0/1`, `128.0.0.0/1`
  через интерфейс `ZapretDPI`, если адаптер остался.
- IPv6 в TUN-режиме не проксируется (используется IPv4, как и в Android-сборке).
- Telegram WS-прокси запускается как отдельный фоновый headless-помощник
  `ZapretTgWsProxy` без окна и трея. При закрытии нашего приложения дочерний процесс
  завершается.
- Ядро `desktop/tgws/proxy` основано на MIT-исходниках Flowseal/tg-ws-proxy (лицензия в
  `desktop/tgws/LICENSE-flowseal-tg-ws-proxy.txt`); hev-socks5-tunnel — под MIT; шрифты
  Roboto — под Apache 2.0 (файл лицензии в `desktop/assets/fonts/LICENSE-Roboto.txt`).
