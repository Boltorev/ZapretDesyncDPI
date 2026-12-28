# ZapretDesyncDPI v2.4.0

Версия приложения 2.4.0. Что нового:

- **Проверка и диагностика теперь в журнале** — на экране «Логи» сверху карточка с результатами сети, DNS, VPN, Supercell DNS и Telegram-прокси. Диагностика обновляется автоматически при смене состояния VPN/прокси и сети, показывает время последней проверки; отчёт можно скопировать кнопкой «Копировать» или открыть в «Подробнее». Кнопка «Проверить стратегию» прогоняет текущий пресет по тестовым доменам и показывает результат, время ответа и сработавшее правило. «Поделиться» — в одном ряду с «Копировать / Очистить / Скачать» под журналом (отправляет файл отчёта через системное меню «Поделиться»).
- **Журнал не уводит экран** — если пролистать лог вверх, новые записи не дёргают список; появляется плашка «↓ Новые записи» для перехода вниз. Добавлены фильтр по тегам, подсветка поиска и настройка «сколько последних записей хранить».
- **10 тем оформления** — «Изумруд» (стандартная, как раньше), «Полночь», «Океан», «Рубин», «AMOLED» (чистый чёрный фон), «Закат», «Лаванда», «Небо», «Роза» и «Под цвет обоев» (динамическая палитра Material You на Android 12+, автоматически светлая/тёмная). Плюс расписание «Авто день/ночь» с выбором дневной и ночной тем. У каждой темы свой градиент главной кнопки, а у светлых тем тонированный, а не чисто белый фон. Выбор в «Настройки → Персонализация», применяется сразу ко всем экранам и уведомлениям (цвет активных уведомлений обновляется без перезапуска служб).
- **Виджет на рабочий стол** — компактный 3×2 со статусом VPN и Telegram-прокси и переключением одним касанием.
- **Быстрый старт при первом запуске** — чек-лист готовности разрешений и подсказки, что настроить.
- **Поиск по настройкам** — фильтрует карточки и переходит к подходящему разделу.
- **Умное поведение при пропадании сети** — VPN показывает «Нет подключения к интернету» и приостанавливается, а при возвращении сети автоматически поднимается. После смены сети обновляется кэш DNS Supercell; Telegram-прокси по-прежнему сам перезапускает канал под новую сеть.
- **DNS Supercell в настройках** — показывается, сколько хостов загружено и когда обновлялось; добавлена кнопка «Обновить DNS» и подсказка, если установлена игра, но подмена выключена.
- **Desktop** — исправлена упаковка macOS-архива: симлинки внутри `TgWsProxy.app` больше не разворачиваются в копии, архив снова компактный. Добавлены hooks для подписи Windows/macOS и нотаризации (включаются при наличии сертификатов). В Windows/macOS/Linux-версию перенесены 9 тем оформления и расписание «Авто день/ночь», живая диагностика и проверка стратегии, фильтр журнала по тегам с подсветкой поиска и лимитом записей, поиск по настройкам и быстрый старт при первом запуске. Динамическая тема Material You и виджет рабочего стола остаются особенностями Android-версии.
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
