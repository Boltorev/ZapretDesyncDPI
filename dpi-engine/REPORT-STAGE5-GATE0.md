# ОТЧЁТ — ЭТАП 5: Proxy egress fallback

**commit:** не создан (Gate 0: код не изменялся; локальный docs-коммит после отчёта)
**diffstat:** 0 файлов кода, 0 строк
**Вердикт этапа:** **НЕ ЗАКРЫТ — Gate 0 STOP (Telegram-only транспорт)**

## 1. Сделано по пунктам

- **Gate 0 audit — done.** Проверены Kotlin-обёртка, `TelegramProxyService`,
  JNA API и `libtgwsproxy.so`.
- **ADR — done.** `dpi-engine/docs/ADR-proxy-egress.md`.
- **Фаза 1 — skipped (blocked).** EgressRoute/ProxyWs не реализовывались.
- **Фаза 2 — skipped.** Auto-эскалация, sticky/TTL, circuit breaker не добавлялись.
- **Фаза 3 — skipped.** UDP/443 drop для proxy-хостов не добавлялся.
- **Фаза 4 — skipped.** Живой прогон и бенчмарки не выполнялись: нечего включать.

## 2. Gate 0: почему STOP

**Вердикт: существующий WS-прокси — Telegram-only MTProto, не универсальный
туннель.**

Доказательства в коде:

- `TelegramProxyController.proxyLink()` строит
  `tg://proxy?server=127.0.0.1&port=...&secret=...` — это локальный
  MTProto-прокси для Telegram.
- `TelegramPrefs.secret()` генерирует 16-байтовый MTProto-секрет (32 hex).
- `TelegramNative.StartProxy(host, port, dcIps, secret, verbose)` не имеет
  target host/port; `dcIps` — список Telegram data-centre, а сервис передаёт
  `dcIps=""` и использует внутреннюю таблицу DC.
- UI прямо называет модуль «Локальный MTProto → WebSocket» и предлагает
  «Применить в Telegram».
- `libtgwsproxy.so`: строки `.web.telegram.org`, Telegram IP `149.154.*`,
  `91.105.192.100`, `Sec-WebSocket-Protocol: binary`, `tgwsproxy`.
- `THIRD_PARTY_NOTICES.md`: локальный MTProto-прокси, перенаправляет Telegram
  через WebSocket (CF/Worker fronting).

Ограничения:

1. Нет API произвольного `host:port` / CONNECT.
2. Нет remote name resolution для произвольного домена.
3. WSS/TLS и CF fronting относятся только к Telegram DC/CF fronting-доменам.
4. Локальный клиент обязан говорить MTProto с 16-байтовым secret; обычный
   HTTP/TLS-клиент (`x.com`, Chrome, `i.ytimg.com`) через него не пройдёт.
5. Квоты/лимиты стороннего Telegram-прокси не исследовались: после Gate 0
   использовать его как generic egress всё равно нельзя.

## 3. Тесты

Код двигателя не менялся; прогнаны существующие тесты:

```
cargo test --workspace --offline -j 1
```

Фактический итог (после установки writable TEMP; первый запуск упал на
`Permission denied` в `%TEMP%`, это окружение, не код):

```
dpi-core: 83 passed (59 unit + 24 integration), 0 failed
dpi-sim:  39 passed, 0 failed
total:    122 passed, 0 failed
```

Сценарии Stage 5 (эскалация, circuit breaker, loop guard, force TCP, sticky,
limits) **не реализованы и не тестировались** — остановка на Gate 0.

## 4. Бенчмарки

Нет. Не выполнялись: ProxyWs-маршрут отсутствует, существующий прокси
Telegram-only. TTFB/overhead/QUIC-fallback измерять не на чем.

## 5. Условия проверки

- Только код-аудит и существующие офлайн-тесты; телефон/сеть/ISP не
  использовались в этом этапе.
- Не проверялось: generic-режим (его нет), внешний сервис, Mobile LTE и Wi-Fi
  live-приёмка.
- Причина: Gate 0 stop.

## 6. Отклонения от спеки

- Вместо реализации ProxyWs сделан останов и ADR — этого требует Gate 0 при
  Telegram-only транспорте.
- Никакой новый внешний сервис не добавлялся и не запрашивался автоматически.

## 7. Фича

**Не реализована.** Флага `[proxy_egress]` в коде нет; поведение приложения
остаётся прежним, прокси используется только для Telegram.

## 8. Известные баги и техдолг

- X app на мобильном и `i.ytimg.com` — отдельные сетевые/QUIC edge cases;
  Stage 5 их не исправил.
- Для будущего generic egress нужен отдельный протокол и endpoint; текущий
  прокси не подходит.
- TG WS proxy имеет собственный набор крупных проблем/стоп-состояний, но это
  вне Stage 5.

## 9. Риски для пользователей при включении

Не применимо: включения нет. Для будущего generic egress: прокси-оператор
увидит целевой хост, тайминги и объём; потребуется явное раскрытие в Settings
и README, opt-in и default off.

## 10. Вопросы ревьюеру

1. Утверждается ли отдельный **generic** внешний egress (WS/HTTP CONNECT или
   SOCKS5), кто его предоставляет и кто им управляет?
2. Хотим ли поддержку пользовательского SOCKS5/HTTP-прокси в RustRoute вместо
   собственного сервера?
3. Приемлемо ли раскрытие «целевой хост + объём» оператору выбранного
   прокси?

## 11. План следующего шага

После approval владельца:

1. Выбрать generic endpoint (WS/HTTP CONNECT или SOCKS5).
2. Реализовать `EgressRoute` + `ProxyWs` за `[proxy_egress] enabled=false`,
   default off, с лимитами и loop guard.
3. Реализовать auto-эскалацию по типизированным ошибкам + sticky/TTL +
   circuit breaker.
4. Только затем `force_tcp_for_proxied` и живая приёмка X/i.ytimg/control host.
5. Без approval — оставить Stage 5 остановленным.

## 12. Самопроверка

Что я бы забраковал:

- Нельзя было бы принять «ProxyWs» поверх Telegram MTProto — это протокольная
  подмена и ложный «фикс».
- Нельзя заявлять, что X/превью работают, без живого прогона; он не проводился
  из-за остановки Gate 0.
- Тесты Stage 5 не написаны; отчёт это явно фиксирует.

## Приложения

- `dpi-engine/docs/ADR-proxy-egress.md`
- `dpi-engine/REPORT-STAGE5-GATE0.md` (этот файл)
- Вывод тестов: `_desktop-fix-20261120\_tmp\stage5-tests-final.txt`
