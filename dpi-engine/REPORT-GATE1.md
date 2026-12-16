# ОТЧЁТ — GATE 1: generic egress feasibility

**Дата:** 2026-12-16 · **Устройство:** Xiaomi 22071212AG, Android 15,
Mobile LTE, Wi-Fi off, VPN stopped for direct controls
**commit:** `9995e02` (debug probe + docs commit)

**Вердикт:** **НЕ ПРОВЕРЕНО / BLOCKED — у владельца нет generic endpoint.**
Stage 5 не пишется; `2.0.5` не выпускается.

## 1. Что сделано

- `DebugTlsHttpReceiver` расширен debug-only параметрами:
  - `--es socks5 host:port` (SOCKS5, remote DNS);
  - `--es http_connect host:port` (HTTP CONNECT);
  - `--es ip 1.2.3.4` (pinning target IP, SNI остаётся `host`);
  - логирует resolved target IP, upstream, TLS protocol/cipher, HTTP status/bytes.
- Debug-сборка: `./gradlew assembleDebug` — **BUILD SUCCESSFUL**.
- Проверка upstream **не выполнялась**: endpoint не предоставлен.

## 2. Gate 1 endpoint

Владелец сообщил: **endpoint отсутствует**. Поэтому:

- SOCKS5/HTTP CONNECT upstream недоступен;
- x.com / i.ytimg.com / example.com через upstream **не проверены**;
- фактические IP и коды ответов через upstream отсутствуют;
- поднимать свой сервер или использовать Telegram MTProto/сторонний
  неавторизованный прокси запрещено.

## 3. Вердикт

Gate 1 **не подтверждён**. Stage 5 остаётся BLOCKED. Единственный оставшийся
рычаг для carrier-side X/i.ytimg — user-provided generic egress; без endpoint
живая приёмка невозможна, фикс не заявляется.

## 4. Ранее подтверждённый факт

x.com и i.ytimg.com на этой LTE-сети — carrier-side:

- direct TLS без VPN: `Read timed out`;
- no-desync через движок `default=[] hosts=[]`: 0/2;
- control `example.com`: 2/2/ok.

См. `REPORT-PMTUD-MSS.md`, `verdict.json`, raw logs in `reports/pmtud-mss/`.

## 5. Документы (параллельно)

- `REPORT-CONNECTIVITY`, `REPORT-THUMBNAILS`, `REPORT-SUCCESSOR` приведены к
  `RELEASE-FACTS.md` (v2.0.4 latest published).
- Superseded-пометки с датой/`bc57012`/ADR-0014 и ссылками на
  `REPORT-SUCCESSOR.md`/`RELEASE-FACTS.md` есть в Stage 3 §7, Stage 4 §4,
  ADR-stage4-tun, ADR-quic-udp-path.
- RISKS обновлён (R-004..R-010, R-012..R-018).
- STATE обновлён: 122 теста (dpi-core 83 + dpi-sim 39), v2.0.4 latest.

## 6. Что НЕ проверено

- upstream SOCKS5/HTTP CONNECT к x.com, i.ytimg.com, example.com;
- коды HTTP 200 и байты;
- IP pinning через upstream;
- любой Stage 5 live-прогон.

## 7. Следующий шаг

Если владелец предоставит endpoint — повторить Gate 1 на LTE:

```
am broadcast -n com.boltorev.zapretdesyncdpi/.debug.DebugTlsHttpReceiver \
  -a com.zapret.byedpi.DEBUG_TLS_HTTP \
  --es host x.com --es path / --es socks5 HOST:PORT
```

(аналогично `i.ytimg.com`, `example.com`; и с `--es ip` для pinned IP).
До этого — остановка; Stage 5 не писать.
