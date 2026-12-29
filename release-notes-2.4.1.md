# ZapretDesyncDPI v2.4.1

Версия приложения 2.4.1. Что нового:

- **Виджеты (Android)** — исправлена ошибка, из-за которой виджет не загружался и добавлялся на последний экран. Теперь это компактный виджет 2×2 со статусом VPN и Telegram-прокси, переключением касанием и кнопкой «Применить», которая открывает Telegram с готовым прокси. В настройках появилась кнопка добавления виджета и подсказка с переходом к разрешению «Ярлыки рабочего стола» на MIUI/HyperOS. При первом добавлении обрабатывается системный запрос разрешения, виджет ставится на первый экран, и приложение сразу переходит к нему.

Всё, что было в версии 2.4.0:

- **Диагностика в журнале** — карточка с сетью, DNS, VPN, Supercell DNS и Telegram-прокси обновляется автоматически при смене состояния и сети, показывает время проверки. Есть «Подробнее», «Копировать» и «Проверить стратегию» (прогон текущего пресета по тестовым доменам с временем ответа и правилом). «Поделиться» перенесено к «Копировать / Очистить / Скачать» и отправляет файл отчёта через системное меню.
- **Журнал** — фильтр по тегам, подсветка поиска, лимит хранимых записей (200/500/1000/2000) и плашка «↓ Новые записи», чтобы новые строки не дёргали пролистанный список.
- **10 тем оформления** — «Изумруд», «Полночь», «Океан», «Рубин», «AMOLED», «Закат», «Лаванда», «Небо», «Роза» и «Под цвет обоев» (Material You на Android 12+). Плюс расписание «Авто день/ночь» с выбором дневной и ночной тем. У тем свои градиенты главной кнопки и тонированные светлые фоны.
- **Цвета уведомлений и статусов** — активные надписи, индикаторы и уведомления перекрашиваются под тему без перезапуска служб; исправлены название каналов при смене языка и зависшие уведомления о проблемах.
- **Быстрый старт и поиск** — чек-лист при первом запуске и поиск по настройкам.
- **Сеть и DNS** — при пропадании интернета VPN приостанавливается и сам поднимается при возвращении сети; после смены сети обновляется кэш DNS Supercell. В настройках показывается статус DNS Supercell и кнопка «Обновить DNS». Ускорен запуск VPN: фоновое обновление DNS больше не блокирует создание TUN.
- **Автозапуск и Discord Voice** — исправлен автозапуск VPN после перезагрузки (проверка разрешения и повторы `establish()`), убран спам предупреждений Always-on VPN. В движке исправлен UDP Discord Voice: полный диапазон портов 50000–65535 и распознавание голосового хендшейка без обязательного whitelist IP.
- **Desktop (Windows/macOS/Linux)** — перенесены 9 тем и «Авто день/ночь», тёмная стандартная «Изумруд», живая диагностика и проверка стратегии, фильтр журнала по тегам с подсветкой и лимитом, поиск по настройкам, быстрый старт. Исправлена упаковка macOS-архива и добавлены hooks подписи/нотаризации. Material You и виджет остаются особенностями Android.
- Все файлы релиза собираются, подписываются и аттестуются в GitHub Actions.

## Какую версию скачать

Android: `universal` или `arm64-v8a`. Windows: `windows-x64.zip`. macOS: `macOS-universal.zip`. Linux: `linux-x64.tar.gz`.

| Платформа | Файл | Комментарий |
|---|---|---|
| Android | [`ZapretDesyncDPI-2.4.1-universal.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/ZapretDesyncDPI-2.4.1-universal.apk) | Если не знаете архитектуру |
| Android | [`ZapretDesyncDPI-2.4.1-arm64-v8a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/ZapretDesyncDPI-2.4.1-arm64-v8a.apk) | Современные смартфоны |
| Android | [`ZapretDesyncDPI-2.4.1-armeabi-v7a.apk`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/ZapretDesyncDPI-2.4.1-armeabi-v7a.apk) | Старые 32-битные устройства |
| Android | [`x86_64`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/ZapretDesyncDPI-2.4.1-x86_64.apk), [`x86`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/ZapretDesyncDPI-2.4.1-x86.apk) | Эмуляторы |
| Windows x64 | [`ZapretDesyncDPI-2.4.1-windows-x64.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/ZapretDesyncDPI-2.4.1-windows-x64.zip) | Распаковать и запустить `ZapretDesyncDPI.exe` |
| macOS | [`ZapretDesyncDPI-2.4.1-macOS-universal.zip`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/ZapretDesyncDPI-2.4.1-macOS-universal.zip) | Apple Silicon и Intel |
| Linux x64 | [`ZapretDesyncDPI-2.4.1-linux-x64.tar.gz`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/ZapretDesyncDPI-2.4.1-linux-x64.tar.gz) | Внутри `start-tun.sh` и SOCKS5 |
| Проверка | [`SHA256SUMS.txt`](https://github.com/Boltorev/ZapretDesyncDPI/releases/download/v2.4.1/SHA256SUMS.txt) | Контрольные суммы |
