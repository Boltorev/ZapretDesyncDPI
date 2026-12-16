# Отчёт — A/B x.com: ByeDPI 0.7.4.5 vs RustRoute 2.0.4

**Дата:** 2026-12-16, 19:36–19:39 (Asia/Irkutsk)  
**Устройство:** Xiaomi 22071212AG, Android 15, Mobile LTE, Wi-Fi off  
**Браузер:** Xiaomi global browser, `https://x.com/`  
**Старый app:** `com.zapret.byedpi` **0.7.4.5** (0.9.30 APK в локальном app-dist
отсутствует; использован указанный fallback).  
**Новый app:** `com.boltorev.zapretdesyncdpi` 2.0.4 (debug-сборка с текущими
диагностическими prefs).

## A. ByeDPI 0.7.4.5

- Автопилот перебрал 9 кандидатов (`PER_HOST_YT`, `PER_HOST_YT_TLSREC`,
  `SPLIT1`, `TLSREC`, `FAKE`, `FAKE_MD5`, `MULTIDISORDER`, `DISORDER1`,
  `OOB3`).
- Итог: выбран **OOB3**:
  `-o 3+s`; лог `Выбрана стратегия OOB3`.
- `ciadpi` probe `api.x.com:443/` → HTTP 404; `abs.twimg.com` favicon → HTTP 200.
- Браузер x.com: **`ERR_TIMED_OUT`**, navDuration=30000 ms, netError=-7.
- Сырые логи: [`byedpi-0.7.4.5-x.txt`](../reports/x-ab/byedpi-0.7.4.5-x.txt).

## B. RustRoute 2.0.4

- Production host rule для `.x.com`: `tlsrec` pos 1.
- Браузер x.com: **`ERR_CONNECTION_CLOSED`**, navDuration=6493 ms,
  netError=-100; TLS не завершился на уровне браузера.
- Ранее на той же LTE-сети: direct TLS x.com без VPN — `Read timed out`;
  no-desync `default=[] hosts=[]` — x.com 0/2, control example.com ok.
- Сырые логи: [`rustroute-2.0.4-x.txt`](../reports/x-ab/rustroute-2.0.4-x.txt).

## Вердикт

**Оба приложения не работают на x.com на этой LTE-сети.** Это не регрессия
RustRoute. Были разные финальные стратегии (ByeDPI OOB3 `-o 3+s`, RustRoute
TLSREC), но оба получили сетевой отказ/таймаут; control-проверки на той же
сети проходили для example.com. Причина остаётся carrier-side.

`2.0.5` не выпускается. Для Stage 5 нужен owner-provided generic endpoint;
без него live-приёмка невозможна.

## WiFi A/B (2026-12-16, 19:40–19:42)

Same device/browser, Wi-Fi enabled, LTE fallback available.

- ByeDPI 0.7.4.5 (OOB3): browser x.com **FINISH_LOAD**, nav=2532 ms, ssl=121 ms.
- RustRoute 2.0.4 production config (default TUN MTU 1280): browser x.com
  **FINISH_LOAD**, nav=1374 ms, ssl=217 ms.
- Diagnostic run with `engine.tun_mtu=1500`: RustRoute x.com
  `ERR_CONNECTION_CLOSED` (7381 ms); resetting to 1280 restored FINISH_LOAD.
  This was the default-off diagnostic flag, not 2.0.4's default.

**Verdict WiFi:** both apps work; no WiFi regression. LTE result (both fail)
remains carrier-side. No 2.0.5 released.

Raw lines: `reports/x-ab/byedpi-0.7.4.5-x-wifi.txt`,
`rustroute-2.0.4-x-wifi.txt`, `rustroute-2.0.4-x-wifi-mtu1500.txt`.
